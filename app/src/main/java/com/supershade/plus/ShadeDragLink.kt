package com.supershade.plus

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * How far the shade panel has been pulled up towards closing, 0 (resting) to 1 (off the top).
 * ShadeRoot publishes it; the window manager eases the blur behind the shade out with it, so the
 * blur is gone when the panel is, instead of lingering for a moment after it has left.
 */
object ShadeDragLink {
    val fraction = MutableStateFlow(0f)
}
