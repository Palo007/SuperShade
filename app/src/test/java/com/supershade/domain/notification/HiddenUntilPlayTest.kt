package com.supershade.domain.notification

import org.junit.Assert.assertEquals
import org.junit.Test

class HiddenUntilPlayTest {
    private val none = emptySet<String>()
    private val player = setOf("p")

    @Test
    fun hiddenWhilePaused_comesBackOnPlay() {
        val h = HiddenUntilPlay()
        h.add("k", "p")
        assertEquals(emptyList<String>(), h.onPlayback(none, none))
        assertEquals(listOf("k"), h.onPlayback(player, player))
    }

    @Test
    fun hiddenWhilePlaying_needsAStopFirst() {
        val h = HiddenUntilPlay()
        h.onPlayback(player, player)
        h.add("k", "p")
        assertEquals(emptyList<String>(), h.onPlayback(player, player))
        // Skipping to the next track is not a stop.
        assertEquals(emptyList<String>(), h.onPlayback(none, player))
        assertEquals(emptyList<String>(), h.onPlayback(player, player))
        h.onPlayback(none, none)
        assertEquals(listOf("k"), h.onPlayback(player, player))
    }

    @Test
    fun restoredWhilePlaying_needsAStopFirst() {
        val h = HiddenUntilPlay()
        h.restore("k", "p")
        assertEquals(emptyList<String>(), h.onPlayback(player, player))
        h.onPlayback(none, none)
        assertEquals(listOf("k"), h.onPlayback(player, player))
    }

    @Test
    fun removedKeyDoesNotComeBack() {
        val h = HiddenUntilPlay()
        h.add("k", "p")
        h.remove("k")
        assertEquals(emptyList<String>(), h.onPlayback(player, player))
    }
}
