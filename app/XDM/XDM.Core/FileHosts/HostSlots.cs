using System;
using System.Collections.Generic;
using System.Linq;

namespace XDM.Core.FileHosts
{
    /// <summary>
    /// Keeps hosts that allow a single download at a time to one download at a time. Bunkr is
    /// the one that asks for it; everything else downloads under XDM's usual limit.
    /// A download holds the slot of its host from the moment it starts until it finishes,
    /// fails, is paused or is removed.
    /// </summary>
    public class HostSlots
    {
        private readonly HashSet<string> limitedHosts;

        /// <summary>Host of each download seen in this session, so a resume knows its host.</summary>
        private readonly Dictionary<string, string> hostOfDownload = new();

        /// <summary>Host to the download holding its slot.</summary>
        private readonly Dictionary<string, string> holders = new(StringComparer.OrdinalIgnoreCase);

        private readonly object sync = new();

        public HostSlots(IEnumerable<string> limitedHosts)
        {
            this.limitedHosts = new HashSet<string>(limitedHosts, StringComparer.OrdinalIgnoreCase);
        }

        /// <summary>
        /// Records which host a download came from. Harmless for hosts without a limit.
        /// </summary>
        public void Register(string downloadId, string? host)
        {
            if (string.IsNullOrEmpty(downloadId) || string.IsNullOrEmpty(host))
            {
                return;
            }
            lock (sync)
            {
                hostOfDownload[downloadId] = host!;
            }
        }

        public string? HostOf(string downloadId)
        {
            lock (sync)
            {
                return hostOfDownload.TryGetValue(downloadId, out var host) ? host : null;
            }
        }

        public bool IsLimited(string? host) => !string.IsNullOrEmpty(host) && limitedHosts.Contains(host!);

        /// <summary>
        /// Takes the slot of this download's host. A download that already holds it keeps it, so
        /// retrying or resuming the same file is never blocked by itself.
        /// </summary>
        /// <returns>False when another download of the same host is running and this one must wait.</returns>
        public bool TryAcquire(string downloadId)
        {
            lock (sync)
            {
                var host = hostOfDownload.TryGetValue(downloadId, out var h) ? h : null;
                if (!IsLimited(host))
                {
                    return true;
                }
                if (holders.TryGetValue(host!, out var holder) && holder != downloadId)
                {
                    return false;
                }
                holders[host!] = downloadId;
                return true;
            }
        }

        public void Release(string downloadId)
        {
            lock (sync)
            {
                foreach (var host in holders.Where(h => h.Value == downloadId).Select(h => h.Key).ToList())
                {
                    holders.Remove(host);
                }
            }
        }

        /// <summary>
        /// Downloads waiting only because their host is busy, so the UI can say why.
        /// </summary>
        public bool IsWaitingForHost(string downloadId)
        {
            lock (sync)
            {
                var host = hostOfDownload.TryGetValue(downloadId, out var h) ? h : null;
                return IsLimited(host) && holders.TryGetValue(host!, out var holder) && holder != downloadId;
            }
        }
    }
}
