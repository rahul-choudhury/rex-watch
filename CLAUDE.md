# Rex Watch

Android client for Rex (`app/` Compose UI, `core/` plain Kotlin). What it's for and how it looks: `DESIGN.md`.

## Working on it
- **Before any UI or UX change, read `DESIGN.md` and follow it.** Update it in the same change when a design choice changes.
- Check screens by rendering them (`./gradlew :app:recordRoborazziDebug`, images in `app/build/shots/`) and looking at them, light and dark.
- Prove agent-facing behaviour on a throwaway Rex test server with Claude, Codex and pi before shipping an APK (README, "Tests"). Stop the test server when done: anyone on the machine can use its port.
- Send Rahul a test APK over Taildrop: build with `./gradlew :app:assembleRelease`, then `sudo tailscale file cp <apk> <phone>:`. It needs `sudo`, which is passwordless on dev-box; `tailscale status` lists the phone's name.
- Releases go through `tools/release.sh` (README, "Releasing").
- Rex's API is documented by the server itself at `/llms.txt`.

## Rules
- Rahul's real sessions run on the same machine's Rex server. Never type into, resize, rename or close them, and never restart that server: it ends every session. Test only against a throwaway server.
- Ask before committing, pushing, creating repositories or publishing releases.
- No paid cloud resources.
- Don't accept Google's Android SDK licence terms on Rahul's behalf: ask them to run `sdkmanager --licenses` themselves.
- Write our own code; don't copy another Rex client's.
- `targetSdk` stays 36 on purpose: 37 is believed to add a local-network permission that could affect Tailscale addresses. Verify before raising it.
