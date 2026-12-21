package com.glosso.server.product

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Date
import java.util.concurrent.ConcurrentHashMap

/**
 * A local OpenID Connect provider: discovery, an authorization endpoint that
 * signs in whoever the `as` parameter names (the test is the person at the
 * login page), a token endpoint that checks PKCE and the client secret, and
 * its keys. It stands in for Google, Apple or any other real provider.
 */
class FakeOidcProvider(val clientId: String = "glosso-test", val clientSecret: String = "s3cret") : AutoCloseable {
    private val key = RSAKeyGenerator(2048).keyID("fake").generate()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val codes = ConcurrentHashMap<String, Map<String, String>>()
    val issuer: String get() = "http://127.0.0.1:${server.address.port}"

    /** Set to hand out ID tokens for another audience, as a provider confused about its client would. */
    var audience: String = clientId

    init {
        server.createContext("/.well-known/openid-configuration") { exchange ->
            exchange.answer(
                200,
                """{"issuer":"$issuer","authorization_endpoint":"$issuer/authorize","token_endpoint":"$issuer/token","jwks_uri":"$issuer/keys"}""",
            )
        }
        server.createContext("/keys") { it.answer(200, JWKSet(key.toPublicJWK()).toString()) }
        server.createContext("/authorize") { exchange ->
            val query = parse(exchange.requestURI.rawQuery)
            val code = "code-${codes.size}-${System.nanoTime()}"
            codes[code] = query
            exchange.responseHeaders.add(
                "Location",
                "${query.getValue("redirect_uri")}?code=$code&state=${URLEncoder.encode(query.getValue("state"), Charsets.UTF_8)}",
            )
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/token") { exchange ->
            val form = parse(exchange.requestBody.readBytes().decodeToString())
            val request = codes.remove(form["code"])
            val pkce = request?.get("code_challenge") == OidcSignIn.s256(form["code_verifier"].orEmpty())
            if (request == null || !pkce || form["client_secret"] != clientSecret || form["redirect_uri"] != request["redirect_uri"]) {
                return@createContext exchange.answer(400, """{"error":"invalid_grant"}""")
            }
            val claims = JWTClaimsSet.Builder()
                .issuer(issuer).audience(audience).subject(request.getValue("as"))
                .issueTime(Date()).expirationTime(Date(System.currentTimeMillis() + 600_000))
                .claim("nonce", request["nonce"]).claim("email", "learner@example.com")
                .build()
            val token = SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.keyID).build(), claims).apply { sign(RSASSASigner(key)) }
            exchange.answer(200, """{"access_token":"unused","token_type":"Bearer","id_token":"${token.serialize()}"}""")
        }
        server.start()
    }

    fun config(id: String = "fake", name: String = "Fake ID") = OidcProviderConfig(id, name, issuer, clientId, clientSecret)

    override fun close() = server.stop(0)

    private fun parse(query: String?): Map<String, String> = query.orEmpty().split('&').filter { '=' in it }.associate {
        URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
    }

    private fun HttpExchange.answer(status: Int, json: String) {
        val bytes = json.toByteArray()
        responseHeaders.add("Content-Type", "application/json")
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }
}
