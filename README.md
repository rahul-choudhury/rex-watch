# Rex Watch

An Android app for Rex, the terminal multiplexer that runs coding agents. It's
made for keeping an eye on Claude Code, Codex and pi sessions from a phone, for example while out
for a walk, and for stepping in when one of them needs you.

## What it does

- **Sessions at a glance.** Home groups sessions by what they need: an agent waiting for you
  comes first, with its question, then the ones working, finished and quiet.
- **Open any agent.** Its terminal is drawn on the phone. You can scroll through its history,
  type, send keys (Esc, arrows, Ctrl C, Tab…), and paste multi-line prompts.
- **Send images and files.** Attach photos, a new camera shot or any file, or share to Rex Watch
  from another app. Files are copied to your server, up to 100 MB each, and their paths typed into
  the agent's prompt. Rex removes them when the terminal closes.
- **See what changed.** Read an agent's work as a list of files and their lines: what isn't
  committed, the last commit, or the whole branch. It needs `git` on the server.
- **Manage sessions.** Start a new one in any project with Claude, Codex, pi or a shell. Rename
  or delete sessions, and switch between the panes of a session.
- **Clear when it can't connect.** If the phone is offline, Tailscale is off or the server isn't
  answering, the app shows which, offers the fix, and reconnects by itself.
- **Alerts on a walk.** An optional foreground service notifies you when an agent needs you, even
  with the screen off. Turn it on in Settings; it stays on
  through updates and restarts.

## How it works

- The app talks straight to your own Rex server, usually over [Tailscale](https://tailscale.com).
  There is no account, no push service and no third party: nothing leaves your server and phone.
- The app stores no credentials. Your tailnet is what keeps the server private.
- **Full-screen agents** (Claude Code, Codex, pi) are drawn by a small terminal emulator in the
  app, fed by Rex's terminal stream. When the output goes quiet, the app checks its screen against
  the server's own copy and takes the server's if they differ.
- **Shells** are read from the server's screen, already laid out.
- While a terminal is open, the phone sizes it to fit its screen. Leaving gives the size back to
  your desktop.

## Requirements

- Android 13 or later (`minSdk` 33; `targetSdk` 36).
- A Rex server the phone can reach over HTTPS, or `http://127.0.0.1` for local testing.

## Building

You need JDK 21 and the Android SDK.

```sh
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease      # shrunk, about 3 MB
```

Release builds are signed when `~/.config/rex-watch/signing.properties` exists (or the file named
by `REX_WATCH_SIGNING`), with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Keep the
key and that file out of the repository. Without them, the release APK comes out unsigned.

On arm64 Linux, `tools/setup-android-sdk.sh` sets up the SDK. Run it yourself: it shows
Google's SDK licence terms for you to accept.

## Releasing

Releases are built and signed on dev-box, where the key lives, and published as GitHub releases:

```sh
tools/release.sh            # release the version in app/build.gradle.kts
tools/release.sh 0.1.2      # bump to 0.1.2 first, then release
```

It stops unless everything is committed and pushed, the version is new, every test passes
(the live ones too, with Claude, Codex and pi on a throwaway Rex server), and the APK carries the
release key's signature. Each release lists the APK's SHA-256 and the key's fingerprint. Android
only installs an update signed with the same key.

## Project layout

- `core/`: plain Kotlin, no Android. The Rex connection, session state, screen parser, terminal
  emulator (`Vt.kt`) and live pane.
- `app/`: the Compose app: home, terminal, new session, settings, alerts.
- `DESIGN.md`: what the app is for, how it looks and behaves, and why. Read it before changing the UI.

## Tests

```sh
./gradlew :core:test                    # parser and emulator; live tests skip without a server
./gradlew :app:recordRoborazziDebug     # renders every screen to app/build/shots/
```

The live tests need a throwaway Rex server, never one with real sessions on it:

```sh
T=$(mktemp -d); : > $T/init.lua      # an empty config, so your own isn't loaded
env -u REX_SERVER -u REX_BLOCK rex server run --listen unix://$T/s.sock \
  --extra-listen http://127.0.0.1:7391 --allow-anonymous --state-dir $T/state \
  --config $T/init.lua --restore=false &
REX_TEST_URL=http://127.0.0.1:7391 ./gradlew :core:test
kill %1      # stop it when done: anyone on the machine can use that port
```

`AgentScrollTest` checks the emulator against real agents, and `FilmTest` films the terminal
scrolling. `UploadTest` hands real agents a picture and a file, and checks that a file sent at an
approval prompt doesn't answer it. `SeenTest` checks that a result looked at stops being news, the
same for every agent. `ChangesTest` reads changes from real repositories and beside real agents, and
`ChangesFlowTest` walks the whole app through them. Their headers say how to run them.

## Licences

- The app's code is under the MIT License, in `LICENSE`.
- Google Sans Flex and Google Sans Code are under the SIL Open Font License, in
  `licences/OFL-google-sans.txt`, and shown on the app's About screen. The MIT License doesn't
  cover them.
