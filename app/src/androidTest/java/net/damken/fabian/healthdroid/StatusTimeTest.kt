package net.damken.fabian.healthdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StatusTimeTest {
    @Test fun latestFlipMustBeDownAndHaveAValidNonFutureTimestamp() {
        val now = parseTimestamp("2025-02-03T11:00:00Z")!!
        val down = JSONArray("""[{"timestamp":"2025-02-03T10:00:00Z","up":0},{"timestamp":"2025-02-03T09:00:00Z","up":1}]""")
        assertEquals(parseTimestamp("2025-02-03T10:00:00Z"), latestDownSince(down, now))
        assertNull(latestDownSince(JSONArray("[]"), now))
        assertNull(latestDownSince(JSONArray("""[{"timestamp":"2025-02-03T10:00:00Z","up":1}]"""), now))
        assertNull(latestDownSince(JSONArray("""[{"timestamp":"2025-02-03T12:00:00Z","up":0}]"""), now))
        assertNull(latestDownSince(JSONArray("""[{"timestamp":"invalid","up":0}]"""), now))
    }

    @Test fun flipResponsesSupportDocumentedAndWrappedFormats() {
        val now = parseTimestamp("2025-02-03T11:00:00Z")!!
        val array = """[{"timestamp":"2025-02-03T10:00:00Z","up":0}]"""
        val expected = parseTimestamp("2025-02-03T10:00:00Z")
        assertEquals(expected, downSinceFromResponse(array, now))
        assertEquals(expected, downSinceFromResponse("""{"flips":$array}""", now))
        assertThrows(org.json.JSONException::class.java) { downSinceFromResponse("{}", now) }
    }
}
