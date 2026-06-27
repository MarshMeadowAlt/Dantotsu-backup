package ani.dantotsu.media.anime

import android.content.Context
import android.os.Looper
import androidx.media3.common.BasePlayer
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import ani.dantotsu.parsers.Video
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.MPVNode
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

class MpvPlayerWrapper(
    val context: Context,
    val playerView: AniyomiMPVView
) : BasePlayer() {

    private val listeners = mutableListOf<Player.Listener>()
    private var currentVideo: Video? = null

    val mpv: MPV?
        get() = playerView.mpv

    init {
        playerView.isExiting = false
    }

    fun loadVideo(video: Video?, startPositionMs: Long = 0L) {
        if (video == null) return
        currentVideo = video

        val headers = video.file.headers
        if (headers.isNotEmpty()) {
            val httpHeaderString = headers.map { (key, value) ->
                key + ": " + value.replace(",", "\\,")
            }.joinToString(",")
            mpv?.setOptionString("http-header-fields", httpHeaderString)
        }

        mpv?.command("loadfile", video.file.url)
        if (startPositionMs > 0) {
            seekTo(startPositionMs)
        }
    }

    override fun addListener(listener: Player.Listener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener)
        }
    }

    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)
    }

    override fun getApplicationLooper(): Looper {
        return Looper.getMainLooper()
    }

    override fun getAvailableCommands(): Player.Commands {
        return Player.Commands.EMPTY
    }

    override fun getPlayWhenReady(): Boolean {
        return mpv?.getPropertyBoolean("pause") == false
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        mpv?.setPropertyBoolean("pause", !playWhenReady)
        listeners.forEach { it.onPlayWhenReadyChanged(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) }
    }

    override fun getPlaybackState(): Int {
        val durationVal = duration
        return if (durationVal > 0) Player.STATE_READY else Player.STATE_BUFFERING
    }

    override fun getPlaybackParameters(): PlaybackParameters {
        val speed = (mpv?.getPropertyDouble("speed") ?: 1.0).toFloat()
        return PlaybackParameters(speed)
    }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        mpv?.setPropertyDouble("speed", playbackParameters.speed.toDouble())
        listeners.forEach { it.onPlaybackParametersChanged(playbackParameters) }
    }

    override fun getDuration(): Long {
        val dur = mpv?.getPropertyDouble("duration") ?: 0.0
        return (dur * 1000.0).toLong()
    }

    override fun getCurrentPosition(): Long {
        val pos = mpv?.getPropertyDouble("time-pos") ?: 0.0
        return (pos * 1000.0).toLong()
    }

    override fun getBufferedPosition(): Long {
        return currentPosition + 10000L // Fake buffer position
    }

    override fun getTotalBufferedDuration(): Long {
        return 10000L
    }

    override fun seekTo(mediaItemIndex: Int, positionMs: Long, seekCommand: Int, isAutoPlay: Boolean) {
        val seconds = positionMs.toDouble() / 1000.0
        mpv?.command("seek", seconds.toString(), "absolute")
        listeners.forEach {
            it.onPositionDiscontinuity(
                Player.PositionInfo(null, mediaItemIndex, null, 0, positionMs, positionMs, -1, -1),
                Player.PositionInfo(null, mediaItemIndex, null, 0, positionMs, positionMs, -1, -1),
                Player.DISCONTINUITY_REASON_SEEK
            )
        }
    }

    override fun getCurrentTracks(): Tracks {
        val groups = mutableListOf<Tracks.Group>()
        val trackListString = mpv?.getPropertyString("track-list") ?: "[]"
        val json = Json { ignoreUnknownKeys = true }
        val mpvTracks = try {
            json.decodeFromString<List<MpvTrack>>(trackListString)
        } catch (e: Exception) {
            emptyList()
        }

        mpvTracks.forEach { track ->
            val trackType = when (track.type) {
                "sub" -> C.TRACK_TYPE_TEXT
                "audio" -> C.TRACK_TYPE_AUDIO
                else -> -1
            }
            if (trackType != -1) {
                val format = Format.Builder()
                    .setId(track.id.toString())
                    .setLanguage(track.lang ?: "und")
                    .setLabel(track.title ?: (if (trackType == C.TRACK_TYPE_TEXT) "Subtitle" else "Audio"))
                    .build()
                val mediaTrackGroup = TrackGroup(format)
                val trackSupport = intArrayOf(C.FORMAT_HANDLED)
                val trackSelected = booleanArrayOf(track.selected)
                val group = Tracks.Group(mediaTrackGroup, false, trackSupport, trackSelected)
                groups.add(group)
            }
        }
        return Tracks(groups)
    }

    val videoFormat: Format?
        get() {
            val w = mpv?.getPropertyInt("video-params/w") ?: 0
            val h = mpv?.getPropertyInt("video-params/h") ?: 0
            val rot = mpv?.getPropertyInt("video-params/rotate") ?: 0
            if (w == 0 || h == 0) return null
            return Format.Builder()
                .setWidth(w)
                .setHeight(h)
                .setRotationDegrees(rot)
                .build()
        }

    fun setMediaSource(mediaSource: Any, positionMs: Long) {
        currentVideo?.let { loadVideo(it, positionMs) }
    }

    fun setMediaSource(mediaSource: Any) {
        currentVideo?.let { loadVideo(it, 0L) }
    }

    override fun stop() {
        mpv?.command("stop")
    }

    override fun release() {
        playerView.isExiting = true
    }

    override fun getTrackSelectionParameters(): androidx.media3.common.TrackSelectionParameters {
        return androidx.media3.common.TrackSelectionParameters.DEFAULT_WITHOUT_CONTEXT
    }

    override fun setTrackSelectionParameters(parameters: androidx.media3.common.TrackSelectionParameters) {
        // No-op
    }

    override fun getDeviceVolume(): Int = 0
    override fun isDeviceMuted(): Boolean = false
    override fun setDeviceVolume(volume: Int, flags: Int) {}
    override fun setDeviceVolume(volume: Int) {}
    override fun increaseDeviceVolume(flags: Int) {}
    override fun increaseDeviceVolume() {}
    override fun decreaseDeviceVolume(flags: Int) {}
    override fun decreaseDeviceVolume() {}
    override fun setDeviceMuted(muted: Boolean, flags: Int) {}
    override fun setDeviceMuted(muted: Boolean) {}

    // BasePlayer abstract methods overrides
    override fun getMaxSeekToPreviousPosition(): Long = 0L
    override fun setPlaylistMetadata(p0: MediaMetadata) {}
    override fun getCurrentTimeline(): Timeline = Timeline.EMPTY
    override fun getCurrentPeriodIndex(): Int = 0
    override fun isPlayingAd(): Boolean = false
    override fun getCurrentAdGroupIndex(): Int = -1
    override fun getCurrentAdIndexInAdGroup(): Int = -1
    override fun getContentPosition(): Long = currentPosition
    override fun getContentBufferedPosition(): Long = bufferedPosition
    override fun getAudioAttributes(): androidx.media3.common.AudioAttributes = androidx.media3.common.AudioAttributes.DEFAULT
    override fun setVolume(p0: Float) {}
    override fun getVolume(): Float = 1f
    override fun clearVideoSurface() {}
    override fun clearVideoSurface(p0: android.view.Surface?) {}
    override fun setVideoSurface(p0: android.view.Surface?) {}
    override fun setVideoSurfaceHolder(p0: android.view.SurfaceHolder?) {}
    override fun clearVideoSurfaceHolder(p0: android.view.SurfaceHolder?) {}
    override fun setVideoSurfaceView(p0: android.view.SurfaceView?) {}
    override fun clearVideoSurfaceView(p0: android.view.SurfaceView?) {}
    override fun setVideoTextureView(p0: android.view.TextureView?) {}
    override fun clearVideoTextureView(p0: android.view.TextureView?) {}
    override fun getVideoSize(): androidx.media3.common.VideoSize = androidx.media3.common.VideoSize.UNKNOWN
    override fun getSurfaceSize(): androidx.media3.common.util.Size = androidx.media3.common.util.Size.UNKNOWN
    override fun getCurrentCues(): androidx.media3.common.text.CueGroup = androidx.media3.common.text.CueGroup.EMPTY_TIME_ZERO
    override fun getDeviceInfo(): androidx.media3.common.DeviceInfo = androidx.media3.common.DeviceInfo.UNKNOWN
    override fun setAudioAttributes(p0: androidx.media3.common.AudioAttributes, p1: Boolean) {}

    // Missing abstract members from recent compile run
    override fun setMediaItems(p0: List<MediaItem>, p1: Boolean) {}
    override fun setMediaItems(p0: List<MediaItem>, p1: Int, p2: Long) {}
    override fun addMediaItems(p0: Int, p1: List<MediaItem>) {}
    override fun replaceMediaItems(p0: Int, p1: Int, p2: List<MediaItem>) {}
    override fun removeMediaItems(p0: Int, p1: Int) {}
    override fun moveMediaItems(p0: Int, p1: Int, p2: Int) {}
    override fun prepare() {}
    override fun getPlaybackSuppressionReason(): Int = Player.PLAYBACK_SUPPRESSION_REASON_NONE
    override fun getPlayerError(): PlaybackException? = null
    override fun setRepeatMode(p0: Int) {}
    override fun getRepeatMode(): Int = Player.REPEAT_MODE_OFF
    override fun setShuffleModeEnabled(p0: Boolean) {}
    override fun getShuffleModeEnabled(): Boolean = false
    override fun isLoading(): Boolean = false
    override fun getSeekBackIncrement(): Long = 10000L
    override fun getSeekForwardIncrement(): Long = 10000L
    override fun getMediaMetadata(): MediaMetadata = MediaMetadata.EMPTY
    override fun getPlaylistMetadata(): MediaMetadata = MediaMetadata.EMPTY
    override fun getCurrentMediaItemIndex(): Int = 0
}

@Serializable
data class MpvTrack(
    val id: Int,
    val type: String,
    val title: String? = null,
    val lang: String? = null,
    val selected: Boolean = false,
    val default: Boolean = false
)
