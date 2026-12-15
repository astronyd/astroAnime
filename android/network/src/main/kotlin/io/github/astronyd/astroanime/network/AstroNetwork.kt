package io.github.astronyd.astroanime.network

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import io.github.astronyd.astroanime.core.CreatorBranding
import io.github.astronyd.astroanime.core.NetworkFeature
import io.github.astronyd.astroanime.core.PrivacyBlockedException
import io.github.astronyd.astroanime.core.PrivacyGate
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

data class PrivacyTag(
    val feature: NetworkFeature,
    val providerId: String? = null,
)

/**
 * Enforces astroAnime's offline mode, default-deny cleartext policy, credential transport safety,
 * and strict redirect validation (blocks HTTPS->HTTP downgrades & strips auth headers cross-host).
 */
class PrivacyNetworkInterceptor(private val gate: PrivacyGate) : Interceptor {
    companion object {
        private const val MAX_REDIRECTS = 5
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        var req = sanitizeInitialRequest(chain.request())
        val tag = req.tag(PrivacyTag::class.java) ?: PrivacyTag(NetworkFeature.STREAMING, null)

        for (hop in 0..MAX_REDIRECTS) {
            validateRequest(req, tag)
            val response = chain.proceed(req)
            if (response.code !in listOf(301, 302, 303, 307, 308)) {
                return response
            }
            val location = response.header("Location")
            if (location.isNullOrBlank()) {
                return response
            }
            val nextUrl = req.url.resolve(location)
                ?: return response.also { it.close() }.let {
                    throw IOException("Blocked malformed redirect location")
                }

            val wasHttps = req.url.isHttps
            val isNextHttp = !nextUrl.isHttps
            if (wasHttps && isNextHttp) {
                response.close()
                throw IOException("Blocked insecure HTTPS to HTTP redirect")
            }

            response.close()
            val crossHost = !nextUrl.host.equals(req.url.host, ignoreCase = true) ||
                nextUrl.scheme != req.url.scheme ||
                nextUrl.port != req.url.port

            val builder = req.newBuilder().url(nextUrl)
            if (crossHost) {
                for (headerName in req.headers.names()) {
                    if (PrivacyGate.isCredentialHeader(headerName)) {
                        builder.removeHeader(headerName)
                    }
                }
            }
            if (response.code in listOf(301, 302, 303) && req.method == "POST") {
                builder.method("GET", null)
            }
            req = builder.build()
        }
        throw IOException("Too many redirects (>$MAX_REDIRECTS)")
    }

    private fun sanitizeInitialRequest(req: Request): Request =
        req.newBuilder()
            .header("User-Agent", "${CreatorBranding.APP_NAME}/${CreatorBranding.APP_VERSION}")
            .build()

    private fun validateRequest(req: Request, tag: PrivacyTag) {
        try {
            gate.check(tag.feature, tag.providerId, req.url.toString())
        } catch (e: PrivacyBlockedException) {
            throw IOException(e.message ?: "Blocked by astroAnime Privacy Policy", e)
        }
        val hasSensitiveHeader = req.headers.names().any { PrivacyGate.isCredentialHeader(it) }
        if (hasSensitiveHeader && !req.url.isHttps && !PrivacyGate.isAllowedLocalCleartextHost(req.url.host)) {
            throw IOException("Blocked sending sensitive credentials over insecure HTTP to ${req.url.host}")
        }
    }
}

object AstroHttpClientFactory {
    fun create(gate: PrivacyGate): OkHttpClient {
        val dispatcher = Dispatcher().apply {
            maxRequests = 32
            maxRequestsPerHost = 10
        }
        val pool = ConnectionPool(12, 5, TimeUnit.MINUTES)
        return OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(pool)
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(PrivacyNetworkInterceptor(gate))
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(9, TimeUnit.SECONDS)
            .writeTimeout(9, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}

/**
 * Stores optional self-hosted Jellyfin tokens encrypted with Android Keystore.
 * Never persists credentials in plaintext preferences or logs.
 */
class SecureCredentialStore(context: Context) {
    private val prefs by lazy {
        val masterKey = MasterKey.Builder(context.applicationContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context.applicationContext,
            "astroanime_secure_credentials",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    fun saveJellyfinToken(token: String) {
        prefs.edit().putString("jellyfin_token", token).apply()
    }

    fun loadJellyfinToken(): String? = prefs.getString("jellyfin_token", null)

    fun clearJellyfinToken() {
        prefs.edit().remove("jellyfin_token").apply()
    }
}
