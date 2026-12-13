package clockmaker

import java.io.File
import java.io.FileInputStream
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate

/** Command line wrapper used for testing the library on a computer. */
fun main(args: Array<String>) {
    val hide = "--hide" in args
    val args = args.filter { it != "--hide" }.toTypedArray()
    if (args.size < 6) { println("usage: outDir newPackage label keystore storepass in.apk [split.apk ...] [--hide]"); return }
    val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { FileInputStream(args[3]).use { load(it, args[4].toCharArray()) } }
    val alias = ks.aliases().nextElement()
    val key = ks.getKey(alias, args[4].toCharArray()) as PrivateKey
    val cert = ks.getCertificate(alias) as X509Certificate
    val r = ApkCloner.cloneAll(args.drop(5).map { File(it) }, File(args[0]), CloneOptions(args[1], args[2], hideFromLauncher = hide), key, listOf(cert)) { println(it) }
    println("done: ${r.oldPackage}, ${r.renamedNames} names, ${r.patchedXml} xml, ${r.patchedDex} dex, ${r.outputs.size} apk")
}
