package ai.etti.clawhark

import org.junit.Assert.assertEquals
import org.junit.Test

class RecorderTogglePolicyTest {
    @Test
    fun buttonLabelRoutesRecorderControlToSettings() {
        assertEquals(R.string.recorder_settings_off, RecorderTogglePolicy.buttonLabel(recorderEnabled = false))
        assertEquals(R.string.recorder_settings_on, RecorderTogglePolicy.buttonLabel(recorderEnabled = true))
    }
}
