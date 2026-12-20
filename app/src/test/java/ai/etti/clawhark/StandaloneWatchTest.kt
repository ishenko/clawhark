package ai.etti.clawhark

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test

class StandaloneWatchTest {
    private val source = File("src/main/java/ai/etti/clawhark")
    private val res = File("src/main/res")

    @Test
    fun watchControlsShareTheCompanionPreferences() {
        val settings = source.resolve("SettingsActivity.kt").readText()
        val layout = res.resolve("layout/activity_settings.xml").readText()
        for ((id, setting) in listOf("phoneRelayBtn" to "PhoneRelay", "diagnosticsBtn" to "DiagnosticsUpload")) {
            assertTrue(id, layout.contains("@+id/$id"))
            assertTrue(id, settings.contains("R.id.$id"))
            assertTrue(setting, settings.contains("RecorderSettings.set${setting}Enabled(this, next)"))
            assertTrue(setting, settings.contains("RecorderSettings.is${setting}Enabled(this)"))
        }
    }

    @Test
    fun watchCannotRevokeAnExistingLinkWhenDeviceCodeLoginIsUnavailable() {
        val flow = source.resolve("MainActivity.kt").readText()
            .substringAfter("private fun startDriveLinkFlow").substringBefore("private fun updateDriveAuthUi")
        val guard = flow.indexOf("!AuthManager.canLinkOnWatch()")
        assertTrue(guard >= 0)
        assertTrue(flow.indexOf("AuthManager.clearAuth()") > guard)
    }

    @Test
    fun missingPermissionsHaveAnExplicitRetryInsteadOfAPermanentStartingMessage() {
        val main = source.resolve("MainActivity.kt").readText()
        val ui = main.substringAfter("private fun updateUI()").substringBefore("private fun handleExternalControlIntent")
        assertTrue(ui.contains("missingRequiredPermissions().isNotEmpty()"))
        assertTrue(ui.contains("R.string.permissions_missing"))
        assertTrue(main.contains("permissionBtn.setOnClickListener"))
    }

    @Test
    fun recordingAndSettingsStringsHaveMatchingRussianFormattingArguments() {
        fun messages(locale: String): Map<String, String> {
            val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(res.resolve("values$locale/recorder.xml"))
            val strings = xml.getElementsByTagName("string")
            return (0 until strings.length).associate { i ->
                val item = strings.item(i)
                item.attributes.getNamedItem("name").nodeValue to item.textContent
            }
        }
        val en = messages("")
        val ru = messages("-ru")
        assertEquals(en.keys, ru.keys)
        val argument = Regex("%[0-9]+[$][ds]")
        fun args(text: String) = argument.findAll(text).map { it.value }.sorted().toList()
        en.forEach { (key, text) ->
            assertTrue(key, ru.getValue(key).isNotBlank())
            assertEquals(key, args(text), args(ru.getValue(key)))
        }
    }
}
