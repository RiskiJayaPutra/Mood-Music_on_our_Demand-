package com.mood.backend.security

import com.mood.backend.model.ApiException
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.math.BigInteger
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.time.Duration
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference

/**
 * Constant-time comparison for the shared Cloudflare Edge -> Cloud Run origin secret.
 */
fun verifyEdgeSecret(expectedSecret: String?, providedSecret: String?): Boolean {
    if (expectedSecret.isNullOrBlank() || providedSecret.isNullOrBlank()) return false
    val expectedBytes = expectedSecret.toByteArray(StandardCharsets.UTF_8)
    val providedBytes = providedSecret.toByteArray(StandardCharsets.UTF_8)
    return MessageDigest.isEqual(expectedBytes, providedBytes)
}

data class AuthenticatedUser(
    val uid: String,
    val appCheckVerified: Boolean = false,
    val authSource: String = "bearer"
)

interface RequestAuthVerifier {
    fun verify(
        authHeader: String?,
        edgeUserIdHeader: String?,
        edgeSecretHeader: String?,
        appCheckVerifiedHeader: String?
    ): AuthenticatedUser?
}

interface RsaPublicKeyProvider {
    fun getKey(kid: String): RSAPublicKey?
}

/**
 * Fetches Firebase Secure Token JWKS public RSA keys with in-memory TTL caching,
 * single-flight refresh locking, bounded 64 KB response reads, and a 30s cooldown
 * preventing unknown-`kid` amplification DoS.
 */
class FirebaseJwksKeyProvider(
    private val jwksUrl: String =
        "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com",
    private val ttlMs: Long = 10 * 60 * 1000L,
    private val minRefreshIntervalMs: Long = MIN_REFRESH_INTERVAL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build(),
    private val rawJwksFetcher: (() -> String?)? = null
) : RsaPublicKeyProvider {

    private data class CachedKeys(
        val keys: Map<String, RSAPublicKey>,
        val expiresAtMs: Long
    )

    private val refreshLock = Any()

    @Volatile
    private var lastRefreshAttemptMs: Long = Long.MIN_VALUE

    private val cache = AtomicReference<CachedKeys?>(null)
    private val json = Json { ignoreUnknownKeys = true }

    override fun getKey(kid: String): RSAPublicKey? {
        val now = clock()
        val existing = cache.get()
        if (existing != null && existing.expiresAtMs > now) {
            existing.keys[kid]?.let { return it }
            val lastAttempt = lastRefreshAttemptMs
            if (lastAttempt != Long.MIN_VALUE && (now - lastAttempt) < minRefreshIntervalMs) {
                return null
            }
        }

        synchronized(refreshLock) {
            val lockedNow = clock()
            val current = cache.get()
            if (current != null && current.expiresAtMs > lockedNow) {
                current.keys[kid]?.let { return it }
            }
            val lastAttempt = lastRefreshAttemptMs
            if (lastAttempt != Long.MIN_VALUE && (lockedNow - lastAttempt) < minRefreshIntervalMs) {
                return current?.takeIf { it.expiresAtMs > lockedNow }?.keys?.get(kid)
            }
            lastRefreshAttemptMs = lockedNow
            val refreshed = refreshKeys(lockedNow)
            return refreshed[kid]
        }
    }

    private fun refreshKeys(nowMs: Long): Map<String, RSAPublicKey> {
        return try {
            val rawJson = if (rawJwksFetcher != null) {
                val fetched = rawJwksFetcher.invoke() ?: return cache.get()?.keys ?: emptyMap()
                if (fetched.toByteArray(StandardCharsets.UTF_8).size > MAX_JWKS_BODY_BYTES) {
                    return cache.get()?.keys ?: emptyMap()
                }
                fetched
            } else {
                val request = HttpRequest.newBuilder()
                    .uri(URI.create(jwksUrl))
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build()
                val response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
                response.body().use { input ->
                    if (response.statusCode() !in 200..299) {
                        return cache.get()?.keys ?: emptyMap()
                    }
                    val contentLength = response.headers().firstValueAsLong("Content-Length")
                    if (contentLength.isPresent && contentLength.asLong > MAX_JWKS_BODY_BYTES) {
                        return cache.get()?.keys ?: emptyMap()
                    }
                    readBoundedUtf8(input, MAX_JWKS_BODY_BYTES) ?: return cache.get()?.keys ?: emptyMap()
                }
            }
            val parsed = parseJwks(rawJson)
            cache.set(CachedKeys(parsed, nowMs + ttlMs))
            parsed
        } catch (_: Exception) {
            cache.get()?.keys ?: emptyMap()
        }
    }

    internal fun parseJwks(rawJson: String): Map<String, RSAPublicKey> {
        val root = json.parseToJsonElement(rawJson).jsonObject
        val keysArray = root["keys"]?.jsonArray ?: return emptyMap()
        val keyFactory = KeyFactory.getInstance("RSA")
        val decoder = Base64.getUrlDecoder()
        val result = LinkedHashMap<String, RSAPublicKey>()

        for (item in keysArray) {
            val obj = item.jsonObject
            val kid = obj["kid"]?.jsonPrimitive?.contentOrNull ?: continue
            val kty = obj["kty"]?.jsonPrimitive?.contentOrNull ?: continue
            val nStr = obj["n"]?.jsonPrimitive?.contentOrNull ?: continue
            val eStr = obj["e"]?.jsonPrimitive?.contentOrNull ?: continue
            if (kty != "RSA") continue

            val modulus = BigInteger(1, decoder.decode(nStr))
            val exponent = BigInteger(1, decoder.decode(eStr))
            val key = keyFactory.generatePublic(RSAPublicKeySpec(modulus, exponent)) as RSAPublicKey
            result[kid] = key
        }
        return result
    }

    companion object {
        const val MIN_REFRESH_INTERVAL_MS: Long = 30_000L
        const val MAX_JWKS_BODY_BYTES: Int = 64 * 1024

        internal fun readBoundedUtf8(input: InputStream, maxBytes: Int): String? {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                total += read
                if (total > maxBytes) {
                    return null
                }
                out.write(buffer, 0, read)
            }
            return out.toString(StandardCharsets.UTF_8)
        }
    }
}

/**
 * Verifies authentication from either:
 * 1) Trusted Cloudflare Edge Worker hop (constant-time EDGE_SHARED_SECRET check + X-Mood-User-Id), OR
 * 2) Direct RS256 Firebase ID Token in `Authorization: Bearer <jwt>`.
 *
 * `staticBearerTokens` is strictly empty in production and reserved for deterministic unit tests.
 */
class MoodRequestAuthVerifier(
    private val firebaseProjectId: String,
    private val edgeSharedSecret: String? = null,
    private val rsaKeyProvider: RsaPublicKeyProvider = FirebaseJwksKeyProvider(),
    private val staticBearerTokens: Map<String, String> = emptyMap(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val requireEdgeSecret: Boolean = false
) : RequestAuthVerifier {

    private val json = Json { ignoreUnknownKeys = true }
    private val urlDecoder = Base64.getUrlDecoder()

    override fun verify(
        authHeader: String?,
        edgeUserIdHeader: String?,
        edgeSecretHeader: String?,
        appCheckVerifiedHeader: String?
    ): AuthenticatedUser? {
        val edgeSecretValid = verifyEdgeSecret(edgeSharedSecret, edgeSecretHeader)

        if (requireEdgeSecret && !edgeSecretValid) {
            return null
        }

        // 1. Trusted Cloudflare Edge Worker hop (constant-time secret verification)
        if (edgeSecretValid) {
            val edgeUid = edgeUserIdHeader?.trim()
            if (!edgeUid.isNullOrEmpty() && edgeUid.length <= 128) {
                return AuthenticatedUser(
                    uid = edgeUid,
                    appCheckVerified = appCheckVerifiedHeader.equals("true", ignoreCase = true),
                    authSource = "cloudflare-edge"
                )
            }
        }

        // 2. Direct Bearer token verification
        if (authHeader.isNullOrBlank() || !authHeader.startsWith("Bearer ", ignoreCase = false)) {
            return null
        }
        val token = authHeader.removePrefix("Bearer ").trim()
        if (token.isEmpty()) return null

        // Optional static test tokens (empty in production)
        staticBearerTokens[token]?.let { uid ->
            return AuthenticatedUser(uid = uid, appCheckVerified = true, authSource = "test-bearer")
        }

        return verifyRs256Jwt(token)
    }

    private fun verifyRs256Jwt(token: String): AuthenticatedUser? {
        val parts = token.split('.')
        if (parts.size != 3) return null

        val headerObj: JsonObject
        val payloadObj: JsonObject
        try {
            val headerJson = String(urlDecoder.decode(parts[0]), StandardCharsets.UTF_8)
            val payloadJson = String(urlDecoder.decode(parts[1]), StandardCharsets.UTF_8)
            headerObj = json.parseToJsonElement(headerJson).jsonObject
            payloadObj = json.parseToJsonElement(payloadJson).jsonObject
        } catch (_: Exception) {
            return null
        }

        val alg = headerObj["alg"]?.jsonPrimitive?.contentOrNull
        val kid = headerObj["kid"]?.jsonPrimitive?.contentOrNull
        if (alg != "RS256" || kid.isNullOrBlank()) return null

        val nowSec = clock() / 1000L
        val exp = payloadObj["exp"]?.jsonPrimitive?.longOrNull ?: return null
        val iat = payloadObj["iat"]?.jsonPrimitive?.longOrNull ?: return null
        val iss = payloadObj["iss"]?.jsonPrimitive?.contentOrNull ?: return null
        val sub = payloadObj["sub"]?.jsonPrimitive?.contentOrNull?.trim() ?: return null

        if (sub.isEmpty() || exp <= nowSec - 30L || iat > nowSec + 60L) return null
        if (iss != "https://securetoken.google.com/$firebaseProjectId") return null

        val audElement = payloadObj["aud"] ?: return null
        val audValid = when (audElement) {
            is JsonPrimitive -> audElement.contentOrNull == firebaseProjectId
            is JsonArray -> audElement.any { it.jsonPrimitive.contentOrNull == firebaseProjectId }
            else -> false
        }
        if (!audValid) return null

        val publicKey = rsaKeyProvider.getKey(kid) ?: return null
        return try {
            val verifier = Signature.getInstance("SHA256withRSA")
            verifier.initVerify(publicKey)
            verifier.update("${parts[0]}.${parts[1]}".toByteArray(StandardCharsets.US_ASCII))
            val sigBytes = urlDecoder.decode(parts[2])
            if (verifier.verify(sigBytes)) {
                AuthenticatedUser(uid = sub, appCheckVerified = false, authSource = "firebase-jwt")
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }
}

suspend fun ApplicationCall.requireAuthenticatedUser(verifier: RequestAuthVerifier): AuthenticatedUser {
    val authHeader = request.header("Authorization")
    val edgeUserIdHeader = request.header("X-Mood-User-Id")
    val edgeSecretHeader = request.header("X-Mood-Edge-Secret")
    val appCheckVerifiedHeader = request.header("X-Mood-App-Check-Verified")
    return withContext(Dispatchers.IO) {
        verifier.verify(
            authHeader = authHeader,
            edgeUserIdHeader = edgeUserIdHeader,
            edgeSecretHeader = edgeSecretHeader,
            appCheckVerifiedHeader = appCheckVerifiedHeader
        )
    } ?: throw ApiException(
        statusCode = 401,
        code = "UNAUTHORIZED",
        message = "Authentication required"
    )
}
