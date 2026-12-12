package com.example.clockmaker

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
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
import java.io.File

class MainActivity : Activity() {
    private class Entry(val pkg: String, val label: String, val icon: Drawable, val info: ApplicationInfo)

    private var all: List<Entry> = emptyList()
    private var shown: List<Entry> = emptyList()
    private lateinit var status: TextView
    private lateinit var list: ListView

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
            addView(search); addView(status)
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        })
        Thread {
            val pm = packageManager
            val apps = pm.getInstalledApplications(0)
                .filter { it.packageName != packageName && pm.getLaunchIntentForPackage(it.packageName) != null }
                .map { Entry(it.packageName, it.loadLabel(pm).toString(), it.loadIcon(pm), it) }
                .sortedBy { it.label.lowercase() }
            runOnUiThread { all = apps; filter(""); status.text = "${apps.size} apps" }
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
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding((20 * dp).toInt(), (8 * dp).toInt(), (20 * dp).toInt(), 0)
            addView(TextView(context).apply { text = "New package name" }); addView(pkg)
            addView(TextView(context).apply { text = "New app name" }); addView(label); addView(clock)
        }
        AlertDialog.Builder(this).setTitle("Clone " + e.label).setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Clone") { _, _ ->
                val p = pkg.text.toString().trim()
                if (!Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+").matches(p)) {
                    AlertDialog.Builder(this).setMessage("Invalid package name.").setPositiveButton("OK", null).show()
                } else runClone(e, p, label.text.toString().trim().ifEmpty { null }, clock.isChecked)
            }.show()
    }

    private fun runClone(e: Entry, newPkg: String, label: String?, clock: Boolean) {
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
                val r = ApkCloner.cloneAll(sources.map { File(it) }, dir, CloneOptions(newPkg, label, clock), key, certs) { m ->
                    runOnUiThread { msg.text = m }
                }
                runOnUiThread { dlg.dismiss(); install(newPkg, r.outputs) }
            } catch (ex: CloneException) {
                runOnUiThread { dlg.dismiss(); error(ex.message ?: "Failed") }
            } catch (ex: Throwable) {
                runOnUiThread { dlg.dismiss(); error(ex.javaClass.simpleName + ": " + ex.message + "\n" + ex.stackTrace.take(6).joinToString("\n") { "  at $it" }) }
            }
        }.start()
    }

    private fun error(m: String) {
        val dp = resources.displayMetrics.density
        val text = TextView(this).apply {
            this.text = m; setTextIsSelectable(true); setPadding((20 * dp).toInt(), (8 * dp).toInt(), (20 * dp).toInt(), 0)
        }
        AlertDialog.Builder(this).setTitle("Couldn't clone").setView(text)
            .setPositiveButton("OK", null)
            .setNeutralButton("Copy") { _, _ ->
                (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("error", m))
            }.show()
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
