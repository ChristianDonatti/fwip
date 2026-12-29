package io.github.christiandonatti.fwip.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PullDistanceTest {
    @Test fun `after a refresh the next drag up is all for the list`() {
        val pull = PullDistance(200f)
        pull.down(900f)
        assertTrue(pull.release())
        assertEquals(0f, pull.up(-300f), 0f)
        assertFalse(pull.active)
    }

    @Test fun `going back up undoes the pull before the list moves`() {
        val pull = PullDistance(200f)
        pull.down(100f)
        assertEquals(-60f, pull.up(-60f), 0f)
        assertEquals(-40f, pull.up(-60f), 0f)
        assertFalse(pull.release())
    }

    @Test fun `a short pull does not refresh`() {
        val pull = PullDistance(200f)
        pull.down(300f)
        assertEquals(0.75f, pull.fraction, 0.001f)
        assertFalse(pull.release())
        assertEquals(0f, pull.fraction, 0f)
    }
}
