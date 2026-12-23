package xdm.app.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import xdm.app.AppContext
import xdm.app.I8N.text
import xdm.app.OS
import xdm.app.utils.AppDirs
import xdm.app.utils.AppLauncher
import xdm.app.utils.detectOS
import xdm.app.utils.win.Win32Registry
import xdm.core.network.http.impl.HttpClientImpl
import xdm.core.util.Logger
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** A release of this fork with an installer for this computer. */
data class ForkRelease(
    val version: String,
    val notes: String,
    val fileName: String,
    val url: String,
    val size: Long,
    /** As GitHub computed it when the file was uploaded, in lower-case hex. */
    val sha256: String,
)

/** The installed XDM that is running: its launcher, and whether it is this user's only. */
data class Installation(val launcher: File, val perUser: Boolean)

/**
 * Updates an XDM installed from this fork's MSI: finds the newest release, downloads its installer, checks
 * it and hands over to Windows Installer, which replaces XDM; then XDM is opened again.
 */
object ForkUpdater {
    private const val REGISTRY_KEY = "Software\\XDM"
    private val safeName = Regex("""[A-Za-z0-9._-]+\.msi""")
    private val sha256 = Regex("""sha256:([0-9a-fA-F]{64})""")

    /**
     * Static and plain ASCII: the paths, which may hold any character, come in the environment. Runs on after
     * XDM was closed by the installer. XDM is opened again whatever happened; if it is still running (the
     * permission prompt was refused), that only brings its window forward.
     */
    internal val SCRIPT = listOf(
        "@echo off",
        "start \"\" /wait \"%XDM_INSTALLER%\" /i \"%XDM_MSI%\" /passive /norestart /l*v \"%XDM_LOG%\" %XDM_SCOPE%",
        "start \"\" \"%XDM_LAUNCHER%\"",
        "",
    ).joinToString("\r\n")

    val downloadDir: File get() = File(AppDirs.root, "update")

    /** The installation this process runs from; null for an unpacked copy, a development run or another OS. */
    fun installation(): Installation? {
        if (detectOS() != OS.Windows) return null
        val launcher = AppLauncher.command()?.firstOrNull()?.let(::File)?.absoluteFile ?: return null
        fun isHere(path: String?) = !path.isNullOrBlank() && File(path).absoluteFile == launcher.parentFile
        return when {
            isHere(Win32Registry.getMachineString(REGISTRY_KEY, "InstallPath")) -> Installation(launcher, perUser = false)
            isHere(Win32Registry.getString(REGISTRY_KEY, "InstallPath")) -> Installation(launcher, perUser = true)
            else -> null
        }
    }

    /** Asks GitHub for the newest release later than [current]; null when there is none. Throws on network trouble. */
    fun check(current: String): ForkRelease? {
        val config = UpdateChecker.loadConfig() ?: return null
        val headers = mapOf("User-Agent" to listOf("XDM-Update-Checker"), "Accept" to listOf("application/vnd.github+json"))
        val body = client(15).use { http ->
            http.getResponse(config.updateCheckUrl, headers, null, null).getOrThrow().use {
                if (it.statusCode !in 200..299) throw IOException(text("UPD_ERR_HTTP").format(it.statusCode))
                it.inputStream.readBytes().decodeToString()
            }
        }
        return newest(body, current)
    }

    /**
     * The highest version after [current] in GitHub's list of releases. Drafts and pre-releases are left out,
     * and so is a release without an installer for [arch] (the ones of the C# version) or without its hash.
     */
    internal fun newest(body: String, current: String, arch: String = installerArch()): ForkRelease? =
        (Json.parseToJsonElement(body) as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonObject)?.let { release -> parse(release, arch) } }
            .filter { UpdateChecker.compareVersions(it.version, current) > 0 }
            .maxWithOrNull { a, b -> UpdateChecker.compareVersions(a.version, b.version) }

    private fun parse(release: JsonObject, arch: String): ForkRelease? {
        fun JsonObject.value(key: String) = this[key] as? JsonPrimitive
        if (release.value("draft")?.booleanOrNull == true || release.value("prerelease")?.booleanOrNull == true) return null
        val version = release.value("tag_name")?.contentOrNull?.trim()?.removePrefix("v")?.ifEmpty { null } ?: return null
        val asset = (release["assets"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .firstOrNull { it.value("name")?.contentOrNull?.endsWith("-$arch.msi", ignoreCase = true) == true } ?: return null
        val name = asset.value("name")?.contentOrNull?.takeIf { safeName.matches(it) } ?: return null
        val url = asset.value("browser_download_url")?.contentOrNull ?: return null
        val parsed = url.toHttpUrlOrNull() ?: return null
        if (!parsed.isHttps || parsed.host != "github.com") return null
        val size = asset.value("size")?.longOrNull?.takeIf { it > 0 } ?: return null
        val hash = asset.value("digest")?.contentOrNull?.let { sha256.matchEntire(it) }?.groupValues?.get(1) ?: return null
        return ForkRelease(version, release.value("body")?.contentOrNull.orEmpty().trim(), name, url, size, hash.lowercase())
    }

    internal fun installerArch(): String = if (System.getProperty("os.arch") == "aarch64") "arm64" else "x64"

    /**
     * Downloads [release]'s installer into [dir], which is only used for this, and checks it against the size
     * and hash GitHub published. [progress] gets the bytes so far; null when [isCancelled] stopped it.
     */
    fun download(
        release: ForkRelease, dir: File = downloadDir, isCancelled: () -> Boolean, progress: (Long) -> Unit,
    ): File? {
        dir.mkdirs()
        // The installers of earlier updates.
        dir.listFiles { f -> f.name.endsWith(".msi") || f.name.endsWith(".part") }?.forEach { it.delete() }
        val part = File(dir, release.fileName + ".part")
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            client(60).use { http ->
                http.getResponse(release.url, mapOf("User-Agent" to listOf("XDM-Update")), null, null).getOrThrow().use { response ->
                    if (response.statusCode != 200) throw IOException(text("UPD_ERR_HTTP").format(response.statusCode))
                    part.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            if (isCancelled()) return null
                            val n = response.inputStream.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > release.size) throw IOException(text("UPD_ERR_FILE"))
                            digest.update(buffer, 0, n)
                            out.write(buffer, 0, n)
                            progress(total)
                        }
                    }
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (total != release.size || hash != release.sha256) {
                Logger.error("UPDATE", "Installer refused: $total bytes, sha256 $hash; published ${release.size}, ${release.sha256}")
                throw IOException(text("UPD_ERR_FILE"))
            }
            val msi = File(dir, release.fileName)
            if (!part.renameTo(msi)) throw IOException("${msi.path}: rename failed")
            return msi
        } finally {
            part.delete()
        }
    }

    /**
     * Starts the installer for [msi]; the caller then exits. Throws when it could not be started. The script is
     * not a child XDM takes down with it: the launcher's job lets processes started by XDM go on
     * (SILENT_BREAKAWAY_OK).
     */
    fun install(
        msi: File, target: Installation, installer: File = File(System.getenv("SystemRoot") ?: "C:\\Windows", "System32\\msiexec.exe"),
    ) {
        val dir = msi.absoluteFile.parentFile
        File(dir, SCRIPT_NAME).writeText(SCRIPT, Charsets.US_ASCII)
        Logger.info("UPDATE", "Installing ${msi.name} (${if (target.perUser) "this user" else "all users"})")
        // From its own folder: cmd misreads some characters in a full path after /c. With ".\", as a Windows
        // setting (NoDefaultCurrentDirectoryInExePath) stops cmd from finding a bare name there.
        val process = ProcessBuilder("cmd.exe", "/d", "/c", ".\\$SCRIPT_NAME").directory(dir)
            .redirectInput(ProcessBuilder.Redirect.from(File("NUL")))
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .apply {
                environment().putAll(
                    mapOf(
                        "XDM_INSTALLER" to installer.path,
                        "XDM_MSI" to msi.absolutePath,
                        "XDM_LOG" to File(dir, "install.log").path,
                        "XDM_SCOPE" to if (target.perUser) "MSIINSTALLPERUSER=1" else "",
                        "XDM_LAUNCHER" to target.launcher.path,
                    )
                )
            }.start()
        // It waits for the installer, so ending at once with an error means that never started. XDM must not
        // exit then: nothing would open it again.
        if (process.waitFor(START_CHECK_MS, TimeUnit.MILLISECONDS) && process.exitValue() != 0) {
            Logger.error("UPDATE", "The install script ended with ${process.exitValue()}")
            throw IOException(text("UPD_ERR_START"))
        }
    }

    private const val SCRIPT_NAME = "install.cmd"
    private const val START_CHECK_MS = 1500L

    private fun client(timeoutSeconds: Int) = AppContext.config.let {
        HttpClientImpl(1, it.toProxy(), readTimeoutSeconds = timeoutSeconds, proxyUser = it.proxyUser, proxyPassword = it.proxyPass)
    }

    private inline fun <T> HttpClientImpl.use(block: (HttpClientImpl) -> T): T = try {
        block(this)
    } finally {
        close()
    }
}
