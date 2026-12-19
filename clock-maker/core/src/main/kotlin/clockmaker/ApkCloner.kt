package clockmaker

import com.android.apksig.ApkSigner
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.ZipFile

class CloneOptions(
    val newPackage: String, val label: String?, val clockFilters: Boolean = true,
    /** Keep the app out of the app drawer: LAUNCHER categories become INFO (a front door that is not listed). */
    val hideFromLauncher: Boolean = false,
)

class CloneReport(
    val oldPackage: String, val renamedNames: Int, val patchedXml: Int, val patchedDex: Int,
    val outputs: List<File>,
)

class CloneException(msg: String) : Exception(msg)

object ApkCloner {
    /**
     * The Android version every output is signed for. Without it apksig reads the minimum version from each
     * APK's manifest, and a config split (split_config.arm64_v8a.apk and the like) has no <uses-sdk>, so it
     * counts as Android 1 and gets a SHA-1 v1 signature. The clone key in the Android Keystore only allows
     * SHA-256, so signing the split failed with InvalidKeyException. Clock Maker itself needs Android 7.0
     * (API 24), and clones are only installed on the phone that made them, so 24 is always safe.
     */
    const val SIGNING_MIN_SDK = 24

    val ALARM_ACTIONS = listOf(
        "SET_ALARM", "SHOW_ALARMS", "SET_TIMER", "SHOW_TIMERS", "DISMISS_ALARM", "SNOOZE_ALARM", "DISMISS_TIMER"
    ).map { "android.intent.action.$it" }

    private val CLASS_ATTRS = setOf("name", "targetActivity", "parentActivityName", "backupAgent", "manageSpaceActivity", "appComponentFactory")
    private val COMPONENTS = setOf("application", "activity", "activity-alias", "service", "receiver", "provider")

    private class Info(
        val file: File, val pkg: String, val split: String?, val splitRequired: Boolean, val minSdk: Int?,
        val authorities: List<String>, val perms: List<String>, val hasLauncher: Boolean,
    )

    private class Counters { var xml = 0; var dex = 0 }

    private fun findLauncher(mx: Axml): Axml.Element? {
        var current: Axml.Element? = null
        for (e in mx.elements()) {
            val n = mx.elementName(e)
            if (n == "activity" || n == "activity-alias") current = e
            if (n == "category" && current != null && e.attrs.any { mx.attrString(it) == "android.intent.category.LAUNCHER" }) return current
        }
        return null
    }

    private fun inspect(f: File): Info = try { inspectZip(f) } catch (e: CloneException) { throw e } catch (e: Throwable) {
        throw CloneException("${f.name} (${f.length()} bytes): can't read it as an APK: ${e.javaClass.simpleName}: ${e.message}")
    }

    private fun inspectZip(f: File): Info = ZipFile(f).use { zf ->
        val mEntry = zf.getEntry("AndroidManifest.xml") ?: throw CloneException("${f.name}: no AndroidManifest.xml")
        val mx = Axml.parse(zf.getInputStream(mEntry).readBytes())
        val els = mx.elements()
        val root = els.firstOrNull { mx.elementName(it) == "manifest" } ?: throw CloneException("${f.name}: bad manifest")
        fun rootAttr(n: String) = root.attrs.firstOrNull { mx.attrName(it) == n }
        val pkg = rootAttr("package")?.let { mx.attrString(it) } ?: throw CloneException("${f.name}: manifest has no package")
        Info(
            f, pkg,
            split = rootAttr("split")?.let { mx.attrString(it) },
            splitRequired = rootAttr("isSplitRequired")?.let { mx.attrString(it) == "true" || it.data == -1 } ?: false,
            minSdk = els.firstOrNull { mx.elementName(it) == "uses-sdk" }?.attrs?.firstOrNull { mx.attrName(it) == "minSdkVersion" }
                ?.takeIf { it.dataType == 0x10 }?.data,
            authorities = els.filter { mx.elementName(it) == "provider" }
                .mapNotNull { e -> e.attrs.firstOrNull { mx.attrName(it) == "authorities" }?.let { mx.attrString(it) } },
            perms = els.filter { mx.elementName(it) == "permission" }
                .mapNotNull { e -> e.attrs.firstOrNull { mx.attrName(it) == "name" }?.let { mx.attrString(it) } },
            hasLauncher = findLauncher(mx) != null,
        )
    }

    /**
     * Clones one app. [inputs] is the base APK alone, or the base plus all of its config/feature splits.
     * Every output is written to [outDir] and signed with the same key, so they install together as one app.
     */
    fun cloneAll(
        inputs: List<File>, outDir: File, opts: CloneOptions,
        key: PrivateKey, certs: List<X509Certificate>, log: (String) -> Unit = {},
    ): CloneReport {
        if (inputs.isEmpty()) throw CloneException("No APK given")
        val infos = inputs.map { inspect(it) }
        val old = infos.first().pkg
        infos.firstOrNull { it.pkg != old }?.let { throw CloneException("${it.file.name} belongs to ${it.pkg}, not $old") }
        if (old == opts.newPackage) throw CloneException("New package must differ from $old")
        val bases = infos.filter { it.split == null }
        if (bases.isEmpty()) throw CloneException("No base APK among the files")
        if (bases.size > 1) throw CloneException("More than one base APK among the files")
        val base = bases[0]
        if (base.splitRequired && infos.size == 1)
            throw CloneException("This APK is only part of a split app; all of its APK files are needed")
        val launcherApk = if (opts.clockFilters) infos.firstOrNull { it.hasLauncher } ?: throw CloneException("No launcher activity found") else null

        // The rename map must cover every APK: a feature split can define providers and permissions too.
        val names = Names(old, opts.newPackage, infos.flatMap { it.authorities }, infos.flatMap { it.perms })
        log("renaming $old -> ${opts.newPackage} (${names.size} identifiers, ${infos.size} APK file${if (infos.size == 1) "" else "s"})")

        // Splits have no uses-sdk of their own, so every APK of the app is signed for the base app's minimum SDK.
        val signingMinSdk = maxOf(SIGNING_MIN_SDK, base.minSdk ?: SIGNING_MIN_SDK)

        outDir.mkdirs()
        val used = HashSet<String>()
        val outputs = ArrayList<File>()
        val c = Counters()
        try {
            for (info in infos) {
                var name = if (info === base) "base.apk" else info.file.name
                while (!used.add(name)) name = "x_$name"
                val out = File(outDir, name)
                outputs.add(out)
                val tag = if (infos.size == 1) "" else "[${info.split ?: "base"}] "
                process(info, out, names, opts, isBase = info === base, addFilters = info === launcherApk, key, certs, signingMinSdk, c) { log(tag + it) }
            }
        } catch (t: Throwable) {
            outputs.forEach { it.delete() }
            throw t
        }
        return CloneReport(old, names.size, c.xml, c.dex, outputs)
    }

    /**
     * Signs [input] into [output]. [minSdk] tells apksig the oldest Android version to support; without it
     * apksig reads uses-sdk from the manifest and, for a split that has none, assumes a very old version and
     * adds a SHA-1 JAR signature, which a key limited to SHA-256 (the Android Keystore key) refuses.
     */
    internal fun sign(input: File, output: File, key: PrivateKey, certs: List<X509Certificate>, minSdk: Int?) {
        val cfg = ApkSigner.SignerConfig.Builder("clone", key, certs).build()
        ApkSigner.Builder(listOf(cfg)).setInputApk(input).setOutputApk(output)
            .setAlignmentPreserved(true).setLibraryPageAlignmentBytes(16384)
            .apply {
                if (minSdk != null) setMinSdkVersion(minSdk)
                // Android 7+ checks the v2/v3 signatures; the old JAR (v1) signature is not needed there.
                if (minSdk != null && minSdk >= SIGNING_MIN_SDK) setV1SigningEnabled(false)
            }
            .build().sign()
    }

    private fun describe(t: Throwable): String =
        generateSequence(t) { it.cause }.take(3).joinToString(" <- ") { it.javaClass.simpleName + ": " + it.message }

    private fun process(
        info: Info, output: File, names: Names, opts: CloneOptions, isBase: Boolean, addFilters: Boolean,
        key: PrivateKey, certs: List<X509Certificate>, signingMinSdk: Int, c: Counters, log: (String) -> Unit,
    ) {
        val old = info.pkg
        val unsigned = File(output.parentFile, output.name + ".unsigned")
        var stage = "reading the manifest"
        try {
            ZipFile(info.file).use { zf ->
                val mx = Axml.parse(zf.getInputStream(zf.getEntry("AndroidManifest.xml")).readBytes())
                val els = mx.elements()
                val root = els.first { mx.elementName(it) == "manifest" }
                if (isBase && root.attrs.any { mx.attrName(it) == "sharedUserId" })
                    log("warning: sharedUserId is set; the clone cannot share the original's UID")

                // 1) expand relative class names while they still refer to the old package
                for (e in els) {
                    if (mx.elementName(e) !in COMPONENTS) continue
                    for (a in e.attrs) {
                        if (mx.attrName(a) !in CLASS_ATTRS) continue
                        val v = mx.attrString(a) ?: continue
                        if (v.isEmpty()) continue
                        val full = when {
                            v.startsWith(".") -> old + v
                            !v.contains('.') -> "$old.$v"
                            else -> null
                        }
                        if (full != null) mx.setAttrString(a, full)
                    }
                }
                // 2) label (the base APK carries the app name)
                if (isBase && opts.label != null) {
                    els.firstOrNull { mx.elementName(it) == "application" }
                        ?.attrs?.firstOrNull { mx.attrName(it) == "label" }?.let { mx.setAttrString(it, opts.label) }
                }
                // 3) clock/alarm intent filters on the launcher activity
                if (addFilters) {
                    val launcher = findLauncher(mx)!!
                    val nameAttr = launcher.attrs.first { mx.attrName(it) == "name" }
                    val tree = Axml.Node("intent-filter", null,
                        ALARM_ACTIONS.map { Axml.Node("action", it) } + Axml.Node("category", "android.intent.category.DEFAULT"))
                    mx.appendChildTree(launcher, tree, nameAttr.ns, nameAttr.name)
                    log("added clock/alarm intent filters")
                }
                if (opts.hideFromLauncher) {
                    mx.mapStrings { if (it == "android.intent.category.LAUNCHER") "android.intent.category.INFO" else null }
                    log("hidden from the app drawer")
                }
                mx.mapStrings { names.map(it) }
                val manifestBytes = mx.write()

                val aligned = AlignedZip(BufferedOutputStream(FileOutputStream(unsigned), 1 shl 16))
                for (ze in zf.entries().toList()) {
                    val n = ze.name
                    if (ze.isDirectory) continue
                    stage = "entry $n"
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
                            val p = DexPatcher.patch(b, names)
                            if (p != null) { c.dex++; log("patched $n") }
                            aligned.add(n, p ?: b, stored)
                        }
                        n.startsWith("res/") && n.endsWith(".xml") -> {
                            val b = zf.getInputStream(ze).readBytes()
                            var out = b
                            if (Axml.isAxml(b)) {
                                val ax = Axml.parse(b)
                                if (ax.mapStrings { names.map(it) }) { out = ax.write(); c.xml++ }
                            }
                            aligned.add(n, out, stored)
                        }
                        else -> aligned.add(n, zf.getInputStream(ze).readBytes(), stored)
                    }
                }
                aligned.finish()
            }
            stage = "signing the output"
            log("signing")
            sign(unsigned, output, key, certs, signingMinSdk)
            stage = "checking native libraries"
            val after = NativeLibCheck.inspect(output)
            if (after.libs.isNotEmpty()) {
                val before = NativeLibCheck.inspect(info.file)
                log("native libs: original ${before.summary()}; clone ${after.summary()}")
                val bad = after.problems()
                if (bad.isNotEmpty()) {
                    val orig = before.problems()
                    throw CloneException(
                        "${info.file.name}: native libraries would not install (${bad.size}): " + bad.take(4).joinToString("; ") +
                            (if (orig.isNotEmpty()) " [the original app has ${orig.size} such problem(s) too]" else "")
                    )
                }
            }
        } catch (e: CloneException) {
            throw e
        } catch (e: Throwable) {
            throw CloneException("${info.file.name}, $stage: ${describe(e)}")
        } finally {
            unsigned.delete()
        }
    }
}
