package io.github.christiandonatti.fwip.book.scene

import androidx.annotation.StringRes
import io.github.christiandonatti.fwip.R
import io.github.christiandonatti.fwip.str

/**
 * Places to read in: the book lies on a desk, on a rug by the fire, on a blanket up a mountain...
 * Each one is a picture seen from above with moving touches on top ([topDownTouches]).
 * On an upright screen the picture is turned a quarter ([lightOnRight]).
 * [cover] is the board colour that suits the place.
 */
enum class Scene(
    @StringRes private val labelRes: Int,
    val cover: Long,
    val sound: Ambience,
    /** Which side of the photo its light comes from: that side goes to the top on an upright screen. */
    val lightOnRight: Boolean = false,
) {
    Desk(R.string.scene_desk, 0xFF5B3A29, Ambience.Room),
    Library(R.string.scene_library, 0xFF3F2A22, Ambience.Library),
    Fireplace(R.string.scene_fireplace, 0xFF6B2E25, Ambience.Fire),
    Mountain(R.string.scene_mountain, 0xFF2F4A5A, Ambience.Wind, lightOnRight = true),
    Park(R.string.scene_park, 0xFF34503A, Ambience.Park),
    Rain(R.string.scene_rain, 0xFF2B3446, Ambience.Rain),
    Beach(R.string.scene_beach, 0xFF7A4B3A, Ambience.Waves, lightOnRight = true),
    Night(R.string.scene_night, 0xFF1F2A44, Ambience.Night, lightOnRight = true);

    val label: String get() = str(labelRes)
}

/** The sound of each place, made on the fly (no recordings): see [AmbientSound]. */
enum class Ambience { Room, Library, Fire, Wind, Park, Rain, Waves, Night }
