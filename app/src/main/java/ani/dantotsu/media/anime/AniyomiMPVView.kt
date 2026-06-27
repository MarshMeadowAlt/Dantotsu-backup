package ani.dantotsu.media.anime

import android.content.Context
import android.os.Build
import android.os.Environment
import android.util.AttributeSet
import android.view.KeyCharacterMap
import android.view.KeyEvent
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName
import `is`.xyz.mpv.BaseMPVView
import `is`.xyz.mpv.KeyMapping
import `is`.xyz.mpv.MPV

class AniyomiMPVView(context: Context, attributes: AttributeSet?) : BaseMPVView(context, attributes) {

    var isExiting = false

    // Set mpv option
    private fun setSafeOptionString(name: String, value: String) {
        mpv?.setOptionString(name, value)
    }

    /**
     * Returns the video aspect ratio. Rotation is taken into account.
     */
    fun getVideoOutAspect(): Double? {
        return mpv?.getPropertyDouble("video-params/aspect")?.let {
            if (it < 0.001) return 0.0
            if ((mpv?.getPropertyInt("video-params/rotate") ?: 0) % 180 == 90) 1.0 / it else it
        }
    }

    fun init(mpvInst: MPV) {
        this.mpv = mpvInst
        setVo("gpu")
        mpv?.setPropertyBoolean("pause", true)
        setSafeOptionString("profile", "fast")
        setSafeOptionString("hwdec", "auto")

        mpv?.setOptionString("msg-level", "all=warn")

        mpv?.setPropertyBoolean("input-default-bindings", true)

        mpv?.setOptionString("idle", "yes")
        mpv?.setOptionString("ytdl", "no")
        setSafeOptionString("tls-verify", "yes")
        setSafeOptionString("tls-ca-file", "${context.filesDir.path}/mpv/cacert.pem")

        // We handle selecting this in the viewmodel
        mpv?.setOptionString("sid", "no")
        mpv?.setOptionString("aid", "no")

        // Limit demuxer cache since the defaults are too high for mobile devices
        val cacheMegs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) 64 else 32
        setSafeOptionString("demuxer-max-bytes", "${cacheMegs * 1024 * 1024}")
        setSafeOptionString("demuxer-max-back-bytes", "${cacheMegs * 1024 * 1024}")

        val screenshotDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
        screenshotDir.mkdirs()
        mpv?.setOptionString("screenshot-directory", screenshotDir.path)

        // Read speed from PrefManager
        val speedVal = try {
            val defaultSpeedIndex = PrefManager.getVal<Int>(PrefName.DefaultSpeed)
            val speeds = arrayOf(0.25f, 0.33f, 0.5f, 0.66f, 0.75f, 1f, 1.15f, 1.25f, 1.33f, 1.5f, 1.66f, 1.75f, 2f)
            speeds.getOrNull(defaultSpeedIndex) ?: 1f
        } catch (e: Exception) {
            1f
        }
        mpv?.setOptionString("speed", speedVal.toString())

        setupSubtitlesOptions()
        observeProperties()
    }

    private val observedProps = mapOf(
        "time-pos" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
        "duration" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
        "pause" to MPV.mpvFormat.MPV_FORMAT_FLAG,
        "track-list" to MPV.mpvFormat.MPV_FORMAT_NONE,
        "speed" to MPV.mpvFormat.MPV_FORMAT_DOUBLE
    )

    fun observeProperties() {
        for ((name, format) in observedProps) mpv?.observeProperty(name, format)
    }

    fun setupSubtitlesOptions() {
        val showSubs = PrefManager.getVal<Boolean>(PrefName.Subtitles)
        mpv?.setOptionString("sub-visibility", if (showSubs) "yes" else "no")
    }

    fun onKey(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_MULTIPLE || KeyEvent.isModifierKey(event.keyCode)) {
            return false
        }

        var mapped = KeyMapping[event.keyCode]
        if (mapped == null) {
            if (event.isPrintingKey) {
                val map = KeyCharacterMap.load(event.deviceId)
                val codePoint = map.get(event.keyCode, event.metaState)
                val chars = Character.toChars(codePoint)
                mapped = String(chars)
            }
        }

        if (mapped == null) {
            return false
        }

        if (event.isCtrlPressed) mapped = "ctrl+$mapped"
        if (event.isAltPressed) mapped = "alt+$mapped"
        if (event.isShiftPressed && event.keyCode < KeyEvent.KEYCODE_A && event.keyCode > KeyEvent.KEYCODE_Z) {
            mapped = "shift+$mapped"
        }

        if (event.action == KeyEvent.ACTION_DOWN) {
            mpv?.command("keydown", mapped)
        } else if (event.action == KeyEvent.ACTION_UP) {
            mpv?.command("keyup", mapped)
        }

        return true
    }
}
