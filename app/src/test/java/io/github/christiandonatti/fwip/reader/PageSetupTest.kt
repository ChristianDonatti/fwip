package io.github.christiandonatti.fwip.reader

import androidx.compose.ui.unit.IntSize
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class PageSetupTest {
    @Test
    fun comesBackTheSame() {
        val setup = PageSetup(turn = TurnStyle.entries.last(), spread = SpreadMode.entries.last(), fit = PageFit.entries.last(), manga = true, crop = false, book3d = true)
        assertEquals(setup, PageSetup.fromJson(setup.toJson()))
    }

    @Test
    fun whatIsMissingComesFromTheGeneralSetup() {
        val base = PageSetup(manga = true, crop = false)
        assertEquals(base, PageSetup.fromJson(JSONObject("""{"turn":"NoSuchTurn"}"""), base))
    }

    @Test
    fun fillingTakesTheWidthAndStartsAtTheTop() {
        // A comic page on a wide screen: taller than the screen once it takes all the width.
        val r = SpreadLayout.fill(IntSize(1000, 1500), Slot.Full, 1200f, 800f)
        assertEquals(0f, r.left)
        assertEquals(0f, r.top)
        assertEquals(1200f, r.width)
        assertEquals(1800f, r.height)
    }

    @Test
    fun fillingAPairKeepsEachPageOnItsSide() {
        val left = SpreadLayout.fill(IntSize(1000, 1500), Slot.Left, 1200f, 800f)
        val right = SpreadLayout.fill(IntSize(1000, 1500), Slot.Right, 1200f, 800f)
        assertEquals(600f, left.right)
        assertEquals(600f, right.left)
        assertEquals(900f, right.height)
    }

    @Test
    fun aWidePageIsLeftWhole() {
        val size = IntSize(2000, 1000)
        assertEquals(SpreadLayout.fit(size, Slot.Full, 800f, 1200f), SpreadLayout.fill(size, Slot.Full, 800f, 1200f))
    }
}
