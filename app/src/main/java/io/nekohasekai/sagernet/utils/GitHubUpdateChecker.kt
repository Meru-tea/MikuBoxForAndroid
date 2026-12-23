package io.nekohasekai.sagernet.utils

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

object GitHubUpdateChecker {

    const val REPO_OWNER = "Meru-tea"
    const val REPO_NAME = "MikuBoxForAndroid"
    const val REPO_URL = "https://github.com/$REPO_OWNER/$REPO_NAME"
    const val RELEASES_URL = "$REPO_URL/releases"
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
    private const val FALLBACK_UPDATE_JSON = "https://raw.githubusercontent.com/$REPO_OWNER/$REPO_NAME/main/update/update.json"

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    data class ReleaseInfo(
        val tagName: String,
        val releaseName: String,
        val notes: String,
        val htmlUrl: String,
        val apkDownloadUrl: String?,
        val apkName: String?,
    )

    fun checkAndPrompt(activity: Activity) {
        Toast.makeText(activity, R.string.check_update_checking, Toast.LENGTH_SHORT).show()
        thread {
            try {
                val info = fetchLatestRelease()
                val localVersion = BuildConfig.VERSION_NAME
                val hasUpdate = info != null && isNewerVersion(info.tagName, localVersion)

                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    if (hasUpdate && info != null) {
                        val notesPreview = info.notes.trim().take(420).let {
                            if (info.notes.length > 420) "$it…" else it
                        }
                        val msg = buildString {
                            append(activity.getString(R.string.update_available_message, info.tagName, localVersion))
                            if (notesPreview.isNotBlank()) {
                                append("\n\n")
                                append(notesPreview)
                            }
                        }
                        val builder = MaterialAlertDialogBuilder(activity)
                            .setTitle(R.string.update_available_title)
                            .setMessage(msg)
                            .setNegativeButton(R.string.action_later, null)

                        if (!info.apkDownloadUrl.isNullOrBlank()) {
                            builder.setPositiveButton(R.string.update_download_apk) { _, _ ->
                                openUrl(activity, info.apkDownloadUrl)
                            }
                            builder.setNeutralButton(R.string.update_view_release) { _, _ ->
                                openUrl(activity, info.htmlUrl)
                            }
                        } else {
                            builder.setPositiveButton(R.string.action_update_now) { _, _ ->
                                openUrl(activity, info.htmlUrl)
                            }
                        }
                        builder.showBlur()
                    } else {
                        Toast.makeText(
                            activity,
                            activity.getString(R.string.update_not_available_message, localVersion),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    Toast.makeText(
                        activity,
                        activity.getString(R.string.check_update_failed, e.message ?: "unknown"),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun openUrl(activity: Activity, url: String) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(activity, R.string.error_open_link, Toast.LENGTH_SHORT).show()
        }
    }

    fun fetchLatestRelease(): ReleaseInfo? {
        // 1. Primary: GitHub Releases API
        try {
            val req = Request.Builder()
                .url(LATEST_RELEASE_API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "MikuBoxForAndroid/${BuildConfig.VERSION_NAME}")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string()
                    if (!body.isNullOrBlank()) {
                        val obj = JSONObject(body)
                        val tag = obj.optString("tag_name", "").trim()
                        val name = obj.optString("name", tag).trim()
                        val notes = obj.optString("body", "").trim()
                        val htmlUrl = obj.optString("html_url", RELEASES_URL).trim()

                        val assets = obj.optJSONArray("assets")
                        val apks = mutableListOf<Pair<String, String>>()
                        if (assets != null) {
                            for (i in 0 until assets.length()) {
                                val a = assets.optJSONObject(i) ?: continue
                                val aName = a.optString("name", "")
                                val aUrl = a.optString("browser_download_url", "")
                                if (aName.endsWith(".apk", ignoreCase = true) && aUrl.isNotBlank()) {
                                    apks.add(aName to aUrl)
                                }
                            }
                        }
                        val bestApk = pickBestApkForDevice(apks)
                        if (tag.isNotEmpty()) {
                            return ReleaseInfo(
                                tagName = tag,
                                releaseName = name,
                                notes = notes,
                                htmlUrl = htmlUrl,
                                apkDownloadUrl = bestApk?.second,
                                apkName = bestApk?.first,
                            )
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        // 2. Fallback: raw update/update.json
        val req = Request.Builder()
            .url(FALLBACK_UPDATE_JSON)
            .header("User-Agent", "MikuBoxForAndroid/${BuildConfig.VERSION_NAME}")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string() ?: return null
            val obj = JSONObject(body)
            val version = obj.optString("latestVersion", "").trim()
            val url = obj.optString("url", RELEASES_URL).trim().ifBlank { RELEASES_URL }
            if (version.isEmpty()) return null
            return ReleaseInfo(
                tagName = version,
                releaseName = "MikuBox $version",
                notes = "",
                htmlUrl = url,
                apkDownloadUrl = null,
                apkName = null,
            )
        }
    }

    private fun pickBestApkForDevice(apks: List<Pair<String, String>>): Pair<String, String>? {
        if (apks.isEmpty()) return null
        val abis = Build.SUPPORTED_ABIS ?: emptyArray()
        for (abi in abis) {
            apks.firstOrNull { it.first.contains(abi, ignoreCase = true) }?.let { return it }
        }
        apks.firstOrNull { it.first.contains("universal", ignoreCase = true) }?.let { return it }
        return apks.first()
    }

    fun isNewerVersion(remote: String, local: String): Boolean {
        val cleanRemote = remote.trim().removePrefix("v").removePrefix("V")
        val cleanLocal = local.trim().removePrefix("v").removePrefix("V")
        if (cleanRemote.isEmpty() || cleanRemote == cleanLocal) return false

        val rNums = Regex("\\d+").findAll(cleanRemote).map { it.value.toIntOrNull() ?: 0 }.toList()
        val lNums = Regex("\\d+").findAll(cleanLocal).map { it.value.toIntOrNull() ?: 0 }.toList()
        val maxLen = maxOf(rNums.size, lNums.size)
        for (i in 0 until maxLen) {
            val rv = rNums.getOrElse(i) { 0 }
            val lv = lNums.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return cleanRemote != cleanLocal
    }

    suspend fun fetchLatestReleaseSuspend(): ReleaseInfo? = withContext(Dispatchers.IO) {
        runCatching { fetchLatestRelease() }.getOrNull()
    }
}
