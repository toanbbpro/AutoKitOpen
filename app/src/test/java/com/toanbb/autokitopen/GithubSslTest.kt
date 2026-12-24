package com.toanbb.autokitopen

import com.toanbb.autokitopen.update.BundledTrust
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager

class GithubSslTest {
    private fun pemFile(): File {
        val local = File("src/main/res/raw/github_roots.pem")
        return if (local.exists()) local else File("app/src/main/res/raw/github_roots.pem")
    }

    private val rejectingSystemTm = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
            throw CertificateException("reject client")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
            throw CertificateException("reject server")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    @Test
    fun bundledPemContainsValidExpectedRoots() {
        val certs = pemFile().inputStream().use { BundledTrust.loadCerts(it) }
        assertEquals(4, certs.size)
        val subjects = certs.map { it.subjectX500Principal.name }
        assertTrue(subjects.any { it.contains("Sectigo Public Server Authentication Root E46") })
        assertTrue(subjects.any { it.contains("ISRG Root X1") })
        certs.forEach { it.checkValidity() }
    }

    @Test
    fun compositeRejectsUntrustedCertWhenSystemRejects() {
        val bundled = pemFile().inputStream().use { BundledTrust.loadCerts(it) }
        val bundledSubjects = bundled.map { it.subjectX500Principal.name }.toSet()
        val untrusted = BundledTrust.systemTrustManager().acceptedIssuers
            .first { it.subjectX500Principal.name !in bundledSubjects }

        val tm = BundledTrust.compositeTrustManager(rejectingSystemTm, bundled)
        assertThrows(CertificateException::class.java) {
            tm.checkServerTrusted(arrayOf(untrusted), "RSA")
        }
    }

    @Test
    fun compositeAcceptsBundledRootWhenSystemRejects() {
        val bundled = pemFile().inputStream().use { BundledTrust.loadCerts(it) }
        val isrgX1 = bundled.first { it.subjectX500Principal.name.contains("ISRG Root X1") }

        val tm = BundledTrust.compositeTrustManager(rejectingSystemTm, bundled)
        tm.checkServerTrusted(arrayOf(isrgX1), "RSA")
    }

    @Test
    fun sslSocketFactoryInitializesTls12() {
        val factory = pemFile().inputStream().use { BundledTrust.sslSocketFactory(it) }
        assertTrue(factory.defaultCipherSuites.isNotEmpty())
    }
}
