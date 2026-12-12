package clockmaker

import com.android.apksig.ApkSigner
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.ZipFile

class CloneOptions(val newPackage: String, val label: String?, val clockFilters: Boolean = true)

class CloneReport(val oldPackage: String, val renamedNames: Int, val patchedXml: Int, val patchedDex: Int)

class CloneException(msg: String) : Exception(msg)

object ApkCloner {
    val ALARM_ACTIONS = listOf(
        "SET_ALARM", "SHOW_ALARMS", "SET_TIMER", "SHOW_TIMERS", "DISMISS_ALARM", "SNOOZE_ALARM", "DISMISS_TIMER"
    ).map { "android.intent.action.$it" }

    private val CLASS_ATTRS = setOf("name", "targetActivity", "parentActivityName", "backupAgent", "manageSpaceActivity", "appComponentFactory")
    private val COMPONENTS = setOf("application", "activity", "activity-alias", "service", "receiver", "provider")

    fun clone(
        input: File, output: File, opts: CloneOptions,
        key: PrivateKey, certs: List<X509Certificate>, log: (String) -> Unit = {},
    ): CloneReport {
        val unsigned = File(output.parentFile, output.name + ".unsigned")
        try {
            ZipFile(input).use { zf ->
                val mEntry = zf.getEntry("AndroidManifest.xml") ?: throw CloneException("No AndroidManifest.xml")
                val mx = Axml.parse(zf.getInputStream(mEntry).readBytes())
                val els = mx.elements()
                val root = els.firstOrNull { mx.elementName(it) == "manifest" } ?: throw CloneException("Bad manifest")
                val pkgAttr = root.attrs.firstOrNull { mx.attrName(it) == "package" } ?: throw CloneException("Manifest has no package")
                val old = mx.attrString(pkgAttr)!!
                if (old == opts.newPackage) throw CloneException("New package must differ from $old")
                if (root.attrs.any { mx.attrName(it) == "split" || mx.attrName(it) == "isSplitRequired" } ||
                    zf.getEntry("classes.dex") == null)
                    throw CloneException("Split APKs / app bundles are not supported")
                if (root.attrs.any { mx.attrName(it) == "sharedUserId" })
                    log("warning: sharedUserId is set; the clone cannot share the original's UID")

                val authorities = els.filter { mx.elementName(it) == "provider" }
                    .mapNotNull { e -> e.attrs.firstOrNull { mx.attrName(it) == "authorities" }?.let { mx.attrString(it) } }
                val perms = els.filter { mx.elementName(it) == "permission" }
                    .mapNotNull { e -> e.attrs.firstOrNull { mx.attrName(it) == "name" }?.let { mx.attrString(it) } }
                val names = Names(old, opts.newPackage, authorities, perms)
                log("renaming $old -> ${opts.newPackage} (${names.size} identifiers)")

                // 1) expand relative class names while they still refer to the old package
                for (e in els) {
                    if (mx.elementName(e) !in COMPONENTS) continue
                    for (a in e.attrs) {
                        if (mx.attrName(a) !in CLASS_ATTRS) continue
                        val v = mx.attrString(a) ?: continue
                        if (v.isEmpty()) continue
                        if (mx.elementName(e) != "application" && mx.attrName(a) == "name" || mx.elementName(e) == "application") {
                            val full = when {
                                v.startsWith(".") -> old + v
                                !v.contains('.') -> "$old.$v"
                                else -> null
                            }
                            if (full != null) mx.setAttrString(a, full)
                        } else if (mx.attrName(a) != "name") {
                            val full = when { v.startsWith(".") -> old + v; !v.contains('.') -> "$old.$v"; else -> null }
                            if (full != null) mx.setAttrString(a, full)
                        }
                    }
                }
                // 2) label
                if (opts.label != null) {
                    mx.elements().firstOrNull { mx.elementName(it) == "application" }
                        ?.attrs?.firstOrNull { mx.attrName(it) == "label" }?.let { mx.setAttrString(it, opts.label) }
                }
                // 3) clock/alarm intent filters on the launcher activity
                if (opts.clockFilters) {
                    var current: Axml.Element? = null
                    var launcher: Axml.Element? = null
                    for (e in mx.elements()) {
                        val n = mx.elementName(e)
                        if (n == "activity" || n == "activity-alias") current = e
                        if (n == "category" && current != null && launcher == null &&
                            e.attrs.any { mx.attrString(it) == "android.intent.category.LAUNCHER" }) launcher = current
                    }
                    if (launcher == null) throw CloneException("No launcher activity found")
                    val nameAttr = launcher.attrs.first { mx.attrName(it) == "name" }
                    val tree = Axml.Node("intent-filter", null,
                        ALARM_ACTIONS.map { Axml.Node("action", it) } + Axml.Node("category", "android.intent.category.DEFAULT"))
                    mx.appendChildTree(launcher, tree, nameAttr.ns, nameAttr.name)
                    log("added clock/alarm intent filters")
                }
                mx.mapStrings { names.map(it) }
                val manifestBytes = mx.write()

                var xmlCount = 0; var dexCount = 0
                val aligned = AlignedZip(BufferedOutputStream(FileOutputStream(unsigned), 1 shl 16))
                val entries = zf.entries().toList()
                for (ze in entries) {
                    val n = ze.name
                    if (ze.isDirectory) continue
                    if (n.startsWith("META-INF/") && (n == "META-INF/MANIFEST.MF" || n.endsWith(".SF") || n.endsWith(".RSA") || n.endsWith(".DSA") || n.endsWith(".EC"))) continue
                    val stored = ze.method == java.util.zip.ZipEntry.STORED
                    when {
                        n == "AndroidManifest.xml" -> aligned.add(n, manifestBytes, false)
                        n == "resources.arsc" -> {
                            val b = Arsc.patch(zf.getInputStream(ze).readBytes(), old, opts.newPackage) { names.map(it) }
                            aligned.add(n, b, true)
                        }
                        n.startsWith("classes") && n.endsWith(".dex") -> {
                            val b = zf.getInputStream(ze).readBytes()
                            val p = try { DexPatcher.patch(b, names) } catch (ex: Exception) { throw CloneException("Can't process $n (${ex.javaClass.simpleName}: ${ex.message})") }
                            if (p != null) { dexCount++; log("patched $n") }
                            aligned.add(n, p ?: b, stored)
                        }
                        n.startsWith("res/") && n.endsWith(".xml") -> {
                            val b = zf.getInputStream(ze).readBytes()
                            var out = b
                            if (Axml.isAxml(b)) {
                                val ax = Axml.parse(b)
                                if (ax.mapStrings { names.map(it) }) { out = ax.write(); xmlCount++ }
                            }
                            aligned.add(n, out, stored)
                        }
                        else -> aligned.add(n, zf.getInputStream(ze).readBytes(), stored)
                    }
                }
                aligned.finish()
                log("signing")
                val cfg = ApkSigner.SignerConfig.Builder("clone", key, certs).build()
                ApkSigner.Builder(listOf(cfg)).setInputApk(unsigned).setOutputApk(output).build().sign()
                return CloneReport(old, names.size, xmlCount, dexCount)
            }
        } finally {
            unsigned.delete()
        }
    }
}
