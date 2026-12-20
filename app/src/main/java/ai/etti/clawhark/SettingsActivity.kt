package ai.etti.clawhark

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import org.json.JSONObject
import java.io.File

/**
 * Wear-friendly settings screen. Holds the user-meaningful options that are safe
 * to change without destabilising the 16-hour battery/capture contract:
 *  - Heart rate / health sensors on or off (mic is never affected)
 *  - Network preference, phone relay and diagnostic uploads
 *  - Drive connection state + Disconnect
 *  - Destination folder + app version (informational)
 */
class SettingsActivity : Activity() {

    private lateinit var recorderBtn: Button
    private lateinit var pauseWhenNotWornBtn: Button
    private lateinit var pauseWhileAsleepBtn: Button
    private lateinit var healthBtn: Button
    private lateinit var wifiOnlyBtn: Button
    private lateinit var phoneRelayBtn: Button
    private lateinit var diagnosticsBtn: Button
    private lateinit var driveStateText: TextView
    private lateinit var disconnectBtn: Button
    private val mainHandler = Handler(Looper.getMainLooper())
    private var disconnectArmed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        RoundScreenInsets.apply(findViewById(R.id.settingsScroll))
        AuthManager.init(this)

        recorderBtn = findViewById(R.id.recorderBtn)
        pauseWhenNotWornBtn = findViewById<Button>(R.id.pauseWhenNotWornBtn).apply {
            setOnClickListener {
                RecorderSettings.setPauseWhenNotWorn(
                    this@SettingsActivity, !RecorderSettings.pausesWhenNotWorn(this@SettingsActivity)
                )
                renderRecorder()
            }
        }
        pauseWhileAsleepBtn = findViewById<Button>(R.id.pauseWhileAsleepBtn).apply {
            setOnClickListener {
                RecorderSettings.setPauseWhileAsleep(
                    this@SettingsActivity, !RecorderSettings.pausesWhileAsleep(this@SettingsActivity)
                )
                renderRecorder()
            }
        }
        healthBtn = findViewById(R.id.healthBtn)
        wifiOnlyBtn = findViewById(R.id.wifiOnlyBtn)
        phoneRelayBtn = findViewById(R.id.phoneRelayBtn)
        diagnosticsBtn = findViewById(R.id.diagnosticsBtn)
        driveStateText = findViewById(R.id.driveStateText)
        disconnectBtn = findViewById(R.id.disconnectBtn)
        val versionName = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: Exception) {
            null
        }
        findViewById<TextView>(R.id.versionText).text = "ClawHark ${versionName ?: ""}".trim()

        recorderBtn.setOnClickListener {
            if (RecorderSettings.isRecorderEnabled(this)) {
                AppLog.i("Settings", "Tap-to-disable ignored; Settings requires a long press")
                Toast.makeText(this, getString(R.string.hold_to_disable), Toast.LENGTH_SHORT).show()
            } else {
                setRecorderEnabledFromSettings(true)
            }
        }
        recorderBtn.setOnLongClickListener {
            if (RecorderSettings.isRecorderEnabled(this)) {
                setRecorderEnabledFromSettings(false)
                true
            } else {
                false
            }
        }

        healthBtn.setOnClickListener {
            val next = !RecorderSettings.isHealthMonitoringEnabled(this)
            RecorderSettings.setHealthMonitoringEnabled(this, next)
            applyHealthSettingToRecorder(next)
            renderHealth()
        }

        wifiOnlyBtn.setOnClickListener {
            val next = !RecorderSettings.isUploadWifiOnly(this)
            RecorderSettings.setUploadWifiOnly(this, next)
            renderUploads()
        }

        phoneRelayBtn.setOnClickListener {
            val next = !RecorderSettings.isPhoneRelayEnabled(this)
            RecorderSettings.setPhoneRelayEnabled(this, next)
            renderUploads()
        }
        diagnosticsBtn.setOnClickListener {
            val next = !RecorderSettings.isDiagnosticsUploadEnabled(this)
            RecorderSettings.setDiagnosticsUploadEnabled(this, next)
            renderUploads()
        }

        disconnectBtn.setOnClickListener { onDisconnectTapped() }
    }

    override fun onResume() {
        super.onResume()
        renderRecorder()
        renderHealth()
        renderUploads()
        renderDriveState()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun renderRecorder() {
        pauseWhileAsleepBtn.text = if (RecorderSettings.pausesWhileAsleep(this)) {
            getString(R.string.sleep_on)
        } else {
            getString(R.string.sleep_off)
        }
        pauseWhenNotWornBtn.text = if (RecorderSettings.pausesWhenNotWorn(this)) {
            getString(R.string.swap_on)
        } else {
            getString(R.string.swap_off)
        }
        recorderBtn.text = if (RecorderSettings.isRecorderEnabled(this)) {
            getString(R.string.recorder_enabled)
        } else {
            getString(R.string.recorder_disabled)
        }
    }

    private fun setRecorderEnabledFromSettings(enabled: Boolean) {
        RecorderSettings.setRecorderEnabled(this, enabled)
        if (enabled) {
            AppLog.w("Settings", "User enabled always-on recorder from Settings")
            RecorderRecoveryState.clear(this, "settings-enabled")
            ContextCompat.startForegroundService(
                this,
                Intent(this, RecordingService::class.java).apply {
                    action = RecordingService.ACTION_ENSURE_RECORDING
                    putExtra(RecordingService.EXTRA_REASON, "settings-enable")
                }
            )
            Toast.makeText(this, getString(R.string.recording_enabled), Toast.LENGTH_SHORT).show()
        } else {
            AppLog.w("Settings", "User manually disabled recorder from Settings")
            startService(Intent(this, RecordingService::class.java).apply {
                action = RecordingService.ACTION_DISABLE_FROM_SETTINGS
            })
            Toast.makeText(this, getString(R.string.recording_disabled), Toast.LENGTH_SHORT).show()
        }
        requestComplicationRefresh()
        renderRecorder()
    }

    private fun requestComplicationRefresh() {
        runCatching {
            listOf(
                RecordingComplicationService::class.java,
                HeartRateComplicationService::class.java,
                StressComplicationService::class.java
            ).forEach { provider ->
                ComplicationDataSourceUpdateRequester
                    .create(this, ComponentName(this, provider))
                    .requestUpdateAll()
            }
        }.onFailure { AppLog.e("Settings", "Failed to refresh complications", it) }
    }

    private fun renderHealth() {
        healthBtn.text = if (RecorderSettings.isHealthMonitoringEnabled(this)) {
            getString(R.string.heart_on)
        } else {
            getString(R.string.heart_off)
        }
    }

    private fun applyHealthSettingToRecorder(enabled: Boolean) {
        AppLog.w("Settings", "User turned health monitoring ${if (enabled) "on" else "off"} from Settings")
        // A disabled recorder runs no sensors; it reads the setting when it next starts.
        if (RecorderSettings.isRecorderEnabled(this)) {
            runCatching {
                startService(Intent(this, RecordingService::class.java).apply {
                    action = RecordingService.ACTION_APPLY_HEALTH_SETTING
                })
            }.onFailure { AppLog.e("Settings", "Failed to apply health setting", it) }
        }
        requestComplicationRefresh()
        Toast.makeText(
            this,
            if (enabled) getString(R.string.monitoring_on) else getString(R.string.monitoring_off),
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun renderUploads() {
        val pilot = PilotDelivery.enabled(this)
        phoneRelayBtn.isEnabled = !pilot
        wifiOnlyBtn.isEnabled = !pilot
        if (pilot) {
            phoneRelayBtn.setText(R.string.relay_off)
            wifiOnlyBtn.text = getString(R.string.pilot_active, PilotDelivery.host(this))
        } else {
            wifiOnlyBtn.setText(if (RecorderSettings.isUploadWifiOnly(this)) R.string.wifi_on else R.string.wifi_off)
            phoneRelayBtn.setText(if (RecorderSettings.isPhoneRelayEnabled(this)) R.string.relay_on else R.string.relay_off)
        }
        diagnosticsBtn.setText(
            if (RecorderSettings.isDiagnosticsUploadEnabled(this)) R.string.diagnostics_on else R.string.diagnostics_off
        )
    }

    private fun renderDriveState() {
        if (AuthManager.isAuthenticated()) {
            val email = linkedDriveEmail()
            driveStateText.text = if (email != null) {
                getString(R.string.drive_account_folder, email)
            } else {
                getString(R.string.drive_folder)
            }
            disconnectBtn.visibility = View.VISIBLE
            if (!disconnectArmed) disconnectBtn.text = getString(R.string.disconnect)
        } else {
            driveStateText.setText(
                if (AuthManager.canLinkOnWatch()) R.string.drive_unlinked_hint else R.string.drive_no_config
            )
            disconnectArmed = false
            disconnectBtn.text = getString(R.string.disconnect)
            disconnectBtn.visibility = View.GONE
        }
    }

    private fun onDisconnectTapped() {
        if (!disconnectArmed) {
            disconnectArmed = true
            disconnectBtn.text = getString(R.string.confirm_disconnect)
            mainHandler.postDelayed({
                disconnectArmed = false
                if (!isFinishing) renderDriveState()
            }, DISCONNECT_CONFIRM_WINDOW_MS)
            return
        }
        disconnectArmed = false
        // clearAuth() revokes + wipes the shared refresh token; the running service's Drive
        // calls then auth-fail and reset their own cached folder/account state.
        AuthManager.clearAuth()
        AppLog.i("Settings", "User disconnected Drive from settings")
        renderDriveState()
    }

    /** Last-known linked Google account, read from the persisted recorder status. */
    private fun linkedDriveEmail(): String? {
        return try {
            val statusFile = File(filesDir, "status/clawhark_status.json")
            if (!statusFile.exists()) return null
            JSONObject(statusFile.readText())
                .optString("drive_account_email", "")
                .takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        private const val DISCONNECT_CONFIRM_WINDOW_MS = 4_000L
    }
}
