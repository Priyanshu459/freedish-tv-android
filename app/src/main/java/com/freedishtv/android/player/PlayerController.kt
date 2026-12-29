package com.freedishtv.android.player

import androidx.media3.ui.PlayerView
import com.freedishtv.android.domain.model.Channel
import com.freedishtv.android.domain.model.PlayerUiState
import kotlinx.coroutines.flow.StateFlow

interface PlayerController {
    val state: StateFlow<PlayerUiState>

    fun loadChannel(
        channel: Channel,
        usePlaylistHeaders: Boolean,
        retryWithAlternateHeaders: Boolean = true,
    )

    fun play()

    fun pause()

    fun togglePlayPause()

    fun setVolume(volume: Float, muted: Boolean)

    fun seekToSec(positionSec: Long)

    fun seekByDeltaSec(deltaSec: Long)

    fun seekToLiveEdge()

    fun selectQuality(index: Int)

    fun selectAudioTrack(id: Int)

    fun selectSubtitleTrack(id: Int)

    fun bindPlayerView(playerView: PlayerView?)

    fun unbindPlayerView(playerView: PlayerView) {}

    fun release()
}
