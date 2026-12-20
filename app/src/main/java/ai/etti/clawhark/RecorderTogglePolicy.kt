package ai.etti.clawhark

object RecorderTogglePolicy {
    @androidx.annotation.StringRes
    fun buttonLabel(recorderEnabled: Boolean): Int {
        return if (recorderEnabled) R.string.recorder_settings_on else R.string.recorder_settings_off
    }
}
