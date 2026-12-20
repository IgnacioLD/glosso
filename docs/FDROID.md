# Glosso on F-Droid

The Android app has two product flavors in `:androidApp`:

| Flavor | For | Differences |
|---|---|---|
| `playstore` | Google Play | Sign in with Google ("Change phone"), through Credential Manager and Play services. Voluntary tips through Play Billing (`docs/BILLING.md`). Usage statistics stay off until the learner accepts the consent prompt. The online tutor (Cartesia) is on: the voice chat after the level test is offered, one tap per call. |
| `fdroid` | [F-Droid](https://f-droid.org/packages/me.shirobyte42.glosso/) | No Google library at all, so "Change phone" is hidden and support links to Ko-fi. Usage statistics off until the learner turns them on in Settings. The online tutor (Cartesia) is off: the voice chat after the level test is hidden until the learner turns on Settings > Online tutor. |

Everything else (lessons, cloud and on-device scoring, the model download and
import from a file) is the same in both. Glosso is published on
[F-Droid](https://f-droid.org/packages/me.shirobyte42.glosso/). Its build recipe
in fdroiddata mirrors `metadata/me.shirobyte42.glosso.yml`; store texts are in
`fastlane/metadata/android/<locale>/`.

```sh
./gradlew :androidApp:assembleFdroidRelease      # what F-Droid builds (unsigned)
./gradlew :androidApp:testFdroidDebugUnitTest
./gradlew :androidApp:dependencies --configuration fdroidReleaseRuntimeClasspath
```

## The F-Droid rules that apply, and how each is handled

Read on 2026-11-10.

**Non-free libraries.** The [Inclusion Policy](https://f-droid.org/docs/Inclusion_Policy/)
forbids "Google Play Services and Firebase and Crashlytics" and asks for "a build
flavour that does not require these dependencies". The scanner signatures
([suss.json](https://fdroid.gitlab.io/fdroid-suss/suss.json)) match
`play-services`, `com.google.android.libraries` (googleid),
`androidx.credentials:credentials-play-services-auth`, Firebase and
`com.android.billingclient`. Handling: Credential Manager, its Play services
provider, googleid and Play Billing are `playstoreImplementation` dependencies
only, and their code lives in `androidApp/src/playstore`. `:shared` has no Play
dependency; the seams are `accountSignIn` (defaults to `UnavailableSignIn`) and
`tipJar` (defaults to null, the Ko-fi link), filled only by the playstore flavor
(`Flavor.install()`). The scanner is
flavor-aware (it only reads `implementation`/`fdroidImplementation` lines for
`gradle: [fdroid]`), so the recipe needs no `prebuild` stripping.
`FdroidFlavorTest` fails if any of those classes is on the fdroid classpath.

**APK signing block.** `fdroid scanner` flags the dependency metadata block AGP
encrypts for Google Play. `dependenciesInfo.includeInApk = false` leaves it out of
APKs; bundles for Play keep it.

**Network services.** [Anti-Features](https://f-droid.org/docs/Anti-Features/)
defines `NonFreeNet` in one sentence: "This Anti-Feature is applied to apps that
promote or depend entirely on a proprietary network service." The Glosso server
is AGPL and in this repository, so scoring and content do not trigger it.

The online tutor does: the optional voice chat after the level test runs on
Cartesia Managed Agents, a proprietary service (the Glosso server only opens the
session; the audio goes between the app and Cartesia, and the server deletes the
call's recording and transcript at Cartesia once it ends). The F-Droid build
ships it off (`ONLINE_TUTOR_DEFAULT=false`): nothing is offered or sent until
the learner turns on Settings > Online tutor, whose text says Cartesia is not
free software, and even then each chat starts only with a tap. The app does not
depend entirely on it. F-Droid's wording has no exemption for an opt-in feature
(the opt-in exemption on that page is written for `Tracking` only), and "promote"
can be read to cover an option offered in Settings, so expect the reviewers to
ask for `NonFreeNet` while the option exists in the F-Droid build. The ways out
are declaring `NonFreeNet`, or leaving the cloud tutor out of the F-Droid
flavor and offering only the on-device tutor there once it exists. The recipe
(`metadata/me.shirobyte42.glosso.yml`) is the owner's call and is not changed
here. `TetheredNet` applies to an app
that "depends entirely on a service which is impossible (or not easy) to
replace", unless there is "a simple configuration option that allows pointing the
app to a running instance of an alternative, publicly available, self-hostable
server". Settings > Advanced > Server is that option, so the recipe does not
declare `TetheredNet`:

- The build input (`-PglossoApiBase`, default `https://api.glossostudio.com`) is
  only the default. The learner enters another address; the app normalizes it,
  requires `https://` (debug builds also take `http://` to a local address), and
  uses it only after `/health` and `/v1/config` answer like a Glosso server.
- All network traffic follows the setting: every call of the one HTTP client
  (`GlossoApi`) reads the server at request time (`ServerPreferences.base`), and
  that covers content, cloud scoring, lesson and model downloads and their
  digests, product config, usage statistics, crash traces and sign-in. The app
  has no other network endpoint (no CDN, no third-party SDK).
- Switching drops what came from the previous server (`ServerSwitch`): queued
  downloads, the HTTP cache and content version, cached config and account, the
  linked Google account shown on the phone and unsent statistics. Downloaded
  lessons are kept only when the new server's manifest publishes exactly the
  content fingerprint (`assetVersion`) they were downloaded for; a different
  fingerprint, none, or an unreachable server deletes them. The scoring model is kept only when its SHA-256 is the released one
  or the one the new server publishes. Progress is local and is kept.

**Downloading the model and content.** The Inclusion Policy only restricts
downloading "additional executable binary files ... without explicit user
consent". The ONNX model (Apache-2.0) and the lessons are data, downloaded only
when the learner asks. `NonFreeAssets` applies to assets under non-commercial or
no-derivatives licences: the model is Apache-2.0, but the lesson texts and audio
(authored in `glosso-data`) stay unlicensed (owner decision), so the recipe
declares `AntiFeatures: NonFreeAssets` with that reason. The model can also be imported from a local file
(below), so a phone never has to reach the server for it.

**Tracking.** Anti-Features: not applied when the feature is "opt-in (i.e. you
are asked before it happens) and disabled by default", with informed consent and
a privacy policy. The usage statistics and crash traces are first-party and
consent based, so the fdroid flavor starts with them off
(`USAGE_STATISTICS_DEFAULT = false`, `Analytics.defaultEnabled`) and onboarding
says so (`onboarding_analytics_notice_off`). The privacy policy is in the app.

**Prebuilt binaries.** "All binary dependencies including JAR files must originate
either from source compilation" or trusted Maven repositories (Inclusion Policy).
The only binary in git is `gradle/wrapper/gradle-wrapper.jar`, which the scanner
removes on its own. Repositories are only `google()`, `mavenCentral()` and the
Gradle plugin portal. The model, vocabulary and content are gitignored.

**The web app's binaries.** The repository also holds the web app (`docs/WEB.md`),
whose Ogg decoder is a committed WebAssembly build of the vendored stb_vorbis
(`shared/src/wasmJsMain/resources/stb_vorbis.wasm`, built from source by
`shared/src/nativeInterop/stb_vorbis/build-wasm.sh`). `fdroid scanner` flags it
as a binary. The Android app never uses it, so the recipe deletes it (`rm:`) and
turns the web target off (`glosso.web=false`), which also keeps the Kotlin/Wasm
toolchain (a prebuilt Node download) out of the F-Droid build. That toolchain's
repositories (Node.js, Yarn, Binaryen) are not Maven repositories the scanner
knows, and it fails the build on them even unused, so they live in
`gradle/web-repositories.settings.gradle.kts`, which `settings.gradle.kts`
applies only if present and the recipe also deletes.

**Licence catalogue on the build server.** `licensesCatalogueCheck` runs in
F-Droid's build too, with an empty Gradle cache and only the fdroid flavor's
dependencies downloaded, so a Play-only entry must not depend on its POM being
cached: those are pinned in `ID_OVERRIDES`/`GROUP_RULES` in
`tools/licensing/collect.py` (2.5.7 failed there on Play Billing). The server
also checks the repo out under a `build/` directory, which once made
`collect.py` skip every build file (2.5.8); `release.sh` builds from such a
path too.

**Self-updater.** None. The server's version policy is only a dismissible notice
with no link and no download.

**Signing and reproducible builds.** F-Droid publishes our own signed APK
([Reproducible Builds](https://f-droid.org/docs/Reproducible_Builds/), owner
decision), so F-Droid, Play and direct installs update each other. F-Droid
builds the recipe unsigned, copies the signature from the APK at `Binaries` onto
it (apksigcopier) and publishes ours only if the signature verifies, that is, if
the two builds are byte-identical apart from the signature.
`AllowedAPKSigningKeys` pins the SHA-256 of the release certificate
(`apksigner verify --print-certs`). What keeps the build reproducible:

- `vcsInfo.include = false` on release: AGP's
  `META-INF/version-control-info.textproto` depends on the checkout (a git
  worktree writes `NO_VALID_GIT_FOUND`, a clone the commit hash).
- `dependenciesInfo.includeInApk = false` (above).
- No native code is compiled; `libonnxruntime.so` comes prebuilt from Maven Central.
- Checked for 2.5.5: the signed APK built in a git worktree with Homebrew
  OpenJDK 21 and an unsigned rebuild from a fresh clone in another directory,
  with the recipe's `rm:` and properties, were byte-identical apart from the
  signature (`apksigcopier compare`), also when the rebuild ran on OpenJDK 26.
  The JDK only runs the build (Java 17 bytecode, D8/R8 output does not depend on
  it), so the recipe does not pin one; Gradle 9 needs JDK 17 or newer.

**Metadata.** [Descriptions and graphics](https://f-droid.org/docs/All_About_Descriptions_Graphics_and_Screenshots/):
`fastlane/metadata/android/<locale>/` with `title.txt` (max 50),
`short_description.txt` (max 80), `full_description.txt` (max 4000) and
`changelogs/<versionCode>.txt` (max 500). F-Droid reads them from the tagged
release. The recipe follows the
[Build Metadata Reference](https://f-droid.org/docs/Build_Metadata_Reference/) and
the [fdroiddata CONTRIBUTING](https://gitlab.com/fdroid/fdroiddata/-/blob/master/CONTRIBUTING.md)
(`AutoUpdateMode: Version`, `UpdateCheckMode: Tags`); `fdroid lint` and
`fdroid readmeta` pass on it with fdroiddata's `config/`.

## Importing the scoring model from a file

Wherever the model download is offered (Settings, Offline, onboarding), "Import
from a file" opens the system file picker (Storage Access Framework, no storage
permission). The learner picks the model (`wav2vec2_phoneme_int8_dyn_pertensor.onnx`)
and `phoneme_vocab.json`, together or one at a time. Each file is copied into
the app's private storage while its SHA-256 is computed and is installed only
if it matches the digest pinned in `OnDeviceScorer` (the released pack) or the
one the server publishes (`<asset>.sha256`, the same check a download uses).
Names do not matter; anything else is deleted and reported. The files are the
ones `tools/fetch-assets.sh` downloads.

Lesson packs are not importable: they are fetched per lesson from the content
manifest and have no file format of their own yet.

## Releasing a version to F-Droid

F-Droid does the rest by itself once the app is in fdroiddata: it watches the
tags (`UpdateCheckMode: Tags`), writes the new build entry (`AutoUpdateMode:
Version`), rebuilds the tag unsigned and publishes our signed APK from the
GitHub release if the two match. So a release is: the version bump, a tag, and
the signed APK on the release. `tools/fdroid/release.sh` does and checks the
last two.

1. Bump `baseVersionName` and `versionCode` in `androidApp/build.gradle.kts`, add
   `fastlane/metadata/android/<locale>/changelogs/<versionCode>.txt` (max 500
   characters) for every locale, and add the build entry and `CurrentVersion` /
   `CurrentVersionCode` to `metadata/me.shirobyte42.glosso.yml` (the reference
   copy; fdroiddata's own copy is updated by F-Droid's bot).
2. Merge, then tag the merge commit `v<versionName>` locally.
3. With the `SIGNING_*` variables set, run
   `tools/fdroid/release.sh <versionName>`. It checks that the tag, the recipe
   and the changelogs agree, builds the tag twice from fresh clones (signed, and
   unsigned exactly as the recipe says, with an empty Gradle home like F-Droid's
   server), requires `apksigcopier compare` to pass
   and the certificate to be the pinned `AllowedAPKSigningKeys`, and runs
   `fdroid scanner` on the APK. Nothing is published.
4. `tools/fdroid/release.sh <versionName> --publish` does the same, then pushes
   the tag and attaches `glosso-<versionName>-fdroid.apk` to the GitHub release
   (the name `Binaries` points at).

Tools: `brew install fdroidserver` (for `fdroid lint`, `readmeta` and `scanner`;
`fdroid lint` needs fdroiddata's `config/`, so run it in a checkout of
https://gitlab.com/fdroid/fdroiddata) and `pip install apksigcopier` (it needs
`apksigner` from the SDK's build-tools on `PATH`, which the script adds).

The first submission was a merge request to fdroiddata adding the recipe with
the 2.5.6 build entry (already tagged and released); later versions arrive
through the tags.
