package com.glosso.server.tutor

import com.glosso.server.module
import com.glosso.server.tts.HttpTransport
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The cloud voice, Google Play patron passes, and the rule that the owner's key never leaves the server. */
class TutorVoicePlayTest {

    private var day = LocalDate.of(2026, 12, 20)

    private fun assets(): File {
        val root = Files.createTempDirectory("glosso-tutor-voice").toFile()
        for (course in listOf("en", "ru", "fr")) {
            val dir = File(root, "content/$course/course/es").apply { mkdirs() }
            File(dir, "syllabus.json").writeText(
                """{"language":"$course","native":"es","story":{},"units":[{"id":"a1-u01","level":"A1","title":"t","can_do":["g"],"task":"Preséntate."}]}""",
            )
        }
        return root
    }

    private class FakeSpeech(var heard: String = "I from Spain", var sttCost: Double? = 0.00002) : SpeechModel {
        val calls = mutableListOf<String>()
        var failListen: ModelFailure? = null
        var failSpeak: ModelFailure? = null
        override fun transcribe(model: String, wav: ByteArray, language: String): Transcript {
            calls += "listen $model $language"
            failListen?.let { throw it }
            return Transcript(heard, sttCost)
        }

        override fun speak(model: String, voice: String, text: String): InputStream {
            calls += "speak $model $voice $text"
            failSpeak?.let { throw it }
            return "MP3:$text".toByteArray().inputStream()
        }
    }

    private class Rig(val chat: TutorChat, val voice: TutorVoice, val speech: FakeSpeech, val models: MutableList<String>, val limits: TutorLimits)

    private val reply = "Nice to meet you! Where are you from?"

    private fun rig(
        voiceConfig: VoiceConfig = VoiceConfig(
            voices = listOf(
                TtsVoice("en", "cheap", "emma", 1.0),
                TtsVoice("en", "dear", "george", 40.0),
                TtsVoice("ru", "ru-voice", "masha", 15.0),
            ),
            listeners = listOf(SttModel("whisper", 0.0002), SttModel("other", 0.001)),
            textModels = listOf("fast"),
        ),
        speech: FakeSpeech = FakeSpeech(),
        patrons: PatronCodes? = null,
        play: PlayVerifier? = null,
    ): Rig {
        val config = TutorConfig(freeModels = listOf("free"), paidModels = listOf("paid"), patronModels = listOf("best"))
        val models = mutableListOf<String>()
        val model = ChatModel { id, _, _ ->
            models += id
            Completion("""{"reply": "$reply", "correction": "Se dice I'm from Spain.", "done": false, "did_well": null, "work_on": null}""", 0.0001)
        }
        val limits = TutorLimits(config) { day }
        val voice = TutorVoice(voiceConfig, speech, VoiceLimits(voiceConfig) { day })
        val chat = TutorChat(config, assets(), limits, ModelRouter(model, 300, 1000), patrons, today = { day }, play = play, voice = voice)
        return Rig(chat, voice, speech, models, limits)
    }

    /** A 16 kHz mono 16-bit WAV of [seconds], as the app records one. */
    private fun wav(seconds: Double, sampleRate: Int = 16_000): String {
        val pcm = ByteArray((seconds * 32_000).toInt())
        val out = java.io.ByteArrayOutputStream()
        fun int(value: Int, bytes: Int) = repeat(bytes) { out.write(value shr (8 * it)) }
        out.write("RIFF".toByteArray()); int(36 + pcm.size, 4); out.write("WAVEfmt ".toByteArray())
        int(16, 4); int(1, 2); int(1, 2); int(sampleRate, 4); int(sampleRate * 2, 4); int(2, 2); int(16, 2)
        out.write("data".toByteArray()); int(pcm.size, 4); out.write(pcm)
        return Base64.getEncoder().encodeToString(out.toByteArray())
    }

    private fun request(audio: String = wav(6.0), course: String = "en", voice: String = "", listener: String = "") =
        TutorVoiceRequest(course, "es", "a1-u01", listOf(TutorTurn("tutor", "Hi!")), audio, voice = voice, listener = listener)

    private fun Rig.turn(request: TutorVoiceRequest, install: String = "a", ip: String = "ip") = voice.turn(chat, install, ip, request, null)
    private fun VoiceResult.ok() = assertIs<VoiceResult.Ok>(this)
    private fun VoiceResult.code() = assertIs<VoiceResult.Refused>(this).error.code

    // Cloud voice

    @Test
    fun `a spoken turn is heard, answered and spoken in one request, paid from the voice budget only`() {
        val rig = rig()
        val result = rig.turn(request()).ok()
        assertEquals("I from Spain", result.turn.heard)
        assertEquals(reply, result.turn.turn.reply)
        assertEquals("Se dice I'm from Spain.", result.turn.turn.correction)
        assertEquals("cheap|emma", result.turn.voice)
        assertNull(result.turn.voiceError)
        assertEquals("MP3:$reply", result.audio!!.readBytes().decodeToString())
        assertEquals(listOf("listen whisper en", "speak cheap emma $reply"), rig.speech.calls)
        assertEquals(listOf("fast"), rig.models, "a spoken turn skips the free models, which fail slowly")
        val expected = 0.00002 + 0.0001 + reply.length * 1.0 / 1_000_000
        assertEquals(expected, rig.voice.limits.spent(), 1e-12)
        assertEquals(20_000 - Math.round(expected * 1_000_000).toInt(), result.turn.cloudVoice.remaining)
        assertTrue(rig.limits.budgetLeft(patron = false))
        assertEquals(11, rig.limits.allowance("a", 0).remaining, "it is still one of the day's tutor turns")
        rig.chat.chat("a", "ip", TutorChatRequest("en", "es", "a1-u01", listOf(TutorTurn("tutor", "Hi!")), "hello"))
        assertEquals(expected, rig.voice.limits.spent(), 1e-12, "a text turn costs the voice budget nothing")
    }

    @Test
    fun `the learner picks among the listed voices and listeners, and a dear one uses the allowance up faster`() {
        val rig = rig()
        val status = rig.voice.status("a")
        assertEquals(listOf("cheap|emma", "dear|george", "ru-voice|masha"), status.voices.map { it.id })
        assertEquals(listOf(false, true, false), status.voices.map { it.costly })
        assertEquals(listOf(1000, 40_000, 15_000), status.voices.map { it.costPer1000Chars })
        assertEquals(listOf(ListenerChoice("whisper", 200), ListenerChoice("other", 1000)), status.listeners)
        assertEquals(VoiceAllowance(20_000, 20_000, status.allowance.resetsAt), status.allowance)
        assertEquals(20, status.maxSeconds)

        val cheap = rig.turn(request()).ok().turn.cloudVoice.remaining
        val dear = rig.turn(request(voice = "dear|george", listener = "other"), install = "b").ok()
        assertEquals("dear|george", dear.turn.voice)
        assertTrue("speak dear george $reply" in rig.speech.calls && "listen other en" in rig.speech.calls)
        assertTrue(20_000 - dear.turn.cloudVoice.remaining > 5 * (20_000 - cheap), "forty times the price per character")
        assertEquals("ru-voice|masha", rig.turn(request(course = "ru"), install = "c").ok().turn.voice, "each course has its own default")
        assertEquals("bad_request", rig.turn(request(listener = "nope")).code())
        assertEquals("cheap|emma", rig.turn(request(voice = "ru-voice|masha"), install = "d").ok().turn.voice, "a voice of another course falls back to the default")
    }

    @Test
    fun `the voice allowance is money per installation, per address and in all, and starts again the next day`() {
        val config = VoiceConfig(
            voices = listOf(TtsVoice("en", "cheap", "emma", 1000.0)), listeners = listOf(SttModel("whisper", 0.0)),
            textModels = listOf("fast"), usdPerInstall = 0.05, usdPerIp = 0.08, usdPerDay = 0.15,
        )
        val rig = rig(config, FakeSpeech(sttCost = 0.0))
        // A turn costs about $0.0371: 37 characters at $1000 a million, plus the text model.
        rig.turn(request()).ok()
        rig.turn(request()).ok()
        assertEquals("install_limit", rig.turn(request()).code())
        assertEquals(0, rig.voice.status("a").allowance.remaining)
        rig.turn(request(), install = "b").ok()
        assertEquals("ip_limit", rig.turn(request(), install = "c").code(), "three paid turns from one address")
        rig.turn(request(), install = "c", ip = "ip2").ok()
        rig.turn(request(), install = "d", ip = "ip3").ok()
        assertEquals("voice_resting", rig.turn(request(), install = "e", ip = "ip4").code(), "the global ceiling")
        assertEquals(4, rig.models.size + 0 - 1, "refused turns call no model")
        day = day.plusDays(1)
        rig.turn(request()).ok()
        assertTrue(rig.voice.limits.spent() < 0.05)
    }

    @Test
    fun `a pass has its own voice allowance, apart from the installation's and from everyone's ceiling`() {
        val config = VoiceConfig(
            voices = listOf(TtsVoice("en", "cheap", "emma", 1000.0)), listeners = listOf(SttModel("whisper", 0.0)),
            textModels = listOf("fast"), usdPerInstall = 0.03, usdPerDay = 0.03, usdPerPass = 0.10, passUsdPerDay = 0.10,
        )
        val codes = PatronCodes(ByteArray(32) { 7 })
        val rig = rig(config, FakeSpeech(sttCost = 0.0), patrons = codes)
        val code = codes.issue(day.plusDays(30))
        fun paid() = rig.voice.turn(rig.chat, "a", "ip", request(), code)
        // The voice of a turn costs $0.037: 37 characters at $1000 a million.
        rig.turn(request()).ok()
        assertEquals("voice_resting", rig.turn(request()).code(), "the free voice is spent for everyone")
        paid().ok()
        paid().ok()
        assertEquals(26_000, rig.chat.status("a", 0, code).cloudVoice!!.allowance.remaining)
        paid().ok()
        val refused = assertIs<VoiceResult.Refused>(paid()).error
        assertEquals("voice_resting", refused.code, "all passes together have their own ceiling")
        assertTrue(refused.allowance!!.patron)
        assertEquals(0, rig.chat.status("b", 0, null).cloudVoice!!.allowance.remaining - 30_000, "another installation's own allowance is untouched")
    }

    @Test
    fun `a recording that is not the app's format, too long or silent is refused before it costs anything`() {
        val rig = rig()
        assertEquals("bad_request", rig.turn(request(audio = "not base64!")).code())
        assertEquals("bad_request", rig.turn(request(audio = Base64.getEncoder().encodeToString(ByteArray(500)))).code())
        assertEquals("bad_request", rig.turn(request(audio = wav(3.0, sampleRate = 44_100))).code())
        assertEquals("too_long", rig.turn(request(audio = wav(20.5))).code())
        assertTrue(rig.speech.calls.isEmpty() && rig.models.isEmpty())
        rig.speech.heard = "  "
        assertEquals("not_heard", rig.turn(request()).code())
        assertTrue(rig.models.isEmpty(), "silence asks the tutor nothing")
        assertEquals(12, rig.limits.allowance("a", 0).remaining)
        assertEquals(20.0, wavSeconds(Base64.getDecoder().decode(wav(20.0)))!!, 1e-9)
    }

    @Test
    fun `when the voice cannot speak the turn is still answered, and the phone speaks it`() {
        val rig = rig()
        rig.speech.failSpeak = ModelFailure(quota = false, "http 502")
        val down = rig.turn(request()).ok()
        assertNull(down.audio)
        assertEquals("voice_unavailable", down.turn.voiceError)
        assertNull(down.turn.voice)
        assertEquals(reply, down.turn.turn.reply)
        rig.speech.failSpeak = ModelFailure(quota = true, "http 429")
        assertEquals("voice_resting", rig.turn(request()).ok().turn.voiceError)
        rig.speech.failSpeak = null
        val french = rig.turn(request(course = "fr")).ok()
        assertEquals("voice_unsupported", french.turn.voiceError, "no voice listed for this course")
        assertEquals(reply, french.turn.turn.reply)
    }

    @Test
    fun `when the listener fails the app is told to use the phone's own`() {
        val rig = rig()
        rig.speech.failListen = ModelFailure(quota = false, "transport: HttpTimeoutException")
        assertEquals("voice_unavailable", rig.turn(request()).code())
        rig.speech.failListen = ModelFailure(quota = true, "http 429")
        assertEquals("voice_resting", rig.turn(request()).code())
        assertTrue(rig.models.isEmpty())
        assertEquals(0.0, rig.voice.limits.spent())
    }

    @Test
    fun `the tutor opens a spoken scene without a recording`() {
        val rig = rig()
        val opening = rig.voice.turn(rig.chat, "a", "ip", TutorVoiceRequest("en", "es", "a1-u01"), null).ok()
        assertEquals("", opening.turn.heard)
        assertNull(opening.turn.turn.correction)
        assertEquals(listOf("speak cheap emma $reply"), rig.speech.calls)
    }

    @Test
    fun `the voice lists and prices come from the environment`() {
        val config = VoiceConfig.fromEnv {
            mapOf(
                "GLOSSO_TUTOR_VOICE_TTS" to "en|a/b|v1|2.5, ru|c/d||15, broken|x",
                "GLOSSO_TUTOR_VOICE_STT" to "w/x|0.0003",
                "GLOSSO_TUTOR_VOICE_USD_PER_DAY" to "0.2",
                "GLOSSO_TUTOR_VOICE_TEXT_MODELS" to "m1, m2",
            )[it]
        }
        assertEquals(listOf(TtsVoice("en", "a/b", "v1", 2.5), TtsVoice("ru", "c/d", "", 15.0)), config.voices)
        assertEquals("c/d", config.voices[1].id, "a model without named voices is its own id")
        assertEquals(listOf(SttModel("w/x", 0.0003)), config.listeners)
        assertEquals(0.2, config.usdPerDay)
        assertEquals(listOf("m1", "m2"), config.textModels)
        assertEquals(VoiceConfig(), VoiceConfig.fromEnv { "" }, "empty variables count as unset")
        assertEquals(0.30, VoiceConfig().usdPerDay)
        assertEquals(Transcript("hi there", 0.0005), parseTranscript("""{"text":" hi there ","usage":{"seconds":5,"cost":0.0005}}"""))
        assertNull(parseTranscript("""{"text":"x"}""").costUsd)
        assertTrue(runCatching { parseTranscript("<html>") }.exceptionOrNull() is ModelFailure)
    }

    @Test
    fun `over HTTP a voice turn is the audio with its text in a header, and is off unless enabled`() {
        val rig = rig()
        testApplication {
            application { module(assets(), adminToken = null, analytics = null, tutor = rig.chat) }
            val body = """{"course":"en","native":"es","unit":"a1-u01","history":[{"role":"tutor","text":"Hi!"}],"audioBase64":"${wav(2.0)}"}"""
            val response = client.post("/v1/tutor/voice") {
                contentType(ContentType.Application.Json)
                header("X-Device-Id", "device-1")
                setBody(body)
            }
            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals("audio/mpeg", response.headers["Content-Type"])
            assertContentEquals("MP3:$reply".toByteArray(), response.readRawBytes())
            val turn = Json.parseToJsonElement(Base64.getUrlDecoder().decode(response.headers["X-Tutor-Turn"]).decodeToString()).jsonObject
            assertEquals("I from Spain", turn.getValue("heard").jsonPrimitive.content)
            assertEquals(reply, turn.getValue("turn").jsonObject.getValue("reply").jsonPrimitive.content)
            assertEquals("cheap|emma", turn.getValue("voice").jsonPrimitive.content)
            val status = Json.parseToJsonElement(
                client.post("/v1/tutor/voice") { contentType(ContentType.Application.Json); setBody(body) }.bodyAsText(),
            ).jsonObject
            assertEquals("bad_request", status.getValue("code").jsonPrimitive.content, "no installation id")
        }
        val textOnly = TutorChat(TutorConfig(), assets(), TutorLimits(TutorConfig()), ModelRouter({ _, _, _ -> error("unused") }, 300, 1000))
        testApplication {
            application { module(assets(), adminToken = null, analytics = null, tutor = textOnly) }
            val off = client.post("/v1/tutor/voice") {
                contentType(ContentType.Application.Json)
                header("X-Device-Id", "device-1")
                setBody("""{"course":"en","native":"es","unit":"a1-u01"}""")
            }
            assertEquals(HttpStatusCode.ServiceUnavailable, off.status)
            assertEquals("voice_off", Json.parseToJsonElement(off.bodyAsText()).jsonObject.getValue("code").jsonPrimitive.content)
        }
        assertNull(TutorChat.fromEnv(assets()) { mapOf("GLOSSO_TUTOR_CHAT" to "1", "OPENROUTER_API_KEY" to "k")[it] }!!.voice, "the voice has its own switch")
        assertNotNull(TutorChat.fromEnv(assets()) { mapOf("GLOSSO_TUTOR_CHAT" to "1", "OPENROUTER_API_KEY" to "k", "GLOSSO_TUTOR_VOICE" to "1")[it] }!!.voice)
    }

    // Patron passes through Google Play

    private val purchasedAt = LocalDate.of(2026, 12, 10).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun play(answer: (String) -> PlayPurchase?) = PlayVerifier { _, token -> answer(token) }

    @Test
    fun `a verified pass becomes a patron code that ends with the pass, the same code however often it is shown`() {
        val codes = PatronCodes(ByteArray(32) { 7 })
        val rig = rig(patrons = codes, play = play { PlayPurchase(purchasedAt, PlayPurchase.PURCHASED) })
        val first = assertIs<TutorResult.Patron>(rig.chat.redeemPlay(PlayRedeemRequest("patron_month", "token-1"))).response
        assertEquals("2027-01-09", first.lastDay, "thirty days from the day of purchase")
        assertEquals(LocalDate.of(2027, 1, 9), codes.verify(first.code, day)!!.second)
        assertEquals(first, assertIs<TutorResult.Patron>(rig.chat.redeemPlay(PlayRedeemRequest("patron_month", "token-1"))).response)
        val year = assertIs<TutorResult.Patron>(rig.chat.redeemPlay(PlayRedeemRequest("patron_year", "token-2"))).response
        assertEquals("2027-12-10", year.lastDay)
        assertTrue(year.code != first.code)
        assertTrue(rig.chat.status("a", 0, first.code).allowance.patron)
    }

    @Test
    fun `a purchase Google does not confirm gives nothing`() {
        val codes = PatronCodes(ByteArray(32) { 7 })
        fun code(purchase: PlayPurchase?, product: String = "patron_month", token: String = "t"): String =
            assertIs<TutorResult.Refused>(rig(patrons = codes, play = play { purchase }).chat.redeemPlay(PlayRedeemRequest(product, token))).error.code
        assertEquals("purchase_invalid", code(null))
        assertEquals("purchase_invalid", code(PlayPurchase(purchasedAt, PlayPurchase.CANCELED)), "refunded or cancelled")
        assertEquals("purchase_pending", code(PlayPurchase(purchasedAt, PlayPurchase.PENDING)))
        assertEquals("purchase_expired", code(PlayPurchase(purchasedAt - 40L * 86_400_000, PlayPurchase.PURCHASED)))
        assertEquals("bad_request", code(PlayPurchase(purchasedAt, PlayPurchase.PURCHASED), product = "tip_small"), "not a pass")
        assertEquals("bad_request", code(PlayPurchase(purchasedAt, PlayPurchase.PURCHASED), token = " "))
        val down = rig(patrons = codes, play = { _, _ -> error("Google purchase 503") })
        assertEquals("store_unavailable", assertIs<TutorResult.Refused>(down.chat.redeemPlay(PlayRedeemRequest("patron_month", "t"))).error.code)
        assertEquals("patron_off", assertIs<TutorResult.Refused>(rig(play = play { null }).chat.redeemPlay(PlayRedeemRequest("patron_month", "t"))).error.code)
        assertEquals("patron_off", assertIs<TutorResult.Refused>(rig(patrons = codes).chat.redeemPlay(PlayRedeemRequest("patron_month", "t"))).error.code)
    }

    @Test
    fun `patrons are off, and can spend nothing, unless their own flag is set`() {
        val secret = "s".repeat(32)
        val base = mapOf("GLOSSO_TUTOR_CHAT" to "1", "OPENROUTER_API_KEY" to "k", "GLOSSO_TUTOR_PATRON_SECRET" to secret)
        assertNull(TutorChat.fromEnv(assets()) { base[it] }!!.patronCodes)
        val on = TutorChat.fromEnv(assets()) { (base + ("GLOSSO_TUTOR_PATRON" to "1"))[it] }!!
        assertNotNull(on.patronCodes)
        assertEquals("patron_off", assertIs<TutorResult.Refused>(on.redeemPlay(PlayRedeemRequest("patron_month", "t"))).error.code, "no Google account configured")
    }

    @Test
    fun `Google is asked as the service account, with one access token for many purchases`() {
        val key = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val sent = mutableListOf<HttpTransport.Request>()
        var purchase = HttpTransport.Response(200, body = """{"purchaseTimeMillis":"$purchasedAt","purchaseState":0,"consumptionState":0}""".toByteArray())
        val transport = object : HttpTransport {
            override fun send(request: HttpTransport.Request): HttpTransport.Response {
                sent += request
                return if (request.url.endsWith("/token")) {
                    HttpTransport.Response(200, body = """{"access_token":"ya29.token","expires_in":3600}""".toByteArray())
                } else {
                    purchase
                }
            }
        }
        var now = 1_000_000L
        val verifier = GooglePlayVerifier("sa@project.iam.gserviceaccount.com", key.private, "me.shirobyte42.glosso", transport) { now }
        assertEquals(PlayPurchase(purchasedAt, PlayPurchase.PURCHASED), verifier.purchase("patron_month", "tok/en+1"))
        assertEquals("https://oauth2.googleapis.com/token", sent[0].url)
        val assertion = sent[0].body!!.decodeToString().substringAfter("assertion=")
        val jwt = com.nimbusds.jwt.SignedJWT.parse(assertion)
        assertTrue(jwt.verify(com.nimbusds.jose.crypto.RSASSAVerifier(key.public as java.security.interfaces.RSAPublicKey)))
        assertEquals("sa@project.iam.gserviceaccount.com", jwt.jwtClaimsSet.issuer)
        assertEquals("https://www.googleapis.com/auth/androidpublisher", jwt.jwtClaimsSet.getStringClaim("scope"))
        assertEquals(
            "https://androidpublisher.googleapis.com/androidpublisher/v3/applications/me.shirobyte42.glosso/purchases/products/patron_month/tokens/tok%2Fen%2B1",
            sent[1].url,
        )
        assertEquals("Bearer ya29.token", sent[1].headers["Authorization"])
        purchase = HttpTransport.Response(404)
        assertNull(verifier.purchase("patron_month", "unknown"))
        assertEquals(3, sent.size, "the access token is reused")
        now += 3_600_000
        purchase = HttpTransport.Response(500)
        assertTrue(runCatching { verifier.purchase("patron_month", "x") }.isFailure, "an outage is not 'no such purchase'")
        assertEquals(5, sent.size, "and renewed once it has run out")
        val pem = "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder().encodeToString(key.private.encoded) + "\n-----END PRIVATE KEY-----\n"
        assertEquals(key.private, GooglePlayVerifier.privateKey(pem))
        val file = """{"client_email":"sa@p.iam.gserviceaccount.com","private_key":${Json.encodeToString(kotlinx.serialization.serializer<String>(), pem)}}"""
        assertNotNull(GooglePlayVerifier.fromEnv { mapOf("GLOSSO_PLAY_VERIFY_SERVICE_ACCOUNT_JSON" to file, "GLOSSO_PLAY_PACKAGE" to "p")[it] })
        assertNull(GooglePlayVerifier.fromEnv { mapOf("GLOSSO_PLAY_VERIFY_SERVICE_ACCOUNT_JSON" to "{}", "GLOSSO_PLAY_PACKAGE" to "p")[it] })
        assertNull(GooglePlayVerifier.fromEnv { null })
    }

    // The owner's key

    @Test
    fun `the OpenRouter key never reaches a failure message, a log line or a response`() {
        val key = "sk-or-v1-THE-OWNERS-SECRET-KEY"
        // An upstream that echoes the credential in every way it could: error bodies, and an exception text.
        val echo = object : HttpTransport {
            var mode = 0
            override fun send(request: HttpTransport.Request): HttpTransport.Response {
                val auth = request.headers.getValue("Authorization")
                return when (mode++ % 4) {
                    0 -> HttpTransport.Response(401, body = """{"error":{"code":401,"message":"bad key $auth"}}""".toByteArray())
                    1 -> HttpTransport.Response(200, body = """{"error":{"code":"$key","message":"$auth"}}""".toByteArray())
                    2 -> HttpTransport.Response(200, body = "garbage $auth".toByteArray())
                    else -> throw java.io.IOException("connect failed for $auth")
                }
            }
        }
        val api = OpenRouterChat(key, echo)
        repeat(4) {
            val failure = runCatching { api.complete("m", listOf(ChatMessage("user", "hi")), 10) }.exceptionOrNull()
            assertIs<ModelFailure>(failure)
            assertFalse(key in failure.message.orEmpty(), failure.message)
            assertNull(failure.cause, "nothing of the transport's own error is carried along")
        }
        // The same through the whole server: every model fails, and the answer to the app is a fixed text.
        val config = TutorConfig(freeModels = listOf("f1", "f2"), paidModels = listOf("p1", "p2"))
        val chat = TutorChat(config, assets(), TutorLimits(config), ModelRouter(api, 300, 1000))
        testApplication {
            application { module(assets(), adminToken = null, analytics = null, tutor = chat) }
            val response = client.post("/v1/tutor/chat") {
                contentType(ContentType.Application.Json)
                header("X-Device-Id", "device-1")
                setBody("""{"course":"en","native":"es","unit":"a1-u01"}""")
            }
            assertEquals(HttpStatusCode.BadGateway, response.status)
            assertFalse(key in response.bodyAsText())
            assertFalse(response.headers.entries().any { (_, values) -> values.any { key in it } })
        }
    }
}
