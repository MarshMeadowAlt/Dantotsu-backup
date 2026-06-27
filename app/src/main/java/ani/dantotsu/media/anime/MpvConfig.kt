package ani.dantotsu.media.anime

import android.content.Context
import android.content.res.AssetManager
import com.hippo.unifile.UniFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class MpvConfig(private val context: Context) {
    private val scope = CoroutineScope(Dispatchers.IO)
    private var copyJob: Job? = null

    fun copyFiles() {
        if (copyJob?.isActive == true) return

        copyJob = scope.launch {
            val mpvDir = getMpvDir()
            copyUserFiles(mpvDir)
            copyAssets(mpvDir)
            writeFontsConf(context, mpvDir)
        }
    }

    private fun getMpvDir(): UniFile {
        val dir = UniFile.fromFile(context.filesDir)!!
        return dir.createDirectory(MPV_DIR) ?: dir.findFile(MPV_DIR)!!
    }

    private suspend fun copyUserFiles(mpvDir: UniFile) {
        val scriptsDir = deleteAndGet(mpvDir, MPV_SCRIPTS_DIR)
        val scriptOptsDir = deleteAndGet(mpvDir, MPV_SCRIPTS_OPTS_DIR)
        val shadersDir = deleteAndGet(mpvDir, MPV_SHADERS_DIR)
        val fontsDirectory = deleteAndGet(mpvDir, MPV_FONTS_DIR)

        // Copy over the bridge file
        val luaFile = scriptsDir.createFile("aniyomi.lua") ?: return
        try {
            context.assets.open("aniyomi.lua").use { inputStream ->
                luaFile.openOutputStream().use { outputStream ->
                    inputStream.copyTo(outputStream)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun copyAssets(mpvDir: UniFile) {
        val assetManager = context.assets
        val files = arrayOf("cacert.pem")
        for (filename in files) {
            var ins: InputStream? = null
            var out: OutputStream? = null
            try {
                ins = assetManager.open(filename, AssetManager.ACCESS_STREAMING)
                val outFile = mpvDir.createFile(filename)!!
                if (outFile.length() == ins.available().toLong()) {
                    continue
                }
                out = outFile.openOutputStream()
                ins.copyTo(out)
            } catch (e: IOException) {
                // Ignore if not present in assets
            } finally {
                ins?.close()
                out?.close()
            }
        }
    }

    private fun writeFontsConf(context: Context, mpvDir: UniFile) {
        val fontsDir = mpvDir.createDirectory(MPV_FONTS_DIR) ?: mpvDir.findFile(MPV_FONTS_DIR)!!
        val parts = mutableListOf(
            "<fontconfig>",
            "<dir>/system/fonts/</dir>",
            "<dir>/product/fonts/</dir>",
            "<dir>${fontsDir.filePath ?: ""}</dir>",
            "<cachedir>${context.cacheDir.path}</cachedir>",
            "<alias><family>serif</family>",
            "<prefer><family>Noto Serif</family></prefer>",
            "</alias>",
            "<alias><family>Sans Serif</family>",
            "<prefer>",
            "<family>Roboto</family>",
            "<family>Noto Sans</family>",
            "</prefer>",
            "</alias>",
            "<alias><family>monospace</family>",
            "<prefer><family>Droid Sans Mono</family></prefer>",
            "</alias>",
            "</fontconfig>",
        )
        try {
            val file = mpvDir.createFile("fonts.conf")
            file?.openOutputStream()?.bufferedWriter()?.use {
                it.write(parts.joinToString("\n"))
            }
        } catch (e: IOException) {
            e.printStackTrace()
        }
    }

    private fun deleteAndGet(parent: UniFile, name: String): UniFile {
        parent.findFile(name)?.delete()
        return parent.createDirectory(name)!!
    }

    companion object {
        const val MPV_DIR = "mpv"
        const val MPV_FONTS_DIR = "fonts"
        const val MPV_SCRIPTS_DIR = "scripts"
        const val MPV_SCRIPTS_OPTS_DIR = "script-opts"
        const val MPV_SHADERS_DIR = "shaders"
    }
}
