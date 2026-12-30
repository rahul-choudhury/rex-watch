# Rex Watch

Android client for Rex (`app/` Compose UI, `core/` plain Kotlin). Context and rules: `PRODUCT.md`, `HANDOFF.md`.

- **Before any UI or UX change, read `DESIGN.md` and follow it.** Update it in the same change when a design choice changes.
- Check screens by rendering them (`./gradlew :app:recordRoborazziDebug`, images in `app/build/shots/`) and looking at them, light and dark.
- Prove agent-facing behaviour on a throwaway Rex test server with Claude, Codex and pi before shipping an APK (see `HANDOFF.md`). Never touch Rahul's real sessions.
