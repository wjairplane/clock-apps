package clockmaker

import java.io.File
import java.io.FileInputStream
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate

/** Command line wrapper used for testing the library on a computer. */
fun main(args: Array<String>) {
    if (args.size < 6) { println("usage: in.apk out.apk newPackage label keystore storepass [alias]"); return }
    val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { FileInputStream(args[4]).use { load(it, args[5].toCharArray()) } }
    val alias = args.getOrElse(6) { ks.aliases().nextElement() }
    val key = ks.getKey(alias, args[5].toCharArray()) as PrivateKey
    val cert = ks.getCertificate(alias) as X509Certificate
    val r = ApkCloner.clone(File(args[0]), File(args[1]), CloneOptions(args[2], args[3]), key, listOf(cert)) { println(it) }
    println("done: ${r.oldPackage}, ${r.renamedNames} names, ${r.patchedXml} xml, ${r.patchedDex} dex")
}
