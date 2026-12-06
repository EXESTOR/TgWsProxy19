package com.tgwsproxy19

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Проверка обновлений через GitHub Releases + скачивание APK. */
object Updater {

    private const val API = "https://api.github.com/repos/EXESTOR/TgWsProxy19/releases/latest"
    private const val ASSET_NAME = "TgWsProxy19"

    @Volatile var state: String = "idle"     // idle | downloading | ready | error
    @Volatile var progress: Int = 0
    @Volatile var error: String = ""
    @Volatile var apkPath: String = ""

    fun currentVersion(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"
    } catch (t: Throwable) {
        "0"
    }

    /** Возвращает JSON: current, latest, hasUpdate, page, apk, error */
    fun check(context: Context): String {
        val result = JSONObject()
        result.put("current", currentVersion(context))
        result.put("hasUpdate", false)
        result.put("error", "")
        try {
            val conn = (URL(API).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "TgWsProxy19")
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "").trim()
            val latest = tag.removePrefix("v")
            result.put("latest", latest)
            result.put("page", json.optString("html_url", ""))
            result.put("notes", json.optString("body", ""))

            var apk: String? = null
            var apkSize = 0L
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    val name = a.optString("name", "")
                    if (name.startsWith(ASSET_NAME) && name.endsWith(".apk")) {
                        apk = a.optString("browser_download_url", null)
                        apkSize = a.optLong("size", 0)
                        result.put("apkSize", apkSize)
                        break
                    }
                }
            }
            if (apk != null) result.put("apk", apk)
            result.put("hasUpdate", latest.isNotBlank() && isNewer(latest, currentVersion(context)))
        } catch (t: Throwable) {
            result.put("error", t.message ?: "network error")
        }
        return result.toString()
    }

    private fun isNewer(latest: String, current: String): Boolean {
        fun parts(v: String) = v.split(".", "-").mapNotNull { it.toIntOrNull() }
        val a = parts(latest)
        val b = parts(current.removePrefix("v"))
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** Качает APK в кэш; прогресс в [progress]. */
    fun startDownload(context: Context, url: String) {
        if (state == "downloading") return
        state = "downloading"
        progress = 0
        error = ""
        apkPath = ""
        Thread {
            var conn: HttpURLConnection? = null
            try {
                val dir = File(context.cacheDir, "updates").apply { mkdirs() }
                val out = File(dir, "update.apk")
                if (out.exists()) out.delete()

                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 20000
                    setRequestProperty("User-Agent", "TgWsProxy19")
                }
                conn.connect()
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    out.outputStream().use { file ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            file.write(buf, 0, n)
                            done += n
                            if (total > 0) progress = ((done * 100) / total).toInt()
                        }
                    }
                }
                apkPath = out.absolutePath
                state = "ready"
                progress = 100
            } catch (t: Throwable) {
                error = t.message ?: "download failed"
                state = "error"
            } finally {
                conn?.disconnect()
            }
        }.start()
    }

    fun stateJson(): String {
        val o = JSONObject()
        o.put("state", state)
        o.put("progress", progress)
        o.put("error", error)
        o.put("path", apkPath)
        return o.toString()
    }

    /** Запускает установщик. Возвращает "" или "need_permission". */
    fun install(context: Context): String {
        if (apkPath.isBlank()) return "Файл не скачан"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            try {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Throwable) {
            }
            return "need_permission"
        }
        return try {
            val file = File(apkPath)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ""
        } catch (t: Throwable) {
            t.message ?: "install failed"
        }
    }
}
