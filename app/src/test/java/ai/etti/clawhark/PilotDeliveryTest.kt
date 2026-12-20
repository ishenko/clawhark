package ai.etti.clawhark

import org.junit.Assert.*
import org.junit.Test

class PilotDeliveryTest {
    private val name = "chunk_2026-12-20_10-21-22_456.m4a"
    private val sha = "a".repeat(64)

    @Test fun onlyExactDurableAcknowledgementAllowsDeletion() {
        val expected = "stored $name 123 $sha"
        val file = PilotReceipt(name, 123, sha)
        assertEquals("clawhark-v1\n$name\n123\n$sha", file.message)
        for (code in listOf(200, 201)) assertTrue(file.accepted(code, expected))
        for (code in listOf(202,204,302,401,409,507)) assertFalse(file.accepted(code, expected))
        for (wrong in listOf("", "$expected!", expected.replace("123", "124"),
            expected.replace(sha, "b".repeat(64)), expected.replace("456", "457"))) {
            assertFalse(file.accepted(201, wrong))
        }
    }

    @Test fun responseMustEndExactlyAtTheReceipt() {
        val file = PilotReceipt(name, 123, sha)
        val expected = "stored $name 123 $sha"
        assertTrue(file.readAccepted(201, expected.byteInputStream()))
        assertFalse(file.readAccepted(201, (expected + "\nignored").byteInputStream()))
        assertFalse(file.readAccepted(200, (expected + "x".repeat(8192)).byteInputStream()))
    }

    @Test fun wifiMustBeValidatedAndNotAVpnOrBluetoothProxy() {
        assertTrue(PilotReceipt.wifi(true, true, true))
        assertFalse(PilotReceipt.wifi(false, true, true))
        assertFalse(PilotReceipt.wifi(true, false, true))
        assertFalse(PilotReceipt.wifi(true, true, false))
    }
}
