package com.connor.notes.net

import android.content.Context
import android.os.Build
import android.util.Log
import okhttp3.OkHttpClient
import org.conscrypt.Conscrypt
import java.security.KeyStore
import java.security.Security
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * TLS setup for the old-Android floor (API 24 / Android 7.0 through
 * API 28): the platform TLS stack there cannot negotiate the key
 * exchange and signature algorithms current server certificates are
 * issued with (handshakes fail before HTTP, even against a valid
 * certificate), and its built-in root store predates several current
 * certificate authorities. On those levels both halves are replaced
 * in-process:
 *
 *  1. The bundled Conscrypt provider is inserted as the highest-priority
 *     security provider at app start, so every TLS connection in the
 *     process (sync longpoll, attachment upload, send to agent, link
 *     probes, image loads) negotiates modern TLS. Application.onCreate
 *     runs before any network code in every process, including the
 *     background sync worker's process starts.
 *  2. Certificate trust anchors come from the bundled Mozilla root set
 *     (assets/tls/mozilla-roots.pem; refreshed by
 *     scripts/refresh-mozilla-roots.sh), not from the Android-level
 *     root store.
 *
 * On API 29 and above the platform TLS stack and root store are kept
 * exactly as they are: [init] does nothing there, and this object's
 * helpers pass builders and clients through untouched. A modern Android
 * level is unaffected beyond APK size.
 *
 * Nothing here relaxes validation: the trust manager trusts exactly the
 * bundled roots, and hostname verification stays at the defaults
 * (OkHttp's strict verifier; the platform's for its own stack). If a
 * half fails to install on an old level (Conscrypt native lib missing
 * for this ABI, a damaged asset), [init] logs it and startup continues
 * with the platform stack: connections fail at handshake with the
 * platform's own errors instead of crashing the app.
 */
object Tls {
    private const val TAG = "Tls"

    /** First Android level whose platform TLS stack and root store need
     *  no bundled replacement. */
    private const val PLATFORM_TLS_MIN_SDK = 29

    /** The provider Conscrypt registers under. */
    private const val PROVIDER_NAME = "Conscrypt"

    /** The bundled root store asset, under assets/. */
    const val ROOTS_ASSET = "tls/mozilla-roots.pem"

    /** A short reason the setup is incomplete, for logcat and the local
     *  diagnostics record; null when both halves installed. */
    @Volatile
    var setupProblem: String? = null
        private set

    /** sslSocketFactory + trust manager built once per process from the
     *  bundled roots; null when they could not be built, or by design on
     *  API 29+ (platform stack). */
    @Volatile
    private var bundledTrust: Pair<SSLSocketFactory, X509TrustManager>? = null

    /** Whether the bundled roots are wired in (API 24-28 with a usable
     *  setup). Internal for tests. */
    internal val bundledTrustInstalled: Boolean
        get() = bundledTrust != null

    /** Install the provider and build trust from the bundled roots on
     *  the levels that need them. Called once from Application.onCreate,
     *  before any network code can run. Idempotent and failure-safe. On
     *  API 29+ this is a deliberate no-op: the platform stack and root
     *  store stay in use, unchanged. */
    fun init(context: Context) {
        init(context, CertificateFactory.getInstance("X.509"))
    }

    /** The seam behind [init]. The factory is a parameter because JVM
     *  test environments can register their own X.509 providers; tests
     *  pin the SUN factory so result cannot depend on what ran earlier
     *  in the same JVM. */
    internal fun init(context: Context, certFactory: CertificateFactory) {
        if (Build.VERSION.SDK_INT >= PLATFORM_TLS_MIN_SDK) {
            Log.i(TAG, "Android ${Build.VERSION.SDK_INT}: the platform TLS stack stays in use, unchanged")
            return
        }
        // Captured before the provider goes in: a fallback engine if the
        // inserted provider registers but proves unusable (its native
        // library missing for this ABI).
        val platformEngine = SSLContext.getDefault()
        if (!installProvider()) {
            setupProblem = "tls_provider_unavailable"
            Log.w(TAG, "TLS provider unavailable; the platform TLS stack stays in use")
        }
        try {
            val certs = context.assets.open(ROOTS_ASSET).use { input ->
                certFactory.generateCertificates(input).toList()
            }
            require(certs.isNotEmpty()) { "no certificates in $ROOTS_ASSET" }
            val trustManager = buildTrustManager(certs)
            val engine = try {
                SSLContext.getInstance("TLS")
            } catch (t: Throwable) {
                Log.w(TAG, "The inserted TLS provider is unusable; the socket factory falls back to the platform engine", t)
                platformEngine
            }
            engine.init(null, arrayOf(trustManager), null)
            bundledTrust = engine.socketFactory to trustManager
        } catch (t: Throwable) {
            setupProblem = setupProblem ?: "tls_roots_unavailable"
            Log.w(TAG, "Bundled root store unusable; platform trust stays in use", t)
        }
    }

    /** Wire the bundled trust into an OkHttp client builder. A builder
     *  whose sslSocketFactory is set here keeps OkHttp's default strict
     *  hostname verifier. On API 29+ (and when the bundled trust could
     *  not be built on an old level) the builder is returned untouched:
     *  platform defaults. */
    fun apply(builder: OkHttpClient.Builder): OkHttpClient.Builder {
        bundledTrust?.let { (factory, trustManager) ->
            builder.sslSocketFactory(factory, trustManager)
        }
        return builder
    }

    /** A plain OkHttp client with the bundled trust wired in where that
     *  applies; identical to the platform default elsewhere. */
    fun newClient(): OkHttpClient = apply(OkHttpClient.Builder()).build()

    /** Insert Conscrypt at the highest priority so SSLContext lookups
     *  resolve to it. Guarded: any failure (missing native library for
     *  this ABI, an environment without Conscrypt) leaves the platform
     *  stack in place rather than crashing startup. Internal for tests. */
    internal fun installProvider(): Boolean = try {
        if (Security.getProvider(PROVIDER_NAME) != null) true
        else Security.insertProviderAt(Conscrypt.newProvider(), 1) > 0
    } catch (t: Throwable) {
        Log.w(TAG, "Could not insert the TLS provider", t)
        false
    }

    /** A trust manager anchored exactly on [certificates] (the bundled
     *  root set). Internal for tests. */
    internal fun buildTrustManager(certificates: List<Certificate>): X509TrustManager {
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            certificates.forEachIndexed { i, cert -> setCertificateEntry("root-$i", cert) }
        }
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(store)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().first()
    }
}
