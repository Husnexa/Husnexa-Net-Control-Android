package com.husnexa.netcontrol.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.husnexa.netcontrol.BuildConfig
import com.husnexa.netcontrol.net.Http
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * In-app update from this project's public GitHub Releases. One anonymous request, nothing about the user is sent.
 * The APK is verified (host, size, SHA-256) before Android is asked to install it.
 */
object Updater {
    const val REPO = "Husnexa/Husnexa-Net-Control-Android"
    const val ASSET = "HusnexaNetControl.apk"

    /** Always the newest release's apk: a phone that scans the QR code of this link starts the download. */
    const val DOWNLOAD_URL = "https://github.com/$REPO/releases/latest/download/$ASSET"
    val API_URL: String get() = BuildConfig.UPDATE_API_URL
    private val HOSTS: Set<String> get() = BuildConfig.UPDATE_HOSTS.split(",").toSet()

    data class Info(val version: String, val notes: String, val url: String, val size: Long, val sha256: String)

    fun parseVersion(text: String): List<Int> =
        Regex("\\d+").findAll(text.substringBefore('-')).map { it.value.toInt() }.toList().ifEmpty { listOf(0) }

    fun isNewer(latest: String, current: String): Boolean {
        val a = parseVersion(latest)
        val b = parseVersion(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** Blocking. Returns the newer release, or null when this version is the latest. Throws when offline. */
    fun check(current: String, apiUrl: String = API_URL, hosts: Set<String> = HOSTS): Info? {
        require(URL(apiUrl).host in hosts) { "Untrusted update address" }
        val r = Http.request(apiUrl, headers = mapOf("User-Agent" to "HusnexaNetControl-updater", "Accept" to "application/vnd.github+json"), timeoutMs = 8000)
        if (r.code != 200) throw IOException("GitHub answered ${r.code}")
        val o = JSONObject(r.body)
        val tag = o.optString("tag_name")
        if (tag.isEmpty() || !isNewer(tag, current)) return null
        val assets = o.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name") == ASSET) {
                val digest = a.optString("digest")
                return Info(
                    version = tag.trimStart('v', 'V'),
                    notes = o.optString("body").trim(),
                    url = a.optString("browser_download_url"),
                    size = a.optLong("size"),
                    sha256 = if (digest.startsWith("sha256:", true)) digest.substringAfter(':').lowercase() else "",
                )
            }
        }
        return null // a newer tag without our APK attached: nothing to install yet
    }

    private fun checkAddress(url: URL, hosts: Set<String>) =
        require(url.host in hosts && (url.protocol == "https" || BuildConfig.UPDATE_ALLOW_HTTP)) { "Untrusted download address (${url.host})" }

    /** Follows redirects one by one, so every address is checked before anything is asked from it. */
    internal fun open(start: String, hosts: Set<String>, allowed: (URL) -> Unit = { checkAddress(it, hosts) }): HttpURLConnection {
        var url = URL(start)
        repeat(6) {
            allowed(url)
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.instanceFollowRedirects = false
            val code = conn.responseCode
            if (code !in setOf(301, 302, 303, 307, 308)) return conn
            val next = conn.getHeaderField("Location")
            conn.disconnect()
            url = URL(url, next ?: throw IOException("Download failed (redirect without an address)"))
        }
        throw IOException("Download failed (too many redirects)")
    }

    private fun sha256(file: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; sha.update(buf, 0, n) }
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }

    /** Blocking. Downloads and verifies; the file is deleted if anything does not match. A file that was already verified is reused. */
    fun download(context: Context, info: Info, hosts: Set<String> = HOSTS, onProgress: (Int) -> Unit): File {
        checkAddress(URL(info.url), hosts)
        if (info.sha256.isEmpty()) throw IOException("This release has no checksum, so it cannot be verified")
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val verified = File(dir, ASSET)
        if (verified.exists() && sha256(verified) == info.sha256) return verified
        verified.delete()
        val dest = File(dir, "$ASSET.part")
        val conn = open(info.url, hosts)
        try {
            if (conn.responseCode != 200) throw IOException("Download failed (${conn.responseCode})")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: info.size
            val sha = MessageDigest.getInstance("SHA-256")
            var done = 0L
            var lastPct = -1
            conn.inputStream.use { input ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        sha.update(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                        }
                    }
                }
            }
            if (info.size > 0 && done != info.size) throw IOException("Download is incomplete ($done of ${info.size} bytes).")
            val hex = sha.digest().joinToString("") { "%02x".format(it) }
            if (hex != info.sha256) throw IOException("Download is corrupt: its checksum does not match the release.")
            if (!dest.renameTo(verified)) throw IOException("The downloaded file could not be saved.")
            return verified
        } catch (e: Exception) {
            dest.delete()
            throw e
        } finally {
            conn.disconnect()
        }
    }

    /** Throws unless the file is this very app, signed with the same key, and not older. */
    @Suppress("DEPRECATION")
    fun verifyIsThisApp(context: Context, apk: File) {
        val pm = context.packageManager
        val new = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNATURES) ?: throw IOException("The downloaded file is not an Android app.")
        val mine = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        val a = new.signatures?.map { it.toCharsString() }?.toSet().orEmpty()
        val b = mine.signatures?.map { it.toCharsString() }?.toSet().orEmpty()
        val problem = when {
            new.packageName != context.packageName -> "The downloaded file is a different app."
            a.isEmpty() || a != b -> "The downloaded file is not signed by the maker of this app."
            new.versionCode < mine.versionCode -> "The downloaded file is an older version."
            else -> return
        }
        apk.delete()
        throw IOException(problem)
    }

    /** False when the user still has to allow "install unknown apps" for this app; the settings screen is opened. */
    fun ensureInstallAllowed(context: Context): Boolean {
        if (context.packageManager.canRequestPackageInstalls()) return true
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        return false
    }

    fun install(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
