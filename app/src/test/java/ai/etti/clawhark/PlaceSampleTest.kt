package ai.etti.clawhark

import org.junit.Assert.*
import org.junit.Test

class PlaceSampleTest {
    @Test fun neverGuessWhereAnOldRecordingWasMade() {
        assertNull(PlaceSample.encode(5, 1.0, 1.0, -1, 50f))
        assertNull(PlaceSample.encode(5, 1.0, 1.0, 600001, 50f))
        assertNull(PlaceSample.encode(5, 1.0, 1.0, 0, 800f))
        assertNull(PlaceSample.encode(5, Double.NaN, 1.0, 0, 50f))
        assertNull(PlaceSample.encode(-1, 1.0, 1.0, 0, 50f))
        assertEquals("35,55.123,37.654,80,100", PlaceSample.encode(35,55.12307,37.65444,80,8f))
    }

    @Test fun locationIsBoundToTheSpecificUpload() {
        val noFix = PilotReceipt("x", 10, "sha")
        assertEquals("clawhark-v1\nx\n10\nsha", noFix.message)
        assertEquals(noFix.message + "\nplace", noFix.copy(place="place").message)
    }
}
