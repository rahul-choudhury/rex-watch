#!/usr/bin/env bash
# Publishes a Rex Watch release on GitHub, built and signed here.
#
#   tools/release.sh            release the version in app/build.gradle.kts
#   tools/release.sh 0.1.2      bump to 0.1.2 first (and the version code by one), commit and push
#
# It refuses to publish unless the code is all on GitHub, the version is new, every test passes
# (the live ones too, with Claude, Codex and pi on a throwaway Rex server), and the APK is signed
# with the release key below. Never against a Rex server with real sessions.
set -euo pipefail

# The release key's certificate, SHA-256. An APK signed with anything else is not published.
KEY_SHA256=0eec73e53da8a403913c69805d6f637079885443494307ab7fac29d1f3700700
PORT=7391

cd "$(dirname "$0")/.."
say() { printf '\n== %s\n' "$*"; }
fail() { printf '\nRelease stopped: %s\n' "$*" >&2; exit 1; }
gradle_file=app/build.gradle.kts
version_name() { sed -n 's/^ *versionName = "\(.*\)"$/\1/p' "${1:-$gradle_file}"; }
version_code() { sed -n 's/^ *versionCode = \([0-9]*\)$/\1/p' "${1:-$gradle_file}"; }

# --- Tools -----------------------------------------------------------------------------------
sdk=$(sed -n 's/^sdk.dir=//p' local.properties 2>/dev/null || true); sdk=${sdk:-${ANDROID_HOME:-}}
apksigner=$(ls -d "$sdk"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -1 || true)
[ -x "$apksigner" ] || fail "apksigner not found under the Android SDK ($sdk)."
command -v gh >/dev/null || fail "the GitHub CLI (gh) is not installed."
command -v rex >/dev/null || fail "rex is not installed."
signing=${REX_WATCH_SIGNING:-$HOME/.config/rex-watch/signing.properties}
[ -f "$signing" ] || fail "no signing properties at $signing."

# --- The code is all on GitHub ---------------------------------------------------------------
say "Checking the code is committed and pushed"
[ "$(git branch --show-current)" = main ] || fail "not on main."
[ -z "$(git status --porcelain)" ] || fail "there are uncommitted changes."
git fetch -q origin main --tags
[ "$(git rev-parse HEAD)" = "$(git rev-parse origin/main)" ] || fail "main differs from GitHub's: push or pull first."

if [ $# -ge 1 ]; then
  new=$1
  [[ $new =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || fail "versions look like 1.2.3, not '$new'."
  code=$(( $(version_code) + 1 ))
  say "Bumping to $new (version code $code)"
  sed -i "s/^\( *versionName = \)\".*\"$/\1\"$new\"/; s/^\( *versionCode = \)[0-9]*$/\1$code/" "$gradle_file"
  [ "$(version_name)" = "$new" ] && [ "$(version_code)" = "$code" ] || fail "couldn't set the version in $gradle_file."
fi
version=$(version_name); code=$(version_code); tag=v$version

# --- The version is new ----------------------------------------------------------------------
say "Checking $version (code $code) is new"
git rev-parse -q --verify "refs/tags/$tag" >/dev/null && fail "$tag already exists."
gh release view "$tag" >/dev/null 2>&1 && fail "a GitHub release $tag already exists."
last=$(git tag --list 'v*' --sort=-v:refname | head -1)
if [ -n "$last" ]; then
  last_code=$(git show "$last:$gradle_file" | sed -n 's/^ *versionCode = \([0-9]*\)$/\1/p')
  [ "$code" -gt "$last_code" ] || fail "version code $code isn't above $last's ($last_code): Android won't install it as an update."
fi

# --- Every test, the live ones too -----------------------------------------------------------
say "Starting a throwaway Rex server on port $PORT"
if (exec 3<>/dev/tcp/127.0.0.1/$PORT) 2>/dev/null; then fail "port $PORT is already in use."; fi
# No dot in its name: Codex would split the setting below at it.
T=$(mktemp -d /tmp/rexrelease-XXXXXX); : > "$T/init.lua"; mkdir -p "$T/work"
env -u REX_SERVER -u REX_BLOCK rex server run --listen "unix://$T/s.sock" --extra-listen "http://127.0.0.1:$PORT" \
  --allow-anonymous --state-dir "$T/state" --config "$T/init.lua" --restore=false > "$T/server.log" 2>&1 &
server=$!
r() { rex -S "unix://$T/s.sock" --autostart=false "$@"; }
cleanup() {
  for s in claudetest codextest pitest; do r kill "$s" >/dev/null 2>&1 || true; done
  kill "$server" 2>/dev/null || true; wait "$server" 2>/dev/null || true
  rm -rf "$T"
}
trap cleanup EXIT
for _ in $(seq 50); do r list >/dev/null 2>&1 && break; sleep 0.2; done
r list >/dev/null 2>&1 || fail "the test server didn't start; see $T/server.log."

say "Starting Claude, Codex and pi on it"
for a in claude pi; do r new -c "$T/work" "${a}test" -- "$a" >/dev/null; done
# Codex asks about a new folder too, and would save the answer; trust it for this run alone.
r new -c "$T/work" codextest -- codex -c "projects.\"$T/work\".trust_level=\"trusted\"" >/dev/null
sleep 9
# Claude asks whether to trust a new folder; the default answer quits, so pick the other one.
if r capture -s claudetest --trim | grep -q 'Trust this folder'; then
  r send-key -s claudetest down; sleep 0.4; r send-key -s claudetest enter; sleep 6
fi
# Some history for each to scroll through. Only shell commands: nothing is asked of the agents.
for a in claudetest codextest pitest; do r send -s "$a" '!seq 1 200'; sleep 0.6; r send-key -s "$a" enter; done
sleep 10

say "Running every test"
REX_TEST_URL=http://127.0.0.1:$PORT REX_TEST_AGENT_SESSIONS=claudetest,codextest,pitest \
  ./gradlew -q --console=plain :core:test :app:testDebugUnitTest --rerun >/dev/null \
  || fail "tests failed; see build/reports/tests in core/ and app/."
for f in core/build/test-results/test/*.xml app/build/test-results/testDebugUnitTest/*.xml; do
  grep -q 'failures="0" errors="0"' "$f" || fail "a test failed in $f."
done
# The agent test must have run, not skipped.
grep -q 'skipped="0"' core/build/test-results/test/TEST-dev.rahul.rexwatch.core.AgentScrollTest.xml \
  || fail "the agent test was skipped."
cleanup; trap - EXIT

# --- Build and check the signature -----------------------------------------------------------
say "Building the release APK"
./gradlew -q --console=plain :app:assembleRelease
apk=app/build/outputs/apk/release/app-release.apk
"$apksigner" verify "$apk" >/dev/null || fail "the APK's signature doesn't verify."
# Its line reads "Signer #1 certificate SHA-256 digest" or "V2 Signer: certificate SHA-256 digest"; take
# the first, and stop if the APK has more than one signer.
digests=$("$apksigner" verify --print-certs "$apk" | grep -oE 'certificate SHA-256 digest: [0-9a-f]{64}' | cut -d' ' -f4 | sort -u)
[ "$(printf '%s\n' "$digests" | grep -c .)" = 1 ] || fail "the APK has no signer, or more than one: $digests"
signed=$digests
[ "$signed" = "$KEY_SHA256" ] || fail "the APK is signed with $signed, not the release key."
out=$(mktemp -d); asset="$out/rex-watch-$version.apk"; cp "$apk" "$asset"
sum=$(sha256sum "$asset" | cut -d' ' -f1)
size=$(du -h "$asset" | cut -f1)

# --- Publish ---------------------------------------------------------------------------------
if [ $# -ge 1 ]; then
  say "Committing the version bump"
  git commit -q -m "Release $version" "$gradle_file"
  git push -q origin main
fi
commit=$(git rev-parse HEAD)
changes=$(if [ -n "$last" ]; then git log --format='- %s' "$last..HEAD"; else git log --format='- %s'; fi)

notes=$(cat <<EOF
Rex Watch $version (version code $code), $size.

## Changes
$changes

## Checking the download
- APK SHA-256: \`$sum\`
  On a Mac: \`shasum -a 256 rex-watch-$version.apk\`
- Signing certificate SHA-256: \`$KEY_SHA256\`
  Android only installs it over Rex Watch if this matches, so nothing else is needed to stay safe.
- Built from commit $commit, after every test passed, including live ones with Claude, Codex and pi.
EOF
)

say "Publishing $tag"
git tag -a "$tag" -m "Rex Watch $version"
git push -q origin "$tag"
gh release create "$tag" "$asset" --title "Rex Watch $version" --notes "$notes" --verify-tag
rm -rf "$out"
printf '\nPublished %s: %s\n' "$tag" "$(gh release view "$tag" --json url -q .url)"
