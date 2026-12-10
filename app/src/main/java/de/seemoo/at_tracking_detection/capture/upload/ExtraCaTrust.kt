package de.seemoo.at_tracking_detection.capture.upload

import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Trusts the system CAs plus the CA(s) in a PEM string, for an upload server with a self-signed or
 * home CA certificate. Only the upload client uses it; the rest of the app keeps the system CAs.
 */
internal class ExtraCaTrust(pem: String) {

    private val system: X509TrustManager = trustManager(null)
    private val extra: X509TrustManager = trustManager(
        KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            val certs = CertificateFactory.getInstance("X.509").generateCertificates(pem.byteInputStream())
            require(certs.isNotEmpty()) { "No certificate in CAPTURE_UPLOAD_CA_CERT" }
            certs.forEachIndexed { i, cert -> setCertificateEntry("capture_upload_ca_$i", cert) }
        }
    )

    val trustManager: X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
            system.checkClientTrusted(chain, authType)

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            try {
                system.checkServerTrusted(chain, authType)
            } catch (e: CertificateException) {
                extra.checkServerTrusted(chain, authType)
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers + extra.acceptedIssuers
    }

    val sslContext: SSLContext = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), null) }

    private fun trustManager(keyStore: KeyStore?): X509TrustManager =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(keyStore) }
            .trustManagers.filterIsInstance<X509TrustManager>().first()
}
