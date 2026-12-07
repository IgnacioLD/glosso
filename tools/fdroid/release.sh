#!/usr/bin/env bash
# Builds the developer-signed APK that F-Droid reproduces for tag v<version>,
# proves F-Droid's own build of the recipe will match it, and (with --publish)
# pushes the tag and attaches the APK to the GitHub release, which is all F-Droid
# needs: it picks up new tags by itself (AutoUpdateMode/UpdateCheckMode in the
# recipe) and publishes our APK only if its unsigned rebuild is identical.
#
#   SIGNING_STORE_FILE=... SIGNING_ALIAS=... SIGNING_STORE_PASS=... SIGNING_KEY_PASS=... \
#     tools/fdroid/release.sh 2.5.7 [--publish]
#
# Needs: git, a JDK 17+, the Android SDK (ANDROID_HOME, build-tools for
# apksigner), apksigcopier and, for the source scan, fdroidserver. The tag must
# exist locally; without --publish nothing leaves this machine.
set -euo pipefail

version="${1:?usage: tools/fdroid/release.sh <versionName> [--publish]}"
publish="${2:-}"
tag="v$version"
repo="$(git rev-parse --show-toplevel)"
recipe="$repo/metadata/me.shirobyte42.glosso.yml"
: "${ANDROID_HOME:=$HOME/Library/Android/sdk}"
export ANDROID_HOME
apksigner_dir="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)"
export PATH="$apksigner_dir:$PATH"

for var in SIGNING_STORE_FILE SIGNING_ALIAS SIGNING_STORE_PASS SIGNING_KEY_PASS; do
  [[ -n "${!var:-}" ]] || { echo "missing $var" >&2; exit 1; }
done
command -v apksigcopier >/dev/null || { echo "apksigcopier not on PATH" >&2; exit 1; }
git -C "$repo" rev-parse -q --verify "refs/tags/$tag" >/dev/null || { echo "no local tag $tag" >&2; exit 1; }

# The version in the app, the recipe's build entry and its current version agree.
code="$(git -C "$repo" show "$tag:androidApp/build.gradle.kts" | sed -nE 's/^ *versionCode = ([0-9]+).*/\1/p' | head -1)"
name="$(git -C "$repo" show "$tag:androidApp/build.gradle.kts" | sed -nE 's/^ *val baseVersionName = "([^"]+)".*/\1/p' | head -1)"
[[ "$name" == "$version" ]] || { echo "$tag builds $name, not $version" >&2; exit 1; }
grep -q "versionName: $version" "$recipe" && grep -q "versionCode: $code" "$recipe" \
  && grep -q "CurrentVersionCode: $code" "$recipe" || { echo "recipe is not at $version ($code)" >&2; exit 1; }
for log in "$repo"/fastlane/metadata/android/*/; do
  [[ -s "$log/changelogs/$code.txt" ]] || { echo "no changelog $code in $log" >&2; exit 1; }
done

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
# The recipe's `rm:` paths (two-space list items under `rm:`), applied to both builds.
removed="$(awk '/^    rm:/{on=1;next} on&&/^      - /{print $2;next} {on=0}' "$recipe")"
build() { # <dir> <signed|unsigned>: a fresh clone of the tag, built the way the recipe says
  git clone -q --branch "$tag" "$repo" "$1"
  for path in $removed; do rm -f "$1/$path"; done
  if [[ "$2" == unsigned ]]; then
    # Like F-Droid's build server: an empty Gradle home (a check that passes only
    # because this machine has some POM cached must fail here too) and a checkout
    # under a `build/` directory (see $work/build above).
    (cd "$1" && env -u SIGNING_STORE_FILE -u SIGNING_ALIAS -u SIGNING_STORE_PASS -u SIGNING_KEY_PASS \
      GRADLE_USER_HOME="$work/gradle-home" ./gradlew -q --no-daemon :androidApp:assembleFdroidRelease -Pglosso.ios=false -Pglosso.web=false)
  else
    (cd "$1" && ./gradlew -q :androidApp:assembleFdroidRelease -Pglosso.ios=false -Pglosso.web=false)
  fi
}
echo "building $tag twice (signed, and unsigned as F-Droid will)..."
build "$work/signed" signed
build "$work/build/unsigned" unsigned
signed="$work/signed/androidApp/build/outputs/apk/fdroid/release/androidApp-fdroid-release.apk"
unsigned="$work/build/unsigned/androidApp/build/outputs/apk/fdroid/release/androidApp-fdroid-release-unsigned.apk"

apksigcopier compare "$signed" --unsigned "$unsigned"
pinned="$(sed -nE 's/^AllowedAPKSigningKeys: *([0-9a-f]+).*/\1/p' "$recipe")"
apksigner verify --print-certs "$signed" | grep -q "SHA-256 digest: $pinned" \
  || { echo "signed with a key other than AllowedAPKSigningKeys" >&2; exit 1; }
if command -v fdroid >/dev/null; then
  fdroid scanner --exit-code "$unsigned"
fi

out="$repo/build/fdroid/glosso-$version-fdroid.apk"
mkdir -p "$(dirname "$out")"
cp "$signed" "$out"
echo "reproducible: $out"

if [[ "$publish" == --publish ]]; then
  git -C "$repo" push origin "refs/tags/$tag"
  notes="$repo/fastlane/metadata/android/en-US/changelogs/$code.txt"
  if gh release view "$tag" >/dev/null 2>&1; then
    gh release upload "$tag" "$out" --clobber
  else
    gh release create "$tag" "$out" --title "Glosso $version" --notes-file "$notes" --verify-tag
  fi
  echo "published $tag with $(basename "$out")"
fi
