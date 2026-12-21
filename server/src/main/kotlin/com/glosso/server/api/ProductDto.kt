package com.glosso.server.api

import kotlinx.serialization.Serializable

/**
 * The shape revision of `GET /v1/config`. Bumped only on a breaking change:
 * additive keys are safe because every client decodes with unknown keys ignored.
 */
const val PRODUCT_CONFIG_SCHEMA = 1

/**
 * `GET /v1/config`: flags and the client version policy. The server is the
 * authority; the app never writes any of it. See docs/PRODUCT-CONFIG-CONTRACT.md.
 */
@Serializable
data class ProductConfigResponse(
    val schema: Int = PRODUCT_CONFIG_SCHEMA,
    /** Legacy: app builds up to 2.6 lock content unless the phase reads as an open beta. */
    val mode: String = "BETA",
    /** Legacy: see [mode]. */
    val beta: LegacyBetaDto = LegacyBetaDto(),
    /** A missing flag is false on the client; new flags need no app release. */
    val flags: Map<String, Boolean>,
    val client: ClientConfigDto,
)

@Serializable
data class LegacyBetaDto(
    val active: Boolean = true,
)

@Serializable
data class ClientConfigDto(
    val minimumSupportedVersion: Int,
    val recommendedVersion: Int,
    val forceUpdate: Boolean,
)

/** `GET /v1/me`: the server-computed identity snapshot for one device. */
@Serializable
data class MeResponse(
    /**
     * The external accounts (providers, e.g. `google`) this account is linked
     * to. A device whose account moved elsewhere gets a fresh anonymous user
     * with none, so the app forgets any local "linked to" state.
     */
    val linkedAccounts: List<String> = emptyList(),
)

/**
 * `POST /v1/auth/google/nonce`: a short-lived nonce bound to this device, to be
 * passed to Credential Manager so Google signs it into the ID token.
 */
@Serializable
data class GoogleSignInNonceResponse(
    val nonce: String,
)

/**
 * `POST /v1/auth/google`: the Google ID token of the account the learner chose
 * on the device. Answered with the same snapshot as `GET /v1/me`.
 */
@Serializable
data class GoogleSignInRequest(
    val idToken: String,
)

/** A sign-in answer: the `GET /v1/me` snapshot, and the session this device keeps to sync as the account. */
@Serializable
data class SignInResponse(
    val linkedAccounts: List<String> = emptyList(),
    /** Sent as `Authorization: Bearer`; null when the server keeps no sessions. */
    val session: String? = null,
)

/** `GET /v1/auth/providers`: the sign-ins that open in the browser. */
@Serializable
data class SignInProvidersResponse(val providers: List<SignInProviderDto>)

@Serializable
data class SignInProviderDto(val id: String, val name: String)

/** `POST /v1/auth/oidc/{provider}/start`: the app's PKCE challenge and where the browser returns to it. */
@Serializable
data class OidcStartRequest(val challenge: String, val returnTo: String)

@Serializable
data class OidcStartResponse(val url: String)

/** `POST /v1/auth/oidc/finish`: the one-time code the browser came back with, and the verifier of the challenge. */
@Serializable
data class OidcFinishRequest(val code: String, val verifier: String)

@Serializable
data class SyncRecordDto(val version: Long, val body: String)

/** `GET /v1/sync`: every record of the account. */
@Serializable
data class SyncPullResponse(val records: Map<String, SyncRecordDto>)

/** One record to write: [body] replaces the version [base] the device merged with (0: none yet). */
@Serializable
data class SyncPushRecord(val base: Long = 0, val body: String)

@Serializable
data class SyncPushRequest(val records: Map<String, SyncPushRecord>)

/** `POST /v1/sync`: the new version of each stored record, and the current state of each one that had moved on. */
@Serializable
data class SyncPushResponse(val versions: Map<String, Long>, val conflicts: Map<String, SyncRecordDto>)
