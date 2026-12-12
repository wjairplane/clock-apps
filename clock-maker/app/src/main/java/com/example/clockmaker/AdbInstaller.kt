package com.example.clockmaker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.android.AdbMdns
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.conscrypt.Conscrypt
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Security
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date

/** Installs APKs through the phone's own adbd (Wireless debugging), so no system install dialog is shown. */
object AdbInstaller {
    const val KEY_CODE = "code"
    const val EXTRA_PORT = "port"
    private const val CHANNEL = "adb-pairing"
    private const val NOTIFICATION_ID = 42

    val supported get() = Build.VERSION.SDK_INT >= 30

    @Volatile var pairingPort = 0
    private var manager: Manager? = null
    private var pairingMdns: AdbMdns? = null

    private class Manager(context: Context) : AbsAdbConnectionManager() {
        private val key: PrivateKey
        private val cert: Certificate

        init {
            setApi(Build.VERSION.SDK_INT)
            setThrowOnUnauthorised(true)
            val keyFile = File(context.filesDir, "adb_key.pk8")
            val certFile = File(context.filesDir, "adb_cert.der")
            val loaded: Pair<PrivateKey, Certificate>? = try {
                if (keyFile.exists() && certFile.exists()) {
                    val k = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                    val c = certFile.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
                    k to c
                } else null
            } catch (_: Exception) { null }
            val (k, c) = loaded ?: generate().also { (nk, nc) -> keyFile.writeBytes(nk.encoded); certFile.writeBytes(nc.encoded) }
            key = k
            cert = c
        }

        private fun generate(): Pair<PrivateKey, Certificate> {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            val subject = X500Name("CN=ClockMaker")
            val now = System.currentTimeMillis()
            val builder = JcaX509v3CertificateBuilder(
                subject, BigInteger.valueOf(now), Date(now - 86_400_000L), Date(now + 25 * 365 * 86_400_000L), subject, pair.public,
            )
            val signer = JcaContentSignerBuilder("SHA512withRSA").build(pair.private)
            val cert: Certificate = JcaX509CertificateConverter().getCertificate(builder.build(signer))
            return pair.private to cert
        }

        override fun getPrivateKey(): PrivateKey = key
        override fun getCertificate(): Certificate = cert
        override fun getDeviceName(): String = "ClockMaker"
    }

    @Synchronized
    private fun manager(context: Context): Manager {
        manager?.let { return it }
        if (Security.getProvider("Conscrypt") == null) Security.insertProviderAt(Conscrypt.newProvider(), 1)
        return Manager(context.applicationContext).also { manager = it }
    }

    /** Watches for the "Pair device with pairing code" screen and offers a notification to type the code into. */
    @Synchronized
    fun startPairingDiscovery(context: Context) {
        if (pairingMdns?.isRunning == true) return
        val app = context.applicationContext
        pairingMdns = AdbMdns(app, AdbMdns.SERVICE_TYPE_TLS_PAIRING) { _, port ->
            if (port > 0) { pairingPort = port; postCodePrompt(app, port) }
        }.also { it.start() }
    }

    @Synchronized
    fun stopPairingDiscovery() {
        pairingMdns?.stop()
        pairingMdns = null
        pairingPort = 0
    }

    fun pair(context: Context, port: Int, code: String) {
        if (port <= 0) throw IOException("No pairing port yet. Open \"Pair device with pairing code\" in Wireless debugging first.")
        if (!manager(context).pair("127.0.0.1", port, code.trim())) throw IOException("Pairing was refused. Check the code.")
    }

    private fun notifications(context: Context): NotificationManager {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "ADB pairing", NotificationManager.IMPORTANCE_HIGH))
        return nm
    }

    private fun postCodePrompt(context: Context, port: Int) {
        val reply = PendingIntent.getBroadcast(
            context, 0, Intent(context, PairingReceiver::class.java).putExtra(EXTRA_PORT, port),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        val input = RemoteInput.Builder(KEY_CODE).setLabel("Pairing code").build()
        val action = Notification.Action.Builder(Icon.createWithResource(context, android.R.drawable.ic_dialog_info), "Enter pairing code", reply)
            .addRemoteInput(input).build()
        notifications(context).notify(
            NOTIFICATION_ID,
            Notification.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Clock Maker").setContentText("Enter the pairing code shown in Wireless debugging")
                .addAction(action).build(),
        )
    }

    fun status(context: Context, text: String) {
        notifications(context).notify(
            NOTIFICATION_ID,
            Notification.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Clock Maker").setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).build(),
        )
    }

    private fun run(m: AbsAdbConnectionManager, command: String): String =
        m.openStream("exec:$command").use { it.openInputStream().readBytes().toString(Charsets.UTF_8).trim() }

    /**
     * Installs [apks] (one app: base plus splits) as a single package-installer session over adb.
     * Throws AdbPairingRequiredException if this phone has not been paired yet.
     */
    fun install(context: Context, apks: List<File>, log: (String) -> Unit) {
        val m = manager(context)
        log("Connecting to adb…")
        try { m.disconnect() } catch (_: Exception) {}
        if (!m.autoConnect(context.applicationContext, 15_000)) throw IOException("Couldn't connect. Is Wireless debugging turned on?")

        log("Starting install session…")
        val created = run(m, "cmd package install-create -r -S ${apks.sumOf { it.length() }}")
        val id = Regex("\\[(\\d+)]").find(created)?.groupValues?.get(1) ?: throw IOException("Couldn't create an install session: $created")
        try {
            for ((i, f) in apks.withIndex()) {
                log("Sending ${f.name} (${i + 1}/${apks.size})…")
                m.openStream("exec:cmd package install-write -S ${f.length()} $id ${i}_${f.name} -").use { s ->
                    val out = s.openOutputStream()
                    f.inputStream().use { it.copyTo(out, 64 * 1024) }
                    out.flush()
                    val result = s.openInputStream().readBytes().toString(Charsets.UTF_8).trim()
                    if (!result.startsWith("Success")) throw IOException("Sending ${f.name} failed: $result")
                }
            }
            log("Installing…")
            val result = run(m, "cmd package install-commit $id")
            if (!result.contains("Success")) throw IOException(result.ifEmpty { "install-commit returned nothing" })
        } catch (e: Throwable) {
            try { run(m, "cmd package install-abandon $id") } catch (_: Exception) {}
            throw e
        }
    }
}
