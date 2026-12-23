# WoW Audio

A free, Myanmar-first accessible audiobook reader with a fully offline voice.

## Product rule

**Add an EPUB/TXT \u2192 tap Play \u2192 hear natural Burmese.**

WoW Audio is designed for a simple TalkBack-first daily flow. Users do not need
to generate a whole book, configure an account, or run a server.

## WoW Audio v1.10.0 \u2014 Nara only

- **Nara Mini v1 is the only speech engine.** Four offline Burmese voices:
  **Shoon**, **Thazin**, **Ko Banyar**, and **Htet Myat**.
- Each voice is a one-time download of about 173 MB (Wi-Fi recommended),
  verified with SHA-256 and stored only on the device. After download,
  listening works fully offline \u2014 no account, no setup, no per-book network use.
- English words inside Burmese text use the device's installed offline English
  voice when available.
- Persistent per-book, per-voice audio cache; exact resume (segment + ms);
  Back/Forward 15 seconds; Pause / Resume / Stop; prefetch of next segments.
- Playback speed, tone, volume boost, and reading-style controls.
- EPUB and UTF-8 TXT private library; Open with / Share import; delete-book
  removes only WoW Audio's private copy, cache, and saved position.
- Background/notification playback controls; navy premium visual family.

## Voice download

Settings \u2192 Nara Voice lists the four voices with download progress, resume of
partial downloads, preview, selection, and delete. If no voice is downloaded
yet, the Library and Play actions guide the user to download one first.

## Licensing

WoW Audio is free. The Nara Mini v1 voice packages and Burmese frontend are
Apache License 2.0; see `THIRD_PARTY_NOTICES.md`, the in-app asset notices
(`nara-mini/`, `nara_frontend/`), and `SIGNING_IDENTITY.md` for the permanent
update signing identity.
