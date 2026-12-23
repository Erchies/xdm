package xdm

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import xdm.app.AppConfig
import xdm.app.CaptureAll
import xdm.app.update.UpdateChecker
import java.io.File

class CaptureAllTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun theUsersListIsSentAsItIsUnlessEverythingIsCaptured() {
        assertEquals(listOf("zip", "PDF"), CaptureAll.typesFor(listOf("zip", "PDF")))

        val all = CaptureAll.typesFor(listOf("*", "zip", "xyz"))
        assertEquals(listOf("*", "zip", "xyz"), all.take(3))
        assertTrue(all.containsAll(listOf("PNG", "TXT", "MP4")))
        assertEquals(all.size, all.distinctBy { it.uppercase() }.size, "ZIP is not sent twice")
    }

    @Test
    fun everythingIsCapturedByDefaultAndTurningItOffIsRemembered() {
        val config = AppConfig(dir.path)
        assertTrue(CaptureAll.ANY in config.fileExtensions)
        config.fileExtensions = config.fileExtensions - CaptureAll.ANY
        config.save()
        assertEquals(config.defFileExtensions, AppConfig(dir.path).apply { load() }.fileExtensions)
    }

    /** Upstream's installer has the same product code as this fork's: offering it would replace this version. */
    @Test
    fun updatesComeFromTheForkAndTheVersionFitsAnMsi() {
        val config = UpdateChecker.loadConfig()!!
        assertTrue("/Erchies/xdm/" in config.updateCheckUrl, config.updateCheckUrl)
        assertTrue("/Erchies/xdm/" in config.downloadUrl, config.downloadUrl)
        assertTrue(Regex("""\d+\.\d+\.\d+""").matches(config.currentVersion), config.currentVersion)
        assertTrue(UpdateChecker.compareVersions(config.currentVersion, "9.0.13") > 0)
        assertTrue(UpdateChecker.compareVersions("8.0.25.9", config.currentVersion) < 0, "the C# releases are older")
    }
}
