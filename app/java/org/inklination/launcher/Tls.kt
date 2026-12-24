package org.inklination.launcher

import android.content.Context
import android.os.Build
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.*

/**
 * Android before 7.1.1 does not know the certificate authority behind Let's Encrypt, which many home
 * servers use. On those versions its roots are trusted as well as the device's own.
 */
object Tls {
    var factory: SSLSocketFactory? = null
        private set

    fun init(c: Context) {
        if (Build.VERSION.SDK_INT >= 26) return
        val names = c.assets.list("certs") ?: return
        if (names.isEmpty()) return
        fun manager(ks: KeyStore?) = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(ks) }.trustManagers.filterIsInstance<X509TrustManager>().first()
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null) }
        val cf = CertificateFactory.getInstance("X.509")
        for (n in names) c.assets.open("certs/$n").use { ks.setCertificateEntry(n, cf.generateCertificate(it)) }
        val device = manager(null)
        val extra = manager(ks)
        val both = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = device.checkClientTrusted(chain, type)
            override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) {
                try { device.checkServerTrusted(chain, type) } catch (e: CertificateException) { extra.checkServerTrusted(chain, type) }
            }
            override fun getAcceptedIssuers() = device.acceptedIssuers + extra.acceptedIssuers
        }
        factory = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(both), null) }.socketFactory
    }
}
