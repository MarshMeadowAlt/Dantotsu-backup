package ani.dantotsu.others

import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Environment
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.fragment.app.FragmentActivity
import ani.dantotsu.BuildConfig
import ani.dantotsu.Mapper
import ani.dantotsu.R
import ani.dantotsu.buildMarkwon
import ani.dantotsu.client
import ani.dantotsu.connections.comments.CommentsAPI
import ani.dantotsu.currContext
import ani.dantotsu.decodeBase64ToString
import ani.dantotsu.logError
import ani.dantotsu.openLinkInBrowser
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.snackString
import ani.dantotsu.toast
import ani.dantotsu.tryWithSuspend
import ani.dantotsu.util.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement
import java.text.SimpleDateFormat
import java.util.Locale

object AppUpdater {
    private val fallbackStableUrl: String
        get() = "aHR0cHM6Ly9hcGkuZGFudG90c3UuYXBwL3VwZGF0ZXMvc3RhYmxl".decodeBase64ToString()
    private val fallbackBetaUrl: String
        get() = "aHR0cHM6Ly9hcGkuZGFudG90c3UuYXBwL3VwZGF0ZXMvYmV0YQ==".decodeBase64ToString()

    @Serializable
    data class FallbackResponse(
        val version: String,
        val changelog: String,
        val downloadUrl: String? = null
    )

    // Centralized release hub — the automatic backup channel when GitHub and
    // the upstream sources are unreachable, and a retry host for failed downloads.
    private const val HUB_PRIMARY = "https://nekoxapp.netlify.app/dl/dantotsu/latest.json"
    private const val HUB_MIRROR = "https://n3k0-dl.netlify.app/dantotsu/latest.json"
    private var hubApkUrl: String? = null
    private var hubAltUrl: String? = null
    private var hubVersion: String? = null

    @Serializable
    data class HubManifest(
        val version: String = "",
        val versionCode: Long = 0,
        val apkUrl: String? = null,
        val url: String? = null,
        val notes: String? = null,
        val sha256: String? = null,
    )

    private suspend fun fetchFromHub(url: String): Pair<String, String>? {
        return try {
            val res = client.get(url)
            if (res.code != 200) return null
            val m = Mapper.json.decodeFromString<HubManifest>(res.text)
            val v = m.version.ifEmpty { return null }
            val newer = if (m.versionCode > 0) m.versionCode > BuildConfig.VERSION_CODE
            else isOutdated(v, BuildConfig.VERSION_NAME)
            if (!newer) return null
            hubApkUrl = (m.apkUrl ?: m.url)?.takeIf { it.startsWith("https://") }
            hubAltUrl = hubApkUrl?.replace("https://nekoxapp.netlify.app/dl/", "https://n3k0-dl.netlify.app/")
            hubVersion = v
            (m.notes ?: "") to v
        } catch (e: Exception) {
            Logger.log("Hub fetch failed: ${e.message}")
            null
        }
    }

    private suspend fun fetchFromGithub(repo: String, isDebug: Boolean): Pair<String, String> {
        return if (isDebug) {
            val res = client.get("https://api.github.com/repos/$repo/releases")
                .parsed<JsonArray>().map {
                    Mapper.json.decodeFromJsonElement<GithubResponse>(it)
                }
            val r = res.filter { it.prerelease }.filter { !it.tagName.contains("fdroid") }
                .maxByOrNull {
                    it.timeStamp()
                } ?: throw Exception("No Pre Release Found")
            val v = r.tagName.substringAfter("v", "")
            (r.body ?: "") to v.ifEmpty { throw Exception("Weird Version : ${r.tagName}") }
        } else {
            val res = client.get("https://raw.githubusercontent.com/$repo/main/stable.md").text
            res to res.substringAfter("# ").substringBefore("\n")
        }
    }

    private suspend fun fetchFromFallback(isDebug: Boolean): Pair<String, String> {
        val url = if (isDebug) fallbackBetaUrl else fallbackStableUrl
        val response = CommentsAPI.requestBuilder().get(url).parsed<FallbackResponse>()
        return response.changelog to response.version
    }

    private suspend fun fetchApkUrlFromGithub(repo: String, version: String): String? {
        val apks = client.get("https://api.github.com/repos/$repo/releases/tags/v$version")
            .parsed<GithubResponse>().assets?.filter {
                it.browserDownloadURL.endsWith(".apk")
            }
        return apks?.firstOrNull()?.browserDownloadURL
    }

    private suspend fun fetchApkUrlFromFallback(version: String, isDebug: Boolean): String? {
        val url = if (isDebug) fallbackBetaUrl else fallbackStableUrl
        return CommentsAPI.requestBuilder().get("$url/$version").parsed<FallbackResponse>().downloadUrl
    }

    // Custom updater repo support for itsmechinmoy/dantotsu-updater with multi-ABI APK selection
    private const val UPDATER_REPO = "itsmechinmoy/dantotsu-updater"

    private suspend fun fetchFromCustomUpdater(repo: String = UPDATER_REPO): Pair<String, String>? {
        return try {
            val res = client.get("https://api.github.com/repos/$repo/releases/latest")
            if (res.code == 200) {
                val release = Mapper.json.decodeFromString<GithubResponse>(res.text)
                val v = release.tagName.removePrefix("v").trim()
                (release.body ?: "") to v.ifEmpty { release.tagName }
            } else null
        } catch (e: Exception) {
            Logger.log("Custom updater check failed: ${e.message}")
            null
        }
    }

    private suspend fun fetchApkUrlFromCustomUpdater(repo: String = UPDATER_REPO, version: String): String? {
        val tagParam = if (version.startsWith("v")) version else "v$version"
        val assets = try {
            client.get("https://api.github.com/repos/$repo/releases/tags/$tagParam")
                .parsed<GithubResponse>().assets?.filter {
                    it.browserDownloadURL.endsWith(".apk")
                }
        } catch (e: Exception) {
            try {
                client.get("https://api.github.com/repos/$repo/releases/tags/$version")
                    .parsed<GithubResponse>().assets?.filter {
                        it.browserDownloadURL.endsWith(".apk")
                    }
            } catch (e2: Exception) {
                null
            }
        } ?: return null

        val supportedAbis = android.os.Build.SUPPORTED_ABIS ?: emptyArray()
        for (abi in supportedAbis) {
            val normalizedAbi = abi.lowercase()
            val match = assets.firstOrNull { asset ->
                val name = asset.browserDownloadURL.lowercase()
                name.contains("-$normalizedAbi-") || name.contains("-$normalizedAbi.") || name.contains("_$normalizedAbi")
            }
            if (match != null) {
                Logger.log("Selected APK matching ABI $normalizedAbi: ${match.browserDownloadURL}")
                return match.browserDownloadURL
            }
        }

        val universal = assets.firstOrNull { it.browserDownloadURL.contains("universal", ignoreCase = true) }
        if (universal != null) {
            Logger.log("Selected Universal APK: ${universal.browserDownloadURL}")
            return universal.browserDownloadURL
        }

        return assets.firstOrNull()?.browserDownloadURL
    }

    suspend fun check(activity: FragmentActivity, post: Boolean = false) {
        if (post) snackString(currContext()?.getString(R.string.checking_for_update))
        val repo = activity.getString(R.string.repo)
        tryWithSuspend {
            val (md, version, isCustom) = fetchUpdateInfo(repo) ?: return@tryWithSuspend
            Logger.log("Git Version : $version")
            val dontShow = PrefManager.getCustomVal("dont_ask_for_update_$version", false)
            val shouldUpdate = if (isCustom) {
                isOutdated(version, BuildConfig.VERSION_NAME)
            } else {
                version > BuildConfig.VERSION_NAME
            }

            if (shouldUpdate && !dontShow && !activity.isDestroyed) {
                showUpdateDialog(activity, version, md, isCustom, repo)
            } else {
                if (post) snackString(currContext()?.getString(R.string.no_update_found))
            }
        }
    }

    private fun isOutdated(latestTag: String, currentVersion: String): Boolean =
        ani.dantotsu.util.VersionUtil.isOutdated(latestTag, currentVersion)


    //Blatantly kanged from https://github.com/LagradOst/CloudStream-3/blob/master/app/src/main/java/com/lagradost/cloudstream3/utils/InAppUpdater.kt
    private fun Activity.downloadUpdate(version: String, url: String, fallbacks: List<String> = emptyList()) {
        toast(getString(R.string.downloading_update, version))

        val downloadManager = this.getSystemService<DownloadManager>()!!

        val request = DownloadManager.Request(Uri.parse(url))
            .setMimeType("application/vnd.android.package-archive")
            .setTitle("Downloading Dantotsu $version")
            .setDestinationInExternalPublicDir(
                Environment.DIRECTORY_DOWNLOADS,
                "Dantotsu $version.apk"
            )
            .setAllowedNetworkTypes(DownloadManager.Request.NETWORK_WIFI or DownloadManager.Request.NETWORK_MOBILE)
            .setAllowedOverRoaming(true)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)

        val id = try {
            downloadManager.enqueue(request)
        } catch (e: Exception) {
            logError(e)
            -1
        }
        if (id == -1L) return
        ContextCompat.registerReceiver(
            this,
            object : BroadcastReceiver() {
                @SuppressLint("Range")
                override fun onReceive(context: Context?, intent: Intent?) {
                    try {
                        val downloadId = intent?.getLongExtra(
                            DownloadManager.EXTRA_DOWNLOAD_ID, id
                        ) ?: id

                        downloadManager.getUriForDownloadedFile(downloadId)?.let {
                            openApk(this@downloadUpdate, it)
                        } ?: run {
                            // Download failed — retry through the backup host.
                            val next = fallbacks.firstOrNull()
                            if (next != null) {
                                toast(getString(R.string.downloading_update, version))
                                this@downloadUpdate.downloadUpdate(version, next, fallbacks.drop(1))
                            }
                        }
                    } catch (e: Exception) {
                        logError(e)
                    }
                }
            }, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            ContextCompat.RECEIVER_EXPORTED
        )
    }

    private fun openApk(context: Context, uri: Uri) {
        try {
            uri.path?.let {
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                    data = uri
                }
                context.startActivity(installIntent)
            }
        } catch (e: Exception) {
            logError(e)
        }
    }

    val dateFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)

    @Serializable
    data class GithubResponse(
        @SerialName("html_url")
        val htmlUrl: String,
        @SerialName("tag_name")
        val tagName: String,
        val prerelease: Boolean,
        @SerialName("created_at")
        val createdAt: String,
        val body: String? = null,
        val assets: List<Asset>? = null
    ) {
        @Serializable
        data class Asset(
            @SerialName("browser_download_url")
            val browserDownloadURL: String
        )

        fun timeStamp(): Long {
            return dateFormat.parse(createdAt)!!.time
        }
    }
    private suspend fun fetchUpdateInfo(repo: String): Triple<String, String, Boolean>? {
        hubApkUrl = null; hubAltUrl = null; hubVersion = null
        // Fetch the hub manifest either way — when GitHub serves the offer, the
        // hub copy of the same release is the retry URL if its download fails.
        val hub = fetchFromHub(HUB_PRIMARY) ?: fetchFromHub(HUB_MIRROR)
        // GitHub releases are the primary channel: the custom updater repo
        // first, then the app's own repo. The hub answers when both fail, and
        // the upstream API stays the last resort.
        val customUpdate = fetchFromCustomUpdater()
        if (customUpdate != null && isOutdated(customUpdate.second, BuildConfig.VERSION_NAME)) {
            return Triple(customUpdate.first, customUpdate.second, true)
        }
        val originalUpdate = try {
            fetchFromGithub(repo, BuildConfig.DEBUG)
        } catch (e: Exception) {
            Logger.log("Github fetch failed, trying fallback: ${e.message}")
            null
        }
        if (originalUpdate != null) return Triple(originalUpdate.first, originalUpdate.second, false)
        hub?.let { return Triple(it.first, it.second, true) }
        return try {
            val fb = fetchFromFallback(BuildConfig.DEBUG)
            Triple(fb.first, fb.second, false)
        } catch (e: Exception) {
            Logger.log("Fallback fetch failed: ${e.message}")
            null
        }
    }

    private fun showUpdateDialog(
        activity: FragmentActivity,
        version: String,
        md: String,
        isCustom: Boolean,
        repo: String
    ) {
        activity.runOnUiThread {
            CustomBottomDialog.newInstance().apply {
                setTitleText(
                    "${if (BuildConfig.DEBUG) "Beta " else ""}Update " + currContext()!!.getString(
                        R.string.available
                    )
                )
                addView(
                    TextView(activity).apply {
                        val markWon = try {
                            buildMarkwon(activity, false)
                        } catch (e: IllegalArgumentException) {
                            return@runOnUiThread
                        }
                        markWon.setMarkdown(this, md)
                    }
                )

                setCheck(
                    currContext()!!.getString(R.string.dont_show_again, version),
                    false
                ) { isChecked ->
                    if (isChecked) {
                        PrefManager.setCustomVal("dont_ask_for_update_$version", true)
                    }
                }
                setPositiveButton(currContext()!!.getString(R.string.lets_go)) {
                    MainScope().launch(Dispatchers.IO) {
                        try {
                            val apkUrl = resolveApkUrl(isCustom, repo, version)
                            if (apkUrl != null) {
                                val hubFallback = hubAltUrl?.takeIf { hubVersion == version }
                                activity.downloadUpdate(version, apkUrl, listOfNotNull(hubFallback).filter { it != apkUrl })
                            } else {
                                val targetRepo = if (isCustom) UPDATER_REPO else repo
                                openLinkInBrowser("https://github.com/$targetRepo/releases/tag/v$version")
                            }
                        } catch (e: Exception) {
                            logError(e)
                        }
                    }
                    dismiss()
                }
                setNegativeButton(currContext()!!.getString(R.string.cope)) {
                    dismiss()
                }
                show(activity.supportFragmentManager, "dialog")
            }
        }
    }

    private suspend fun resolveApkUrl(isCustom: Boolean, repo: String, version: String): String? {
        // The hub copy only substitutes when it hosts the same release.
        val hubMatch = hubApkUrl?.takeIf { hubVersion == version }
        return if (isCustom) {
            hubMatch ?: fetchApkUrlFromCustomUpdater(UPDATER_REPO, version)
                ?: try {
                    fetchApkUrlFromGithub(repo, version)
                } catch (e: Exception) {
                    fetchApkUrlFromFallback(version, BuildConfig.DEBUG)
                }
        } else {
            try {
                fetchApkUrlFromGithub(repo, version)
            } catch (e: Exception) {
                Logger.log("Github APK fetch failed, trying fallback: ${e.message}")
                null
            } ?: hubMatch ?: try {
                fetchApkUrlFromFallback(version, BuildConfig.DEBUG)
            } catch (e: Exception) {
                Logger.log("Fallback APK fetch failed: ${e.message}")
                null
            }
        }
    }

}
