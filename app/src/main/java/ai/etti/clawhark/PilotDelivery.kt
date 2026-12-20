package ai.etti.clawhark

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.io.InputStream
import java.net.URL
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class PilotReceipt(val name: String, val size: Long, val sha: String, val place: String? = null) {
    val message get() = "clawhark-v1\n$name\n$size\n$sha" + (place?.let { "\n$it" } ?: "")
    fun accepted(status: Int, body: String) =
        status in 200..201 && body == "stored $name $size $sha"

    fun readAccepted(status: Int, input: InputStream): Boolean {
        val buffer = ByteArray(256)
        var used = 0
        while (used < buffer.size) {
            val n = input.read(buffer, used, buffer.size - used)
            if (n < 0) return accepted(status, String(buffer, 0, used, Charsets.US_ASCII))
            used += n
        }
        return false
    }

    companion object {
        fun wifi(wifi: Boolean, validated: Boolean, direct: Boolean) = wifi && validated && direct
    }
}

/** Opt-in export to the owner's receiver, never a dependency of recording. */
internal object PilotDelivery {
    private const val KEY = "clawhark-pilot-upload-v1"
    private const val STORE = "AndroidKeyStore"
    private const val PREFS = "pilot_delivery"

    fun host(context: Context) = context.getString(R.string.pilot_upload_host)
    fun available(context: Context) = host(context).isNotBlank()

    // Bind consent to this exact destination, not a generic enabled bit.
    fun enabled(context: Context) = available(context) &&
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("host", null) == host(context)

    fun setEnabled(context: Context, on: Boolean) {
        require(available(context))
        if (!on) PlaceSample.set(context, false)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("host", if (on) host(context) else null).apply()
    }

    /** The owner enrolls this public SPKI over paired ADB. The private key never leaves Keystore. */
    @Synchronized
    fun enrollment(context: Context) {
        if (!available(context)) return
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        if (!store.containsAlias(KEY)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE).apply {
                initialize(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256).build())
            }.generateKeyPair()
        }
        val publicKey = store.getCertificate(KEY).publicKey.encoded
        File(context.filesDir, "pilot-public.txt").writeTextAtomically(Base64.encodeToString(publicKey, Base64.NO_WRAP))
    }

    private fun network(context: Context): Network? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val active = cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(active) ?: return null
        return active.takeIf { PilotReceipt.wifi(
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        ) }
    }

    fun ready(context: Context) = enabled(context) && network(context) != null

    suspend fun send(context: Context, file: File): Boolean {
        if (!enabled(context)) return false
        val wifi = network(context) ?: return false
        val size = file.length()
        if (size !in 1L..(64L shl 20)) return false
        return try {
            val timestamp = ManualRecordingDrain.timestampOf(file) ?: return false
            val place = PlaceSample.forUpload(context, timestamp)
            val receipt = PilotReceipt(file.name, size, hash(file), place)
            val store = KeyStore.getInstance(STORE).apply { load(null) }
            val signature = Signature.getInstance("SHA256withECDSA").run {
                initSign(store.getKey(KEY, null) as PrivateKey)
                update(receipt.message.toByteArray())
                Base64.encodeToString(sign(), Base64.NO_WRAP)
            }
            val url = URL("https://" + host(context) + "/v1/audio/" + file.name)
            val conn = wifi.openConnection(url) as HttpsURLConnection
            try {
                conn.connectTimeout = 15_000
                conn.readTimeout = 60_000
                conn.instanceFollowRedirects = false
                conn.requestMethod = "PUT"
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(size)
                conn.setRequestProperty("Content-Type", "application/octet-stream")
                conn.setRequestProperty("X-SHA256", receipt.sha)
                conn.setRequestProperty("X-Signature", signature)
                if (place != null) conn.setRequestProperty("X-Place", place)
                currentCoroutineContext().ensureActive()
                if (!enabled(context) || place != PlaceSample.forUpload(context, timestamp)) return false
                conn.outputStream.use { output ->
                    file.inputStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                        }
                    }
                }
                val status = conn.responseCode
                if (status !in 200..201) {
                    AppLog.w("Pilot", "Receiver HTTP $status; audio retained")
                    return false
                }
                val verified = conn.inputStream.use { receipt.readAccepted(status, it) } &&
                    file.length() == size && hash(file) == receipt.sha
                if (verified && place != null) PlaceSample.forget(context, timestamp)
                verified
            } finally {
                conn.disconnect()
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            AppLog.w("Pilot", "Upload retained: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
