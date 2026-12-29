package io.github.christiandonatti.fwip.ui

import kotlin.math.min

/**
 * How far a list has been pulled down past its top. Material's own box can lose the end of a pull
 * when the spinner's movements interrupt each other, and what is left over then eats the next
 * drags up, so the list looks stuck. Here letting go always starts again from zero.
 */
class PullDistance(private val threshold: Float) {
    private var pulled = 0f

    /** Pulled past the top by [dy]. */
    fun down(dy: Float) { if (dy > 0f) pulled += dy }

    /** The finger goes up by [dy] (negative): what the pull takes back before the list moves. */
    fun up(dy: Float): Float {
        val taken = -min(-dy, pulled)
        pulled += taken
        return if (taken == 0f) 0f else taken
    }

    /** The finger left: whether that was far enough to refresh. */
    fun release(): Boolean {
        val far = pulled * DRAG >= threshold
        pulled = 0f
        return far
    }

    val active: Boolean get() = pulled > 0f

    /** Where the spinner is: 1 at the threshold, slower beyond it. */
    val fraction: Float
        get() {
            val p = pulled * DRAG / threshold
            if (p <= 1f) return p
            val over = min(p - 1f, 2f)
            return 1f + over - over * over / 4f
        }

    private companion object { const val DRAG = 0.5f }
}
