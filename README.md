# Glosso

**A free, open-source English course where you speak from day one, with phoneme-level
pronunciation feedback.** No ads, no subscription, no account.

[![License: AGPL v3+](https://img.shields.io/badge/license-AGPL--3.0--or--later-blue.svg)](LICENSE)
![Platforms: Android and web](https://img.shields.io/badge/platforms-Android%20%7C%20web-brightgreen.svg)
[![F-Droid](https://img.shields.io/f-droid/v/me.shirobyte42.glosso.svg)](https://f-droid.org/packages/me.shirobyte42.glosso/)

**[Website](https://glossostudio.com)** ·
**[Get it on Google Play](https://play.google.com/store/apps/details?id=me.shirobyte42.glosso)** ·
**[Get it on F-Droid](https://f-droid.org/packages/me.shirobyte42.glosso/)** ·
**[Try it in your browser](https://app.glossostudio.com)**

<p>
  <img src="docs/screenshots/result.webp" width="240" alt="A scored take: the sentence scored 89 out of 100, with the sound /θ/ flagged at 33 and the other sounds at 100">
  <img src="docs/screenshots/practice.webp" width="240" alt="The practice screen: a sentence with its IPA transcription and the sounds it targets, ready to record">
  <img src="docs/screenshots/today.webp" width="240" alt="The Today screen: today's lesson, the day streak and the sounds to work on">
</p>

Glosso is a guided English course, A1 to C1: 72 units that follow a year in Bristol. Each unit is
an episode you listen to, understand, practice and then say out loud, with explanations in
English, Spanish, French, German, Russian, Hindi or Arabic. A short level test places you, or you
start from zero. Each unit also has a conversation with an AI tutor, spoken or
written, with a daily limit; it is optional and never holds the course back.

Pronunciation is measured for real: Glosso listens to each take, recognizes the sounds you
actually made, compares them with the expected ones and tells you exactly which sound to fix.
On Android (Google Play or F-Droid), and in the browser as an installable web app (iPhone, desktop).
Glosso's themed lessons stay in the Library: English (British and American, A1 to B2), Russian
(A1 to B2) and Spanish (A1); Russian and Spanish are still experimental.

The same phonetic engine runs on the phone (offline, ONNX Runtime) and on the server, so a
take gets the same score in both places. Offline scoring covers English; Russian and Spanish
are scored on the server.

The whole course is free for everyone and nothing in it is locked. Supporting the project is voluntary; from the conversation tutor on, supporters get more daily tutor time (`docs/BILLING.md`).

## Repository layout

| Module | What it is |
|---|---|
| `:engine` | Kotlin Multiplatform phonetic engine: G2P, wav2vec2 phoneme recognition (ONNX), speech gate, phonetic comparison and feedback. The only place a score is computed. |
| `:server` | Ktor API (`/v1/score`, content, assets, product config, accounts). Reuses `:engine`. |
| `:shared` | The app itself in Compose Multiplatform (screens, view models, stores, API client), shared by Android, the web app (WebAssembly) and iOS. |
| `:androidApp` | Android shell: activity, on-device scorer, download service. Two flavors: `playstore` and `fdroid` (no Google libraries). |
| `iosApp/` | Xcode project that runs the shared app on iOS (parked: iPhone users get the web app). |
| `deploy/` | Dockerfile, Compose stack, Caddy and monitoring config for self-hosting the server. |
| `tools/` | Asset download, scoring bench, score parity, content pipeline and license tooling. |

How one take is scored:

1. **Reference IPA** from the text through the language's G2P (`engine/.../g2p/`).
2. **Recognition**: `Wav2Vec2PhonemeRecognizer` returns the heard phones with confidence and timings.
3. **Gate**: `SpeechGate` decides whether the audio can be judged at all. Unjudgeable audio is reported as "not evaluated", never as a low score.
4. **Comparison**: `PhoneticComparator` aligns expected and heard phones into perfect, close and missed, using per-language similarity and error rules.
5. **Feedback**: `FeedbackAssembler` builds the result both the app and the server return.

Everything language-specific hangs off `LanguagePack` (`engine/.../model/LanguagePack.kt`).
Adding a language is data plus a pack; see `docs/ADD_LANGUAGE.md`.

## Building

Requirements: JDK 21, the Android SDK (for the app), Python 3 (license check that runs on every
app build) and Xcode (iOS only).

```sh
# Model, vocab and CMUdict (~350 MB) into data/assets
tools/fetch-assets.sh

# Tests
./gradlew :engine:jvmTest
./gradlew :server:test
./gradlew :shared:testAndroidHostTest           # shared UI, Robolectric
./gradlew :androidApp:testFdroidDebugUnitTest :androidApp:testPlaystoreDebugUnitTest

# Run the server locally on :8080 (serves data/assets)
./gradlew :server:run

# Build the Android app against the local server (from the emulator)
./gradlew :androidApp:assembleFdroidDebug -PglossoApiBase=http://10.0.2.2:8080

# Release builds of each flavor (unsigned without a keystore)
./gradlew :androidApp:assembleFdroidRelease      # F-Droid: no Google libraries
./gradlew :androidApp:bundlePlaystoreRelease     # Google Play
```

The app has two flavors. `fdroid` contains no non-free library: no Google Play
services and no Sign in with Google (so "Change phone" is hidden), and usage
statistics start off. `playstore` is the Google Play build with Sign in with
Google. See `docs/FDROID.md`.

Without `-PglossoApiBase` the app talks to the public Glosso API by default. Build inputs are Gradle
properties documented in `androidApp/build.gradle.kts`. The server runs with only the assets on
disk; PostgreSQL, Redis and the TTS providers are optional and each feature turns itself off
when its dependency is missing. The full list of environment variables is in
`deploy/.env.example`, and `docs/DEPLOYMENT.md` describes a production setup.

Engine tests that need the model or real audio skip themselves when the assets are not set.
`tools/engine-bench/run.sh` is the scoring bench that runs them; see
`docs/ENGINE-BENCHMARK.md`.

## Use your own server

The server is in this repository (`:server`, AGPL) and anyone can run it: `deploy/` has the
Dockerfile, a Compose stack and the reverse proxy, and `docs/DEPLOYMENT.md` walks through a
production setup. To point the app at it, open Settings > Advanced > Server, enter its address
(`https://...`) and tap "Check and use". The app checks that the address answers like a Glosso
server (`/health` and `/v1/config`) before switching; from then on lessons, cloud scoring,
downloads, usage statistics and sign-in all go to that server. "Use the default server" switches
back. Switching drops what came from the previous server (cached content and config, unsent
statistics); downloaded lessons are kept only when the new server serves exactly the same content
fingerprint. The learner's progress stays on the phone. Plain `http://` is
accepted only by debug builds and only for a local address (`localhost`, `10.0.2.2`, private
LAN ranges).

## Documentation

Most design docs are in Spanish. Some code comments mention research scripts and internal notes
that are not part of the public repository.

- `docs/ADD_LANGUAGE.md` - adding a language
- `docs/ENGINE-BENCHMARK.md`, `docs/SCORING-DECISION-LAYER.md`, `docs/PHONEME_PROFILE.md` - scoring
- `docs/MULTI-ACCENT.md` - scoring against whole accent systems
- `docs/CONTENT-ENGINE.md`, `docs/CONTENT_POOL.md`, `docs/TTS-LAYER.md`, `docs/TTS-CACHE.md` - content and audio generation
- `docs/PRODUCT-CONFIG-CONTRACT.md`, `docs/GOOGLE-SIGNIN.md` - product config and accounts
- `docs/BILLING.md` - what is free, what a supporter gets, and each store's payment rules
- `docs/TUTOR-CHAT-CONTRACT.md` - the conversation tutor: endpoints, limits, costs, privacy
- `docs/WEB.md` - the web app: build, hosting, how it differs from the native apps
- `docs/IOS-DEV.md`, `docs/IOS-ENGINE.md` - the native iOS app (parked)
- `docs/FDROID.md` - the F-Droid flavor and the rules it follows
- `docs/PRIVACY.md`, `docs/LICENSING.md` - privacy and third-party licensing

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).

## License

Glosso is free software under the **GNU Affero General Public License v3.0 or later**
([LICENSE](LICENSE)). If you run a modified version of the server for others, you must offer
them its source. [NOTICE](NOTICE) lists the third-party components and their licenses, and an
additional permission for linking with the Google Play libraries the `playstore` build uses.

The Glosso name and logo are not covered by the license: forks must use their own.
