# WoW Audio \u2014 New Chat Handoff

Use this file as the first source of truth when continuing WoW Audio work.

## Current candidate

- App: **WoW Audio**
- Application ID: `com.whisper.wowaudio` (debug builds add `.standalone`)
- Version: **1.10.0**, version code **17**, minSdk **24**
- Speech: **offline Nara Mini v1 only** \u2014 Shoon / Thazin / Ko Banyar / Htet Myat,
  one-time ~173 MB download per voice (SHA-256 verified), then fully offline.
  No other speech engine, account, or setup remains in the app.
- Based on the v1.9.1 line; library/player/resume/cache behavior preserved.
  Old per-book speech cache files are left on disk untouched and unused.

## Permanent update signing identity

**Never create a replacement signing key for an ordinary update.** All update-install APKs from the permanent v1.4.0 baseline onward must use the same certificate described in `SIGNING_IDENTITY.md`.

Expected certificate SHA-256:

`5F:58:AB:46:3C:3A:43:27:5D:D7:68:FB:3B:DB:2A:AE:F3:88:B5:C1:8A:4D:60:76:B0:C5:33:9B:4A:EE:0F:E1`

Expected signer DN:

`CN=WoW Audio Update, O=Whisper of Words, C=MM`

The repository must never contain the private keystore, keystore base64, aliases, or passwords.

## Update-install release rule

For every future Android release:

1. Keep `applicationId 'com.whisper.wowaudio'` unchanged.
2. Increment `versionCode` above the currently installed release.
3. Build the release APK from the approved source.
4. Sign the APK with the permanent WoW Audio update keystore.
5. Verify the final APK with `apksigner verify --verbose --print-certs`.
6. Confirm the signer SHA-256 exactly matches the fingerprint above before giving the APK to users.
7. Users on a permanent-signed prior version should update directly; do not tell them to uninstall unless there is a demonstrated package/signature migration reason.

## GitHub Actions signing

`.github/workflows/build.yml` already supports automatic permanent-key signing when these repository Actions secrets exist:

- `WOW_AUDIO_KEYSTORE_B64`
- `WOW_AUDIO_STORE_PASSWORD`
- `WOW_AUDIO_KEY_ALIAS`
- `WOW_AUDIO_KEY_PASSWORD`

If those secrets are not configured, CI still builds/tests and uploads the unsigned release, but the permanent-signed update artifact is skipped. A new chat must not generate a new signing key as a workaround. Either use the owner's offline permanent signing kit or configure the four GitHub Actions secrets once.

## Current functional state

- Home library view modes: List, Small List, Grid, Small Grid.
- Settings \u2192 Nara Voice: download (progress + resume), preview, select, delete.
- No-voice state guides the user to download; Play never crashes without a voice.
- Playback speed, tone, volume boost, and narration-style controls.
- Burmese prosody handling for sentence endings, phrase commas, dialogue/emotion
  cues, and structural line breaks; mixed Burmese/English segments route English
  to the device offline English voice when available.
- Selected Nara voice is authoritative for a playback session; cache is
  per-book and per-voice, never cross-read between voices.

## Safe continuation checklist

Before editing, fetch this file, `SIGNING_IDENTITY.md`, `app/build.gradle`, and
`.github/workflows/build.yml`. Verify the latest version and CI status before
changing code. Keep Nara as the only speech engine unless the owner decides
otherwise. Test APK first; save to GitHub only after the owner's device test.
