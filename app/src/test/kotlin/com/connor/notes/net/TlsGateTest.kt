package com.connor.notes.net

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.security.Security

/** The Android-level gate on the bundled TLS stack: API 24-28 get the
 *  Conscrypt provider and the bundled roots; API 29 and above get the
 *  platform stack and root store, unchanged (nothing inserted, nothing
 *  wired). Robolectric at each side of the threshold. */
@RunWith(AndroidJUnit4::class)
class TlsGateTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    @Config(sdk = [30])
    fun api30KeepsThePlatformStack() {
        // Security is JVM-global: assert init() adds nothing, rather
        // than that the provider is globally absent (an earlier sandbox
        // may have inserted it).
        val providerBefore = Security.getProvider("Conscrypt") != null
        Tls.init(context)
        assertFalse(Tls.bundledTrustInstalled)
        assertNull(Tls.setupProblem)
        assertEquals(providerBefore, Security.getProvider("Conscrypt") != null)
    }

    @Test
    @Config(sdk = [24])
    fun api24WiresTheBundledStack() {
        // SUN pinned: earlier Robolectric tests can register their own
        // X.509 provider in this shared JVM, and its factory parses the
        // bundle to zero certificates.
        Tls.init(context, java.security.cert.CertificateFactory.getInstance("X.509", "SUN"))
        assertTrue("the bundled roots must be wired in on API 24",
            Tls.bundledTrustInstalled)
        // The client handed to every HTTP surface carries the bundled
        // trust manager, not the system one.
        val factory = java.security.cert.CertificateFactory.getInstance("X.509")
        val certs = factory.generateCertificates(
            context.assets.open(Tls.ROOTS_ASSET)).toList()
        val expected = Tls.buildTrustManager(certs)
        val client = Tls.newClient()
        assertTrue(client.x509TrustManager != null)
        assertEquals(
            expected.acceptedIssuers.toSet(),
            client.x509TrustManager!!.acceptedIssuers.toSet()
        )
    }
}
