package com.example.clockmaker

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.PackageInstaller
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import clockmaker.ApkCloner
import clockmaker.CloneException
import clockmaker.CloneOptions
import clockmaker.Versions
import io.github.muntashirakon.adb.AdbPairingRequiredException
import java.io.File
import java.io.IOException

class MainActivity : Activity() {
    private class Entry(val pkg: String, val label: String, val icon: Drawable, val info: ApplicationInfo)

    private var all: List<Entry> = emptyList()
    private var shown: List<Entry> = emptyList()
    private lateinit var status: TextView
    private lateinit var list: ListView
    private lateinit var updateRow: TextView
    private var pendingUpdate: Updater.Release? = null
    private val installPrefs by lazy { getSharedPreferences(InstallReceiver.PREFS, MODE_PRIVATE) }
    private val installErrorListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == InstallReceiver.KEY_ERROR) runOnUiThread { showInstallError() }
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(p: Int) = shown[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, v: View?, parent: ViewGroup): View {
            val dp = resources.displayMetrics.density
            val row = (v as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
                addView(ImageView(context).apply { id = 1 }, LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt()))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL; setPadding((12 * dp).toInt(), 0, 0, 0)
                    addView(TextView(context).apply { id = 2; textSize = 16f; setTextColor(Color.WHITE) })
                    addView(TextView(context).apply { id = 3; textSize = 12f; setTextColor(0xFF8B93A1.toInt()) })
                })
            }
            val e = shown[p]
            row.findViewById<ImageView>(1).setImageDrawable(e.icon)
            row.findViewById<TextView>(2).text = e.label
            row.findViewById<TextView>(3).text = e.pkg
            return row
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val search = EditText(this).apply {
            hint = "Search installed apps"; setHintTextColor(0xFF8B93A1.toInt()); setTextColor(Color.WHITE); isSingleLine = true
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable) = filter(s.toString())
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        status = TextView(this).apply {
            text = "Loading apps…"; textSize = 13f; setTextColor(0xFF8B93A1.toInt()); setPadding(0, 0, 0, (8 * dp).toInt())
        }
        updateRow = TextView(this).apply {
            text = "Version ${currentVersion()} · tap to check for updates"; textSize = 12f; setTextColor(0xFF6FB1FF.toInt())
            setPadding(0, (4 * dp).toInt(), 0, (8 * dp).toInt())
            setOnClickListener { pendingUpdate?.let { showUpdateDialog(it) } ?: checkForUpdates(manual = true) }
        }
        list = ListView(this).apply {
            adapter = this@MainActivity.adapter
            setOnItemClickListener { _, _, p, _ -> showCloneDialog(shown[p]) }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad)
            addView(TextView(context).apply { text = "Clock Maker"; textSize = 22f; setTextColor(Color.WHITE) })
            addView(TextView(context).apply {
                text = "Pick an app. It is copied under a new package name, declared as a clock/alarm handler, signed and offered for install next to the original."
                textSize = 12f; setTextColor(0xFF8B93A1.toInt()); setPadding(0, 0, 0, (8 * dp).toInt())
            })
            addView(updateRow); addView(search); addView(status)
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        })
        checkForUpdates(manual = false)
        Thread {
            val pm = packageManager
            val apps = pm.getInstalledApplications(0)
                .filter { it.packageName != packageName && pm.getLaunchIntentForPackage(it.packageName) != null }
                .map { Entry(it.packageName, it.loadLabel(pm).toString(), it.loadIcon(pm), it) }
                .sortedBy { it.label.lowercase() }
            runOnUiThread { all = apps; filter(""); status.text = "${apps.size} apps" }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        installPrefs.registerOnSharedPreferenceChangeListener(installErrorListener)
        showInstallError()
    }

    override fun onPause() {
        installPrefs.unregisterOnSharedPreferenceChangeListener(installErrorListener)
        super.onPause()
    }

    private fun showInstallError() {
        val why = installPrefs.getString(InstallReceiver.KEY_ERROR, null) ?: return
        installPrefs.edit().remove(InstallReceiver.KEY_ERROR).apply()
        error("Android's installer said:\n\n$why", "Install failed")
    }

    private fun currentVersion(): String = packageManager.getPackageInfo(packageName, 0).versionName ?: "?"

    private fun checkForUpdates(manual: Boolean) {
        if (manual) updateRow.text = "Checking for updates…"
        Thread {
            try {
                val r = Updater.fetchLatest()
                runOnUiThread {
                    when {
                        r != null && Versions.isNewer(r.version, currentVersion()) -> {
                            pendingUpdate = r
                            updateRow.text = "Update ${r.version} available · tap to install"
                            if (manual) showUpdateDialog(r)
                        }
                        else -> {
                            pendingUpdate = null
                            updateRow.text = "Version ${currentVersion()} · " + (if (r == null) "no release found" else "up to date") + " · tap to check again"
                        }
                    }
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    updateRow.text = "Version ${currentVersion()} · couldn't check for updates · tap to retry"
                    if (manual) error(e.javaClass.simpleName + ": " + e.message, "Couldn't check for updates")
                }
            }
        }.start()
    }

    private fun showUpdateDialog(r: Updater.Release) {
        val mb = if (r.size > 0) " (%.1f MB)".format(r.size / 1_000_000.0) else ""
        val notes = r.notes.trim().take(1500).ifEmpty { "No release notes." }
        AlertDialog.Builder(this).setTitle("Update to ${r.version}")
            .setMessage(notes + "\n\nDownload$mb and install?")
            .setPositiveButton("Download and install") { _, _ -> downloadUpdate(r) }
            .setNegativeButton("Later", null).show()
    }

    private fun downloadUpdate(r: Updater.Release) {
        val dp = resources.displayMetrics.density
        val msg = TextView(this).apply { text = "Starting…"; setPadding((20 * dp).toInt(), (8 * dp).toInt(), (20 * dp).toInt(), 0) }
        val dlg = AlertDialog.Builder(this).setTitle("Downloading ${r.version}")
            .setView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(ProgressBar(context)); addView(msg) })
            .setCancelable(false).show()
        Thread {
            try {
                val dir = File(cacheDir, "updates").apply { deleteRecursively(); mkdirs() }
                val apk = File(dir, "ClockMaker-${r.version}.apk")
                var last = 0L
                Updater.download(r, apk) { done, total ->
                    val now = System.currentTimeMillis()
                    if (now - last > 200 || done == total) {
                        last = now
                        runOnUiThread { msg.text = if (total > 0) "%d%% (%.1f of %.1f MB)".format(done * 100 / total, done / 1e6, total / 1e6) else "%.1f MB".format(done / 1e6) }
                    }
                }
                runOnUiThread { msg.text = "Checking the download…" }
                Updater.verify(this, apk)
                runOnUiThread { dlg.dismiss(); install(packageName, listOf(apk)) }
            } catch (e: Throwable) {
                runOnUiThread { dlg.dismiss(); error(e.javaClass.simpleName + ": " + e.message, "Update failed") }
            }
        }.start()
    }

    private fun filter(q: String) {
        val s = q.trim().lowercase()
        shown = if (s.isEmpty()) all else all.filter { it.label.lowercase().contains(s) || it.pkg.contains(s) }
        adapter.notifyDataSetChanged()
    }

    private fun showCloneDialog(e: Entry) {
        val dp = resources.displayMetrics.density
        val pkg = EditText(this).apply { setText(e.pkg + ".clock"); isSingleLine = true }
        val label = EditText(this).apply { setText(e.label + " Clock"); isSingleLine = true }
        val clock = CheckBox(this).apply { text = "Declare as clock/alarm app"; isChecked = true }
        val hide = CheckBox(this).apply { text = "Hide from the app drawer (still opens from clock/alarm requests and Settings > Apps)" }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding((20 * dp).toInt(), (8 * dp).toInt(), (20 * dp).toInt(), 0)
            addView(TextView(context).apply { text = "New package name" }); addView(pkg)
            addView(TextView(context).apply { text = "New app name" }); addView(label); addView(clock); addView(hide)
        }
        AlertDialog.Builder(this).setTitle("Clone " + e.label).setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Clone") { _, _ ->
                val p = pkg.text.toString().trim()
                if (!Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+").matches(p)) {
                    AlertDialog.Builder(this).setMessage("Invalid package name.").setPositiveButton("OK", null).show()
                } else runClone(e, p, label.text.toString().trim().ifEmpty { null }, clock.isChecked, hide.isChecked)
            }.show()
    }

    private fun runClone(e: Entry, newPkg: String, label: String?, clock: Boolean, hide: Boolean) {
        val dp = resources.displayMetrics.density
        val msg = TextView(this).apply { text = "Starting…"; setPadding((20 * dp).toInt(), (8 * dp).toInt(), (20 * dp).toInt(), 0) }
        val dlg = AlertDialog.Builder(this).setTitle("Cloning " + e.label)
            .setView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(ProgressBar(context)); addView(msg) })
            .setCancelable(false).show()
        Thread {
            try {
                val dir = File(cacheDir, "clones").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                val sources = listOf(e.info.sourceDir) + (e.info.splitSourceDirs?.toList() ?: emptyList())
                val (key, certs) = Signer.get()
                val r = ApkCloner.cloneAll(sources.map { File(it) }, dir, CloneOptions(newPkg, label, clock, hide), key, certs) { m ->
                    runOnUiThread { msg.text = m }
                }
                runOnUiThread { dlg.dismiss(); cloneReady(newPkg, r.outputs) }
            } catch (ex: CloneException) {
                runOnUiThread { dlg.dismiss(); error(ex.message ?: "Failed") }
            } catch (ex: Throwable) {
                runOnUiThread { dlg.dismiss(); error(ex.javaClass.simpleName + ": " + ex.message + "\n" + ex.stackTrace.take(6).joinToString("\n") { "  at $it" }) }
            }
        }.start()
    }

    private fun error(m: String, title: String = "Couldn't clone") {
        val dp = resources.displayMetrics.density
        val text = TextView(this).apply {
            this.text = m; setTextIsSelectable(true); setPadding((20 * dp).toInt(), (8 * dp).toInt(), (20 * dp).toInt(), 0)
        }
        AlertDialog.Builder(this).setTitle(title).setView(text)
            .setPositiveButton("OK", null)
            .setNeutralButton("Copy") { _, _ ->
                (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("error", m))
            }.show()
    }

    private fun cloneReady(newPkg: String, apks: List<File>) {
        val items = arrayOf("Install with adb (no dialog)", "Install with the system installer", "Save files for adb on a computer")
        AlertDialog.Builder(this).setTitle("$newPkg is ready (${apks.size} APK file${if (apks.size == 1) "" else "s"})")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> adbInstall(newPkg, apks)
                    1 -> install(newPkg, apks)
                    else -> saveForAdb(newPkg, apks)
                }
            }.setNegativeButton("Close", null).show()
    }

    private fun adbInstall(newPkg: String, apks: List<File>) {
        if (!AdbInstaller.supported) {
            error("Installing through adb on the phone needs Android 11 or newer (it uses Wireless debugging).")
            return
        }
        val dp = resources.displayMetrics.density
        val msg = TextView(this).apply { text = "Starting…"; setPadding((20 * dp).toInt(), (8 * dp).toInt(), (20 * dp).toInt(), 0) }
        val dlg = AlertDialog.Builder(this).setTitle("Installing $newPkg")
            .setView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(ProgressBar(context)); addView(msg) })
            .setCancelable(false).show()
        Thread {
            try {
                AdbInstaller.install(this, apks) { m -> runOnUiThread { msg.text = m } }
                runOnUiThread {
                    dlg.dismiss()
                    AlertDialog.Builder(this).setTitle("Installed").setMessage("$newPkg is installed.").setPositiveButton("OK", null).show()
                }
            } catch (e: AdbPairingRequiredException) {
                runOnUiThread { dlg.dismiss(); showAdbSetup(newPkg, apks, "This phone isn't paired with Clock Maker yet.") }
            } catch (e: Throwable) {
                val why = e.javaClass.simpleName + ": " + e.message
                runOnUiThread { dlg.dismiss(); showAdbSetup(newPkg, apks, why) }
            }
        }.start()
    }

    private fun showAdbSetup(newPkg: String, apks: List<File>, reason: String) {
        val items = arrayOf(
            "Open developer options (then pair)",
            "Enter the pairing code here",
            "Try the install again",
        )
        AlertDialog.Builder(this).setTitle("Set up adb on this phone")
            .setMessage(
                reason + "\n\nOne-time setup:\n" +
                    "1. Connect to Wi-Fi.\n" +
                    "2. Developer options > Wireless debugging: turn it on.\n" +
                    "3. Tap \"Pair device with pairing code\".\n" +
                    "4. Pull down the notification shade and type the code into the Clock Maker notification.\n" +
                    "5. Come back here and choose \"Try the install again\"."
            )
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
                        AdbInstaller.startPairingDiscovery(this)
                        try { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
                        catch (_: Exception) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
                    }
                    1 -> askPairingCode(newPkg, apks)
                    else -> adbInstall(newPkg, apks)
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun askPairingCode(newPkg: String, apks: List<File>) {
        AdbInstaller.startPairingDiscovery(this)
        val dp = resources.displayMetrics.density
        val code = EditText(this).apply { hint = "6-digit pairing code"; isSingleLine = true; inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding((20 * dp).toInt(), (8 * dp).toInt(), (20 * dp).toInt(), 0)
            addView(TextView(context).apply {
                text = "Open \"Pair device with pairing code\" in Wireless debugging (use split-screen or a pop-up window so it stays open), then type its code here."
            })
            addView(code)
        }
        AlertDialog.Builder(this).setTitle("Pairing code").setView(box).setNegativeButton("Cancel", null)
            .setPositiveButton("Pair") { _, _ ->
                val c = code.text.toString()
                Thread {
                    try {
                        AdbInstaller.pair(this, AdbInstaller.pairingPort, c)
                        AdbInstaller.stopPairingDiscovery()
                        runOnUiThread { adbInstall(newPkg, apks) }
                    } catch (e: Throwable) {
                        runOnUiThread { showAdbSetup(newPkg, apks, "Pairing failed: " + e.message) }
                    }
                }.start()
            }.show()
    }

    private fun saveForAdb(newPkg: String, apks: List<File>) {
        try {
            val dir: String
            if (Build.VERSION.SDK_INT >= 29) {
                val rel = "Download/ClockMaker/$newPkg/"
                val coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI
                contentResolver.delete(coll, "${MediaStore.MediaColumns.RELATIVE_PATH}=?", arrayOf(rel))
                for (f in apks) {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                        put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                    }
                    val uri = contentResolver.insert(coll, values) ?: throw IOException("Couldn't create ${f.name}")
                    contentResolver.openOutputStream(uri)!!.use { out -> f.inputStream().use { it.copyTo(out) } }
                }
                dir = "/sdcard/" + rel.trimEnd('/')
            } else {
                val target = File(getExternalFilesDir(null), "ClockMaker/$newPkg").apply { deleteRecursively(); mkdirs() }
                apks.forEach { it.copyTo(File(target, it.name)) }
                dir = target.absolutePath
            }
            val cmd = "adb shell \"pm install-multiple -r $dir/*.apk\""
            val dp = resources.displayMetrics.density
            val text = TextView(this).apply {
                this.text = "Saved to $dir\n\nOn a computer with USB debugging, run:\n\n$cmd"
                setTextIsSelectable(true); setPadding((20 * dp).toInt(), (8 * dp).toInt(), (20 * dp).toInt(), 0)
            }
            AlertDialog.Builder(this).setTitle("Saved for adb").setView(text)
                .setPositiveButton("OK", null)
                .setNeutralButton("Copy command") { _, _ ->
                    (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("adb", cmd))
                }.show()
        } catch (ex: Exception) {
            error("Couldn't save the files: " + ex.javaClass.simpleName + ": " + ex.message)
        }
    }

    private fun install(newPkg: String, apks: List<File>) {
        if (!packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(this).setTitle("Allow installs")
                .setMessage("Allow Clock Maker to install apps, then clone again.")
                .setPositiveButton("Open settings") { _, _ ->
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                }.setNegativeButton("Cancel", null).show()
            return
        }
        try {
            val installer = packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(newPkg) }
            val id = installer.createSession(params)
            installer.openSession(id).use { session ->
                for (f in apks) {
                    f.inputStream().use { input ->
                        session.openWrite(f.name, 0, f.length()).use { out -> input.copyTo(out); session.fsync(out) }
                    }
                }
                val result = PendingIntent.getBroadcast(
                    this, id, Intent(this, InstallReceiver::class.java).setPackage(packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(result.intentSender)
            }
        } catch (ex: Exception) {
            error("Install failed: " + ex.message)
        }
    }
}
