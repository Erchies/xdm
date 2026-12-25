"use strict";
import Logger from './logger.js';

/**
 * The ports XDM may be listening on, in the order it takes them (BrowserIntegration.PORTS in the
 * app). It prefers 8597, but a port can be impossible to open with nobody on it - Windows reserves
 * blocks of ports for Hyper-V, WSL and Docker at boot - and XDM then moves to the next one. So the
 * extension looks along the same list instead of deciding XDM is absent.
 */
const APP_PORTS = [8597, 8797, 8997, 9197, 9397];

/** Where XDM answered last, so a restarted service worker does not sweep the list again. */
const PORT_KEY = "xdmPort";

const baseUrlFor = port => "http://127.0.0.1:" + port;

/**
 * Sent with every request so XDM can tell which extension and version is talking to it, and ask
 * for an update when it is too old. Extensions before this header existed send nothing, which XDM
 * takes as too old.
 */
const XDM_HEADERS = { "X-XDM-Extension": "chrome/" + chrome.runtime.getManifest().version };

/** Floor on how fast the long poll may be re-issued after an immediate empty reply. */
const MIN_POLL_INTERVAL_MS = 1000;

/**
 * Floor on how often the extension may reach out to XDM looking for it. Every trigger goes through
 * tryConnect(), so however many events fire, XDM is contacted at most once per this interval - an
 * extension that hammers a local port is something a store reviewer will (rightly) ask about, and
 * nothing here needs to find XDM faster than this.
 */
const MIN_CONNECT_INTERVAL_MS = 5000;

/**
 * How long a /sync may take before XDM is taken to be absent. A refused connection fails at once;
 * this only bounds an XDM that accepts the connection and never answers, since the worker's startup
 * (and any download held for it) waits on the first attempt.
 */
const SYNC_TIMEOUT_MS = 3000;

/** Name of the one watchdog alarm. */
const WATCHDOG_ALARM = "xdm-watchdog";

export default class Connector {
    constructor(onMessage, onDisconnect) {
        this.logger = new Logger();
        this.onMessage = onMessage;
        this.onDisconnect = onDisconnect;
        this.connected = undefined;
        // State version last applied; sent with each poll and used to drop snapshots that arrive
        // out of order, since poll and /sync replies travel on separate connections. Only comparable
        // within one run of XDM, which is what instanceId identifies.
        this.version = 0;
        this.instanceId = undefined;
        this.polling = false;
        /** When the last request to XDM went out, for the MIN_CONNECT_INTERVAL_MS floor. */
        this.lastAttemptAt = 0;
        /** The lookup under way, if any; callers arriving meanwhile share its outcome. */
        this.attempt = undefined;
        this.clientId = undefined;
        /** Where XDM answered last; the first candidate until a lookup says otherwise. */
        this.baseUrl = baseUrlFor(APP_PORTS[0]);
    }

    /**
     * Returns the first lookup's promise: the worker's startup waits on it, so nothing is decided
     * on the empty state a freshly spun-up worker starts with.
     */
    connect() {
        // A single alarm is the idle floor; what actually finds XDM quickly is the user doing
        // something (see the tryConnect callers in app.js).
        this.ensureWatchdog();
        chrome.alarms.onAlarm.addListener(this.onTimer.bind(this));
        // Don't wait for the first alarm to find out whether XDM is running.
        return this.tryConnect("worker started");
    }

    /**
     * Creates the watchdog only when it is missing. The worker restarts every time it is woken, the
     * alarm included, so re-creating it on each start would keep moving its schedule.
     */
    ensureWatchdog() {
        chrome.alarms.get(WATCHDOG_ALARM, alarm => {
            if (!alarm) {
                chrome.alarms.create(WATCHDOG_ALARM, { periodInMinutes: 1 });
            }
        });
    }

    /**
     * On install / update. Earlier versions armed 12 staggered alarms and fetched on every one of
     * them, connected or not, and alarms outlive an extension update: clear those leftovers.
     */
    resetAlarms() {
        chrome.alarms.clearAll(() => this.ensureWatchdog());
    }

    /**
     * The watchdog. It re-arms the long poll after the service worker has been torn down, and is the
     * backstop for finding a restarted XDM when the user is doing nothing at all.
     */
    onTimer() {
        this.tryConnect("watchdog alarm");
    }

    disconnect() {
        this.polling = false;
        this.connected = false;
        // Whatever comes next is a different XDM (or the same one restarted): nothing from before
        // is worth comparing against.
        this.version = 0;
        this.instanceId = undefined;
        this.onDisconnect();
    }

    isConnected() {
        return this.connected;
    }

    /**
     * The single place that goes looking for XDM. Anything that hints it may be worth another look
     * calls this - the watchdog, the user browsing, the popup being opened - and it does nothing at
     * all while the long poll is already live, or if it ran within MIN_CONNECT_INTERVAL_MS. So no
     * amount of triggering turns into traffic: while XDM is up this is silent (the parked poll is
     * the channel), and while it is down this is one small request every few seconds at most.
     *
     * Returns a promise that settles once the attempt is over, so a caller that wants to report
     * fresh state (the popup) can wait for it. A refused connection fails immediately, so waiting
     * costs nothing when XDM is down. A caller that arrives while a lookup is under way waits for
     * that one rather than being let through on the throttle with nothing known yet.
     */
    tryConnect(reason) {
        if (this.polling) {
            return Promise.resolve();
        }
        if (this.attempt) {
            return this.attempt;
        }
        const since = Date.now() - this.lastAttemptAt;
        if (since < MIN_CONNECT_INTERVAL_MS) {
            this.logger.log("Not looking for XDM (" + reason + "): last attempt " + since + "ms ago");
            return Promise.resolve();
        }
        this.lastAttemptAt = Date.now();
        this.logger.log("Looking for XDM (" + reason + ")");
        this.attempt = this.findXdm()
            .then(this.onSnapshot.bind(this))
            .catch(err => this.disconnect())
            .finally(() => { this.attempt = undefined; });
        return this.attempt;
    }

    /**
     * Finds XDM and returns the state it answered with. The port it was on last is tried first and
     * the rest of the list after it; a port with nothing behind it refuses the connection at once,
     * so a full sweep is quick, and it only happens while XDM is not connected anyway.
     */
    async findXdm() {
        const remembered = await this.rememberedPort();
        const ports = remembered ? [remembered].concat(APP_PORTS.filter(p => p !== remembered)) : APP_PORTS;
        for (const port of ports) {
            const base = baseUrlFor(port);
            let json;
            try {
                const res = await fetch(base + "/sync", { headers: XDM_HEADERS, signal: AbortSignal.timeout(SYNC_TIMEOUT_MS) });
                if (!res.ok) {
                    continue;
                }
                json = await res.json();
            } catch (err) {
                // Refused, timed out, or not JSON at all: whatever is there, it is not XDM.
                continue;
            }
            // Anything may be listening on a loopback port, so the reply has to look like XDM's.
            if (!json || (json.instanceId === undefined && json.fileExts === undefined && json.enabled === undefined)) {
                continue;
            }
            if (base !== this.baseUrl) {
                this.logger.log("XDM answered on port " + port);
            }
            this.baseUrl = base;
            await this.rememberPort(port);
            return json;
        }
        throw new Error("XDM is not listening on any of " + APP_PORTS.join(", "));
    }

    /** The port from the last successful lookup, if it is still one this build knows. */
    async rememberedPort() {
        try {
            const stored = await chrome.storage.local.get(PORT_KEY);
            const port = stored && stored[PORT_KEY];
            return APP_PORTS.indexOf(port) >= 0 ? port : undefined;
        } catch (err) {
            return undefined;
        }
    }

    async rememberPort(port) {
        try {
            await chrome.storage.local.set({ [PORT_KEY]: port });
        } catch (err) {
            // Nothing breaks without it; the next lookup just sweeps the list again.
        }
    }

    /** What onResponse does, for a snapshot findXdm has already decoded. */
    onSnapshot(json) {
        this.connected = true;
        this.startLongPoll();
        this.applyMessage(json);
    }


    onResponse(res) {
        this.connected = true;
        this.startLongPoll();
        return res.json().then(json => this.applyMessage(json)).catch(err => this.disconnect());
    }

    applyMessage(json) {
        if (!json) {
            return;
        }
        // A version only counts from the start of one XDM run, so a restarted XDM hands out lower
        // numbers than the run before it. Comparing across runs would make every snapshot from the
        // new XDM look stale, and the extension would never notice it had come back up.
        if (json.instanceId && json.instanceId !== this.instanceId) {
            this.logger.log("XDM instance " + json.instanceId + " (was " + this.instanceId + ")");
            this.instanceId = json.instanceId;
            this.version = 0;
        }
        if (typeof json.version === "number") {
            if (json.version < this.version) {
                this.logger.log("Ignoring stale state v" + json.version + " (have v" + this.version + ")");
                return;
            }
            this.version = json.version;
        }
        this.onMessage(json);
    }

    /**
     * One id per install, so a restarted service worker replaces its own parked poll in XDM instead
     * of leaving a second one behind.
     */
    async getClientId() {
        if (this.clientId) {
            return this.clientId;
        }
        try {
            const stored = await chrome.storage.local.get("xdmClientId");
            let id = stored && stored.xdmClientId;
            if (!id) {
                id = crypto.randomUUID();
                await chrome.storage.local.set({ xdmClientId: id });
            }
            this.clientId = id;
        } catch (err) {
            // Without storage a per-worker id still works; it just can't replace its own stale poll.
            this.clientId = crypto.randomUUID();
        }
        return this.clientId;
    }

    startLongPoll() {
        if (this.polling) {
            return;
        }
        this.polling = true;
        this.pollOnce();
    }

    /**
     * Holds one request open against XDM. It comes back early with new state, empty when nothing
     * happened, or - the point of all this - it fails the moment XDM's process goes away and takes
     * the connection with it.
     */
    async pollOnce() {
        if (!this.polling) {
            return;
        }
        const startedAt = Date.now();
        try {
            const clientId = await this.getClientId();
            const res = await fetch(this.baseUrl + "/poll", {
                method: "POST",
                headers: XDM_HEADERS,
                body: JSON.stringify({ clientId: clientId, version: this.version })
            });
            this.connected = true;
            if (res.status === 200) {
                const json = await res.json();
                if (json && json.bye === true) {
                    this.logger.log("XDM is shutting down");
                    this.disconnect();
                    return;
                }
                this.applyMessage(json);
                this.pollOnce();
                return;
            }
            // 204: nothing to report, or this poll was superseded / turned away. Re-issue, but never
            // in a hot loop.
            const elapsed = Date.now() - startedAt;
            if (elapsed < MIN_POLL_INTERVAL_MS) {
                setTimeout(() => this.pollOnce(), MIN_POLL_INTERVAL_MS - elapsed);
            } else {
                this.pollOnce();
            }
        } catch (err) {
            this.polling = false;
            // A dropped connection is how an exiting XDM is noticed, but a poll also fails when the
            // browser suspends the worker, so confirm before reporting XDM gone.
            this.verifyConnection();
        }
    }

    verifyConnection() {
        this.lastAttemptAt = Date.now();
        fetch(this.baseUrl + "/sync", { headers: XDM_HEADERS })
            .then(this.onResponse.bind(this))
            .catch(err => this.disconnect());
    }

    /** Returns a promise that settles once XDM has answered (or the attempt has failed). */
    postMessage(url, data) {
        // A command is a user action: it is never throttled, but it does count as having just
        // reached out, so no lookup follows right behind it.
        this.lastAttemptAt = Date.now();
        return fetch(this.baseUrl + url, { method: "POST", headers: XDM_HEADERS, body: JSON.stringify(data) })
            .then(this.onResponse.bind(this))
            .catch(err => this.disconnect());
    }

    launchApp() {

    }
}
