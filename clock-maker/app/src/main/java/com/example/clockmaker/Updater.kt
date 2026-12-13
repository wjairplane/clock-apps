package com.example.clockmaker

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Checks the GitHub releases of this project for a newer Clock Maker and downloads it. */
object Updater {
    private const val LATEST = "https://api.github.com/repos/wjairplane/clock-apps/releases/latest"

    class Release(val version: String, val notes: String, val url: String, val sha256: String?, val size: Long)

    /** Parses GitHub's "latest release" JSON. Returns null if the release has no APK attached. */
    fun parse(json: String): Release? {
        val o = JSONObject(json)
        val version = o.getString("tag_name").trim().trimStart('v', 'V')
        val assets = o.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (!a.getString("name").endsWith(".apk", ignoreCase = true)) continue
            val digest = a.optString("digest", "")
            val sha = digest.removePrefix("sha256:").takeIf { digest.startsWith("sha256:") && it.length == 64 }
            return Release(version, o.optString("body", ""), a.getString("browser_download_url"), sha, a.optLong("size", 0))
        }
        return null
    }

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000; readTimeout = 30_000; instanceFollowRedirects = true
        setRequestProperty("User-Agent", "ClockMaker")
        setRequestProperty("Accept", "application/vnd.github+json")
    }

    /** The newest release, or null if none has been published (or it has no APK). */
    fun fetchLatest(): Release? {
        val c = open(LATEST)
        try {
            if (c.responseCode == 404) return null
            if (c.responseCode != 200) throw IOException("GitHub answered HTTP ${c.responseCode}")
            return parse(c.inputStream.bufferedReader().readText())
        } finally {
            c.disconnect()
        }
    }

    fun download(r: Release, dest: File, onProgress: (done: Long, total: Long) -> Unit) {
        dest.parentFile?.mkdirs()
        val c = open(r.url)
        try {
            if (c.responseCode != 200) throw IOException("Download failed: HTTP ${c.responseCode}")
            val total = if (c.contentLengthLong > 0) c.contentLengthLong else r.size
            val md = MessageDigest.getInstance("SHA-256")
            c.inputStream.use { input ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n); md.update(buf, 0, n); done += n
                        onProgress(done, total)
                    }
                }
            }
            if (r.sha256 != null && !hex(md.digest()).equals(r.sha256, ignoreCase = true)) {
                dest.delete()
                throw IOException("The download is corrupt (checksum mismatch)")
            }
        } finally {
            c.disconnect()
        }
    }

    /** Checks that [apk] is this app, signed with the same key and newer; Android would refuse it otherwise. */
    fun verify(context: Context, apk: File) {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        val archive = pm.getPackageArchiveInfo(apk.path, flags) ?: throw IOException("The download is not a valid APK")
        if (archive.packageName != context.packageName) throw IOException("The download is for ${archive.packageName}, not this app")
        val mine = pm.getPackageInfo(context.packageName, flags)
        if (signers(archive) != signers(mine)) throw IOException("The update is signed with a different key than this app, so Android would refuse it")
        if (code(archive) <= code(mine)) throw IOException("The download is not newer than the installed version")
    }

    private fun code(p: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong()

    private fun signers(p: PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners else @Suppress("DEPRECATION") p.signatures
        return sigs.orEmpty().map { hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }.toSet()
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
}
