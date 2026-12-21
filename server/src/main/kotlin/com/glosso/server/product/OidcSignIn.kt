package com.glosso.server.product

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.jwk.source.JWKSourceBuilder
import com.nimbusds.jose.proc.JWSVerificationKeySelector
import com.nimbusds.jose.proc.SecurityContext
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier
import com.nimbusds.jwt.proc.DefaultJWTProcessor
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * One OpenID Connect provider the learner can sign in with in the browser.
 * [id] is what `glosso.linked_accounts.provider` stores (`google` is the same
 * account as the Android account picker's); [issuer] is where
 * `/.well-known/openid-configuration` is read from.
 */
@Serializable
data class OidcProviderConfig(
    val id: String,
    val name: String,
    val issuer: String,
    val clientId: String,
    val clientSecret: String = "",
    /** Only the identity: no email, no profile, unless a provider refuses a bare `openid`. */
    val scope: String = "openid",
)

/** What a provider proved: who, at which provider. Nothing else is read from the ID token. */
data class ExternalIdentity(val provider: String, val subject: String)

/**
 * Sign-in with any OpenID Connect provider, done in the system browser (RFC 8252)
 * so the app needs no provider library: the F-Droid build, iOS and the web get
 * the same sign-in as Google Play.
 *
 * The server is the provider's client (authorization code flow with PKCE and a
 * nonce). The app proves it started the flow with a PKCE pair of its own:
 * [start] takes its challenge, the browser comes back to the app with a
 * one-time code, and [finish] only answers the device that holds the verifier.
 * A link sent to someone else therefore signs nobody in.
 */
class OidcSignIn(
    configs: List<OidcProviderConfig>,
    /** `https://api.example.com`: providers redirect to `<publicUrl>/v1/auth/oidc/<id>/callback`. */
    private val publicUrl: String,
    /** Whether the browser may be sent back to this address with the one-time code. */
    private val allowedReturn: (String) -> Boolean,
    private val clock: () -> Instant = Instant::now,
) {
    private val configs = configs.associateBy { it.id }
    private val http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build()
    private val metadata = ConcurrentHashMap<String, Metadata>()
    private val random = SecureRandom()

    // shortcut: flows in progress live in this process, so a restart or a second instance loses them and the learner taps again; move to PostgreSQL when the server runs more than one instance.
    private val started = ConcurrentHashMap<String, Started>()
    private val proven = ConcurrentHashMap<String, Proven>()

    /** Provider ids and the names the app puts on the buttons, in configuration order. */
    val providers: List<Pair<String, String>> = configs.map { it.id to it.name }

    /** The provider page to open in the browser, or null when the provider or the return address is not ours. */
    fun start(providerId: String, deviceId: String, challenge: String, returnTo: String): String? {
        val config = configs[providerId] ?: return null
        if (!allowedReturn(returnTo) || !CHALLENGE.matches(challenge)) return null
        purge()
        if (started.size >= MAX_FLOWS) return null
        val meta = metadata(config)
        val state = token()
        val flow = Started(providerId, deviceId, challenge, returnTo, nonce = token(), verifier = token(), expires = clock().plus(FLOW_TTL))
        started[state] = flow
        return meta.authorizationEndpoint + "?" + form(
            "response_type" to "code",
            "client_id" to config.clientId,
            "redirect_uri" to redirectUri(providerId),
            "scope" to config.scope,
            "state" to state,
            "nonce" to flow.nonce,
            "code_challenge" to s256(flow.verifier),
            "code_challenge_method" to "S256",
        )
    }

    /**
     * The provider sent the browser back. Exchanges the code, checks the ID
     * token and answers where to send the browser next: the app's return
     * address with a one-time code, or with `error=1`. Null when the state is
     * not one of ours, so there is nowhere safe to send anyone.
     */
    fun callback(providerId: String, state: String, code: String?): String? {
        val flow = started.remove(state)?.takeIf { it.provider == providerId && it.expires.isAfter(clock()) } ?: return null
        val subject = code?.let { runCatching { subjectOf(flow, it) }.getOrNull() }
            ?: return withQuery(flow.returnTo, "error" to "1")
        val once = token()
        proven[once] = Proven(ExternalIdentity(providerId, subject), flow.deviceId, flow.challenge, clock().plus(FLOW_TTL))
        return withQuery(flow.returnTo, "code" to once)
    }

    /** The identity behind a one-time code, only for the device that started the flow and holds its verifier. */
    fun finish(code: String, verifier: String, deviceId: String): ExternalIdentity? {
        val done = proven.remove(code)?.takeIf { it.expires.isAfter(clock()) } ?: return null
        val matches = MessageDigest.isEqual(s256(verifier).toByteArray(), done.challenge.toByteArray())
        return done.identity.takeIf { matches && done.deviceId == deviceId }
    }

    fun redirectUri(providerId: String): String = "${publicUrl.trimEnd('/')}/v1/auth/oidc/$providerId/callback"

    private fun subjectOf(flow: Started, code: String): String? {
        val config = configs.getValue(flow.provider)
        val meta = metadata(config)
        val request = HttpRequest.newBuilder(URI(meta.tokenEndpoint))
            .timeout(TIMEOUT)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("Accept", "application/json")
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    form(
                        "grant_type" to "authorization_code",
                        "code" to code,
                        "redirect_uri" to redirectUri(flow.provider),
                        "client_id" to config.clientId,
                        "client_secret" to config.clientSecret,
                        "code_verifier" to flow.verifier,
                    ),
                ),
            )
            .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() != 200) return null
        // The access token in the same answer is never read: only the identity is wanted.
        val idToken = JSON.parseToJsonElement(response.body()).jsonObject["id_token"]?.jsonPrimitive?.content ?: return null
        val claims: JWTClaimsSet = meta.processor.process(idToken, null)
        if (claims.getStringClaim("nonce") != flow.nonce) return null
        return claims.subject?.takeIf { it.isNotBlank() && it.length <= MAX_SUBJECT }
    }

    private fun metadata(config: OidcProviderConfig): Metadata = metadata.computeIfAbsent(config.id) {
        val url = config.issuer.trimEnd('/') + "/.well-known/openid-configuration"
        val response = http.send(HttpRequest.newBuilder(URI(url)).timeout(TIMEOUT).build(), HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() == 200) { "no OpenID configuration at $url" }
        val doc = JSON.parseToJsonElement(response.body()).jsonObject
        fun field(name: String) = checkNotNull(doc[name]?.jsonPrimitive?.content) { "$url has no $name" }
        val processor = DefaultJWTProcessor<SecurityContext>().apply {
            jwsKeySelector = JWSVerificationKeySelector(
                setOf(JWSAlgorithm.RS256, JWSAlgorithm.ES256),
                JWKSourceBuilder.create<SecurityContext>(URI(field("jwks_uri")).toURL()).retrying(true).build(),
            )
            // The issuer is the one the document names: Microsoft's differs from where it is read.
            jwtClaimsSetVerifier = DefaultJWTClaimsVerifier(
                config.clientId,
                JWTClaimsSet.Builder().issuer(field("issuer")).build(),
                setOf("sub", "iss", "exp", "iat"),
            )
        }
        Metadata(field("authorization_endpoint"), field("token_endpoint"), processor)
    }

    private fun purge() {
        val now = clock()
        started.values.removeIf { !it.expires.isAfter(now) }
        proven.values.removeIf { !it.expires.isAfter(now) }
    }

    private fun token(): String = ByteArray(32).also(random::nextBytes).let(URL64::encodeToString)

    private class Metadata(val authorizationEndpoint: String, val tokenEndpoint: String, val processor: DefaultJWTProcessor<SecurityContext>)

    private class Started(
        val provider: String,
        val deviceId: String,
        val challenge: String,
        val returnTo: String,
        val nonce: String,
        val verifier: String,
        val expires: Instant,
    )

    private class Proven(val identity: ExternalIdentity, val deviceId: String, val challenge: String, val expires: Instant)

    companion object {
        /** A JSON array of [OidcProviderConfig]; see docs/GOOGLE-SIGNIN.md. */
        const val ENV = "GLOSSO_OIDC_PROVIDERS"
        const val PUBLIC_URL_ENV = "GLOSSO_PUBLIC_URL"

        /** Where the Android and iOS apps take the browser's return (the application id as a private-use scheme, RFC 8252 7.1). */
        const val RETURNS_ENV = "GLOSSO_SIGNIN_RETURNS"
        const val APP_RETURN = "me.shirobyte42.glosso:/signin"

        /** Time to sign in at the provider, and then to come back to the app. */
        val FLOW_TTL: Duration = Duration.ofMinutes(10)
        private val TIMEOUT: Duration = Duration.ofSeconds(10)
        private const val MAX_FLOWS = 10_000
        private const val MAX_SUBJECT = 255

        /** A base64url SHA-256, as RFC 7636 writes an S256 challenge. */
        private val CHALLENGE = Regex("[A-Za-z0-9_-]{43}")
        private val URL64 = Base64.getUrlEncoder().withoutPadding()
        private val JSON = Json { ignoreUnknownKeys = true }

        fun s256(verifier: String): String =
            URL64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

        private fun form(vararg fields: Pair<String, String>): String =
            fields.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }

        private fun withQuery(url: String, field: Pair<String, String>): String =
            url + (if ('?' in url) "&" else "?") + form(field)

        /**
         * The providers of the environment, or null when none is configured (the
         * app then offers no browser sign-in). The return addresses are the
         * app's own scheme, any listed in [RETURNS_ENV], and pages of the web
         * app's origins ([webOrigins], the CORS allowlist).
         */
        fun fromEnv(webOrigins: List<Pair<String, String>>, env: Map<String, String> = System.getenv()): OidcSignIn? {
            val raw = env[ENV]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val publicUrl = requireNotNull(env[PUBLIC_URL_ENV]?.trim()?.takeIf { it.isNotEmpty() }) { "$ENV needs $PUBLIC_URL_ENV" }
            val configs = JSON.decodeFromString<List<OidcProviderConfig>>(raw)
            require(configs.all { PROVIDER_ID.matches(it.id) }) { "$ENV: a provider id is lowercase letters, digits and dashes" }
            val apps = env[RETURNS_ENV].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet() + APP_RETURN
            return OidcSignIn(configs, publicUrl, { returnTo -> returnTo in apps || isPageOf(returnTo, webOrigins) })
        }

        private val PROVIDER_ID = Regex("[a-z0-9-]{1,32}")

        /** True when [url] is a page, with no query or fragment of its own, of one of [origins] (host to scheme). */
        fun isPageOf(url: String, origins: List<Pair<String, String>>): Boolean {
            val uri = runCatching { URI(url) }.getOrNull() ?: return false
            if (uri.rawQuery != null || uri.rawFragment != null || uri.rawUserInfo != null) return false
            return origins.any { (host, scheme) -> uri.scheme == scheme && uri.rawAuthority == host }
        }
    }
}
