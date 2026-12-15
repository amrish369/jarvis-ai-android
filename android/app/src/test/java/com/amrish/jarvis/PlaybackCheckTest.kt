package com.amrish.jarvis

import com.amrish.jarvis.autopilot.PlaybackCheck
import com.amrish.jarvis.autopilot.PlaybackCheck.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackCheckTest {
    private val yt = "com.google.android.youtube"

    @Test fun playbackGoals() {
        assertTrue(PlaybackCheck.wantsPlayback("YouTube par Kesariya song play karo"))
        assertTrue(PlaybackCheck.wantsPlayback("Arijit Singh ka hindi gaana chalao"))
        assertTrue(PlaybackCheck.wantsPlayback("tum hi ho bajao"))
        assertTrue(PlaybackCheck.wantsPlayback("open youtube and play lofi"))
        assertTrue(PlaybackCheck.wantsPlayback("कोई हिंदी गाना बजाओ"))
        assertFalse(PlaybackCheck.wantsPlayback("youtube kholo"))
        assertFalse(PlaybackCheck.wantsPlayback("youtube par kesariya search karo"))
        assertFalse(PlaybackCheck.wantsPlayback("torch chala do"))
        assertFalse(PlaybackCheck.wantsPlayback("kal subah 6 baje ka alarm lagao"))
    }

    @Test fun searchResultsAreNotPlayback() {
        val results = listOf("id:$yt:id/results", "desc:Kesariya - Brahmastra - 4 minutes, 29 seconds - Sony Music - play video", "desc:Search")
        assertEquals(Result.NOT_IN_PLAYER, PlaybackCheck.classify(false, false, yt, results))
    }

    @Test fun verifiedPlayback() {
        val player = listOf("id:$yt:id/watch_player", "desc:Pause video")
        assertEquals(Result.PLAYING, PlaybackCheck.classify(false, false, yt, player))
        assertEquals(Result.PLAYING, PlaybackCheck.classify(true, false, yt, listOf("id:$yt:id/watch_player")))
        // Audio alone counts when nothing was playing before the task.
        assertEquals(Result.PLAYING, PlaybackCheck.classify(true, false, yt, emptyList()))
    }

    @Test fun oldMusicIsNotSuccess() {
        // Something was already playing before the task and no player is visible: not verified.
        assertEquals(Result.NOT_IN_PLAYER, PlaybackCheck.classify(true, true, yt, listOf("desc:Search")))
        assertEquals(Result.UNKNOWN, PlaybackCheck.classify(true, true, "com.android.launcher", emptyList()))
    }

    @Test fun pausedOrFailedPlayer() {
        val paused = listOf("id:$yt:id/watch_player", "desc:Play video")
        assertEquals(Result.PLAYER_PAUSED, PlaybackCheck.classify(false, false, yt, paused))
        // Loading: player open, no controls, no audio yet.
        assertEquals(Result.PLAYER_PAUSED, PlaybackCheck.classify(false, false, yt, listOf("id:$yt:id/player_view")))
    }

    @Test fun picksMostRelevantVideoSkippingAdsAndShorts() {
        val labels = listOf(
            "Search",
            "Sponsored - Buy shoes now - 0 minutes, 30 seconds",
            "Kesariya #shorts - play Short",
            "Top Bollywood hits 2024 - 1 hour, 2 minutes - play video",
            "Kesariya - Brahmastra | Arijit Singh - 4 minutes, 29 seconds - play video",
            "Kesariya Lofi - 3 minutes - play video"
        )
        assertEquals(4, PlaybackCheck.bestResult("Kesariya Arijit Singh", labels, emptySet()))
        // A result that was already tried is skipped on recovery.
        assertEquals(5, PlaybackCheck.bestResult("Kesariya Arijit Singh", labels, setOf(labels[4])))
        assertNull(PlaybackCheck.bestResult("kesariya", listOf("Search", "Voice search", "Filters"), emptySet()))
        // Hindi YouTube UI durations.
        assertEquals(0, PlaybackCheck.bestResult("tum hi ho", listOf("Tum Hi Ho - Aashiqui 2 - 4 मिनट, 22 सेकंड"), emptySet()))
    }

    @Test fun queryFromGoal() {
        assertEquals("Kesariya song", PlaybackCheck.queryFrom("YouTube par Kesariya song play karo"))
    }
}
