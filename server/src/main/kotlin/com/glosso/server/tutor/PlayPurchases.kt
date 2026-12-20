package com.glosso.server.tutor

import com.glosso.server.tts.HttpTransport
import com.glosso.server.tts.JdkHttpTransport
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Duration
import java.util.Base64
import java.util.Date

/** `POST /v1/tutor/patron/play`: a patron pass bought through Google Play. */
@Serializable
data class PlayRedeemRequest(val productId: String, val purchaseToken: String)

/** The patron code to send as `X-Tutor-Patron`, and its last day (ISO date, UTC). */
@Serializable
data class PlayRedeemResponse(val code: String, val lastDay: String)

/** A one-time product purchase as Google reports it. */
data class PlayPurchase(val purchasedAtMillis: Long, val state: Int) {
    companion object {
        const val PURCHASED = 0
        const val CANCELED = 1
        const val PENDING = 2
    }
}

/** Asks the store about a purchase, so tests need no Google. Null when the store does not know it; throws when it cannot be asked. */
fun interface PlayVerifier {
    fun purchase(productId: String, token: String): PlayPurchase?
}

/**
 * `purchases.products.get` of the Google Play Developer API, as a service account
 * ([clientEmail], [privateKey]) that has the financial-data and orders permissions in
 * the Play Console. The access token is kept until shortly before it ends.
 */
class GooglePlayVerifier(
    private val clientEmail: String,
    private val privateKey: PrivateKey,
    private val packageName: String,
    private val transport: HttpTransport = JdkHttpTransport(Duration.ofSeconds(10)),
    private val now: () -> Long = System::currentTimeMillis,
) : PlayVerifier {
    private var accessToken: String? = null
    private var accessTokenUntil = 0L

    @Synchronized
    private fun accessToken(): String {
        accessToken?.takeIf { now() < accessTokenUntil }?.let { return it }
        val claims = JWTClaimsSet.Builder()
            .issuer(clientEmail)
            .audience(TOKEN_URL)
            .claim("scope", "https://www.googleapis.com/auth/androidpublisher")
            .issueTime(Date(now()))
            .expirationTime(Date(now() + 3_600_000))
            .build()
        val assertion = SignedJWT(JWSHeader(JWSAlgorithm.RS256), claims).apply { sign(RSASSASigner(privateKey)) }.serialize()
        val response = transport.send(
            HttpTransport.Request(
                "POST",
                TOKEN_URL,
                mapOf("Content-Type" to "application/x-www-form-urlencoded"),
                "grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=$assertion".toByteArray(),
            ),
        )
        check(response.status == 200) { "Google token ${response.status}" }
        val answer = json.parseToJsonElement(response.bodyText()) as JsonObject
        val token = checkNotNull(answer.string("access_token")) { "Google token without access_token" }
        val seconds = (answer["expires_in"] as? JsonPrimitive)?.longOrNull ?: 3600
        accessToken = token
        accessTokenUntil = now() + (seconds - 60) * 1000
        return token
    }

    override fun purchase(productId: String, token: String): PlayPurchase? {
        fun enc(value: String) = URLEncoder.encode(value, Charsets.UTF_8)
        val response = transport.send(
            HttpTransport.Request(
                "GET",
                "$API/applications/${enc(packageName)}/purchases/products/${enc(productId)}/tokens/${enc(token)}",
                mapOf("Authorization" to "Bearer ${accessToken()}"),
            ),
        )
        // Google answers 400 or 404 (and 410 for a long-gone one) for a token it does not know.
        if (response.status in setOf(400, 404, 410)) return null
        check(response.status == 200) { "Google purchase ${response.status}" }
        val answer = json.parseToJsonElement(response.bodyText()) as JsonObject
        val at = (answer["purchaseTimeMillis"] as? JsonPrimitive)?.longOrNull ?: return null
        val state = (answer["purchaseState"] as? JsonPrimitive)?.intOrNull ?: return null
        return PlayPurchase(at, state)
    }

    companion object {
        private const val TOKEN_URL = "https://oauth2.googleapis.com/token"
        private const val API = "https://androidpublisher.googleapis.com/androidpublisher/v3"
        private val json = Json { ignoreUnknownKeys = true }

        /** The RSA key of a service account file's `private_key` (PKCS#8 PEM). */
        fun privateKey(pem: String): PrivateKey = KeyFactory.getInstance("RSA").generatePrivate(
            PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(pem.replace(Regex("-----[A-Z ]+-----"), ""))),
        )

        /**
         * From `GLOSSO_PLAY_VERIFY_SERVICE_ACCOUNT_JSON` (the service account file's content) and
         * `GLOSSO_PLAY_PACKAGE`; null when either is missing or unreadable, and then no pass can be redeemed.
         */
        fun fromEnv(env: (String) -> String?): GooglePlayVerifier? {
            val account = env("GLOSSO_PLAY_VERIFY_SERVICE_ACCOUNT_JSON")?.takeIf { it.isNotBlank() } ?: return null
            val packageName = env("GLOSSO_PLAY_PACKAGE")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return runCatching {
                val file = json.parseToJsonElement(account) as JsonObject
                GooglePlayVerifier(file.string("client_email")!!, privateKey(file.string("private_key")!!), packageName)
            }.getOrNull()
        }
    }
}
