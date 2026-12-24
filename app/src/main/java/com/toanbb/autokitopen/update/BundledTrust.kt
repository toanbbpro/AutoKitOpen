package com.toanbb.autokitopen.update

import java.io.InputStream
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

object BundledTrust {
    fun loadCerts(pem: InputStream): List<X509Certificate> {
        val cf = CertificateFactory.getInstance("X.509")
        val certs = cf.generateCertificates(pem).map { it as X509Certificate }
        require(certs.isNotEmpty()) { "No certificates found in bundled PEM" }
        return certs
    }

    fun systemTrustManager(): X509TrustManager {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(null as KeyStore?)
        return tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    fun compositeTrustManager(
        systemTm: X509TrustManager,
        bundled: List<X509Certificate>
    ): X509TrustManager {
        require(bundled.isNotEmpty()) { "Bundled certificate list is empty" }
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            bundled.forEachIndexed { i, cert -> setCertificateEntry("ca$i", cert) }
        }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(ks)
        val bundledTm = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
        val issuers = systemTm.acceptedIssuers + bundledTm.acceptedIssuers

        return object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
                systemTm.checkClientTrusted(chain, authType)
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                try {
                    systemTm.checkServerTrusted(chain, authType)
                } catch (_: CertificateException) {
                    bundledTm.checkServerTrusted(chain, authType)
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = issuers.copyOf()
        }
    }

    fun sslSocketFactory(pem: InputStream): SSLSocketFactory {
        val tm = compositeTrustManager(systemTrustManager(), loadCerts(pem))
        return SSLContext.getInstance("TLSv1.2").apply {
            init(null, arrayOf(tm), null)
        }.socketFactory
    }
}
