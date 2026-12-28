package com.supershade.domain.notification

/**
 * Media notifications the user swiped away: hidden until their player next starts playing.
 * A player that was playing at the swipe has to stop first, or the notification would be back
 * at once. Not thread-safe: use from the main thread.
 */
class HiddenUntilPlay {
    /** key -> the player's package. */
    private val hidden = mutableMapOf<String, String>()
    /** Keys whose player has been seen stopped since they were hidden. */
    private val stopped = mutableSetOf<String>()
    private var active: Set<String> = emptySet()

    val keys: Set<String> get() = hidden.keys.toSet()

    operator fun contains(key: String): Boolean = key in hidden

    fun add(key: String, packageName: String) {
        hidden[key] = packageName
        if (packageName !in active) stopped += key else stopped -= key
    }

    /** A saved entry: whether its player stopped meanwhile isn't known, so wait to see it stopped. */
    fun restore(key: String, packageName: String) {
        hidden[key] = packageName
    }

    fun remove(key: String): Boolean {
        stopped -= key
        return hidden.remove(key) != null
    }

    /**
     * [playing] players are playing now; [busy] ones are playing or only between states
     * (buffering, skipping), which doesn't count as stopped. Returns the keys to bring back.
     */
    fun onPlayback(playing: Set<String>, busy: Set<String>): List<String> {
        active = busy
        val due = mutableListOf<String>()
        hidden.forEach { (key, pkg) ->
            if (pkg !in busy) stopped += key
            else if (pkg in playing && key in stopped) due += key
        }
        return due
    }
}
