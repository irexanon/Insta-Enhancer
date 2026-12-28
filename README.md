<div align="center">
  <img src="assets/logo.png" alt="Insta Enhancer" width="116" />
  <h1>Insta Enhancer</h1>
  <p>
    <strong>A modern, feature-packed Xposed module and companion app for Instagram.</strong><br/>
    Built upon the foundation of <a href="https://github.com/ReSo7200/InstaEclipse">InstaEclipse</a> — expanded with a redesigned UI, native Direct Messaging tools, Local Instagram+ unlocks, Pure Black AMOLED theming, and dynamic hooks for modern Instagram builds.
  </p>

  <p>
    <a href="https://github.com/irexanon/Insta-Enhancer/releases/latest">
      <img alt="Release v1.1" src="https://img.shields.io/github/v/release/irexanon/Insta-Enhancer?style=for-the-badge&logo=github&color=E1306C&labelColor=111116" />
    </a>
    <a href="https://github.com/irexanon/Insta-Enhancer/actions/workflows/release.yml">
      <img alt="Build Status" src="https://img.shields.io/github/actions/workflow/status/irexanon/Insta-Enhancer/release.yml?style=for-the-badge&logo=githubactions&color=F58529&labelColor=111116" />
    </a>
    <a href="https://github.com/irexanon/Insta-Enhancer/releases/latest">
      <img alt="Downloads" src="https://img.shields.io/github/downloads/irexanon/Insta-Enhancer/total?style=for-the-badge&logo=android&color=8134AF&labelColor=111116" />
    </a>
    <a href="LICENSE">
      <img alt="License" src="https://img.shields.io/github/license/irexanon/Insta-Enhancer?style=for-the-badge&color=2DD4BF&labelColor=111116" />
    </a>
  </p>

  <p>
    <img alt="Android 9+" src="https://img.shields.io/badge/Android-9.0%2B%20(API%2028%2B)-14141B?style=flat-square&logo=android&logoColor=2DD4BF" />
    <img alt="Target Instagram" src="https://img.shields.io/badge/Instagram-446%2B%20%2F%20447.x%2B-14141B?style=flat-square&logo=instagram&logoColor=E1306C" />
    <img alt="Framework Support" src="https://img.shields.io/badge/Supports-LSPosed%20%7C%20LSPatch-14141B?style=flat-square&color=8134AF" />
  </p>

  <p>
    <a href="#whats-new-in-v11">What's New (v1.1)</a> •
    <a href="#compatibility--support">Compatibility</a> •
    <a href="#feature-categories-11-suites">Features</a> •
    <a href="#installation">Installation</a> •
    <a href="#building-from-source">Build</a> •
    <a href="#credits">Credits</a>
  </p>
</div>

---

## Overview

**Insta Enhancer** (`v1.1`) is an actively maintained, expanded fork of [**InstaEclipse**](https://github.com/ReSo7200/InstaEclipse). Powered by dynamic **DexKit** hook resolution and `MobileConfig` overrides, it keeps privacy, downloader, theming, and Direct Messaging enhancements working seamlessly on modern Instagram releases—without needing hardcoded version patches every update.

---

## What's New in v1.1

- **Redesigned Companion App & In-App UI:** All-new dark interface with Instagram-inspired gradient accents, a live Home dashboard showing active tweaks and Theme Studio status, a 2×2 Quick Actions grid (`Launch`, `Restart`, `Logs`, `Help & FAQ`), and a matching in-Instagram bottom sheet.
- **Native Direct Messaging Power Tools:** Added mass-unsend queue, auto-unsend after seen or on chat exit, DM edit history viewer, scheduled DM engine, local chat pins & JSON export, silent send, nudity-blur bypass, and arbitrary file / audio-as-voice-note uploads.
- **Local Instagram+ Unlocks:** Client-side support for Custom App Icons, DM Peek, Custom Typing Indicators, Story 2x Playback, custom Bio/Chat Fonts, and clean upsell removal.
- **Theme Engine & Pure Black AMOLED:** Full Compose Prism Pure Black AMOLED overrides alongside **Theme Studio** (30 curated presets + live custom color-slot editor) and custom UI/emoji font support.
- **Expanded Media, Stories & Security Suite:** Added 1-tap batch Story/Reel downloads, original audio (`.m4a`) & voice-note extraction, Picture-in-Picture (PiP), Reels/Feed seekbars & 2x speed, 1440p/60fps & 100% JPEG upload overrides, salted SHA-256 + biometric App/DM locks, Stealth Panic Decoy Mode, and GPS Location Spoofer.

---

## Compatibility & Support

| Requirement | Supported Targets |
| :--- | :--- |
| **Android Version** | Android 9.0+ (`API 28` – `API 36`) |
| **Instagram Builds** | Modern Instagram `446.x` / `447.x+` (verified on `447.0.0.21.81` – `447.0.0.39+`; untampered APKMirror APKs recommended over Play Store split bundles) |
| **Hooking Frameworks** | **LSPosed** (Rooted) & **LSPatch** (Non-Root) |
| **Supported Packages** | Official Instagram (`com.instagram.android`) & compatible clone packages |

---

## Feature Categories (11 Suites)

Every option is accessible from both the **Insta Enhancer** app and the **in-Instagram floating menu** (long-press the Search icon inside Instagram).

<details>
<summary><strong>1. Ghost Mode</strong> — Invisible DM, story, live, screenshot, and presence controls</summary>

- Hide DM seen receipts (with optional manual mark-seen button & mark-seen-after-reply)
- Hide typing indicator, voice-note seen status, story views, and live viewer presence
- Bypass screenshot detection & allow DM screenshots (`FLAG_SECURE` unblock)
- Unlimited view-once replays + keep disappearing & unsent messages locally
- Per-chat ghost rules, Friend Map ghost mode, audio/video call blocker, and photo EXIF/GPS stripping

</details>

<details>
<summary><strong>2. Messaging</strong> — Direct inbox upgrades, automation, and rich media uploads</summary>

- Mass-unsend queue, auto-unsend after seen (configurable delay), or auto-unsend on chat exit
- DM edit history diff tracker, scheduled DM messages, local chat pins, and JSON chat exporter
- Direct chat peek, prevent DM list autoscroll, silent message send, and bypass DM nudity blur
- Quick long-press message copy, upload any file (`*/*`) or audio file as voice note, hide inbox suggestions/Notes tray, and styled multi-line Notes composer

</details>

<details>
<summary><strong>3. Feed & Ads</strong> — Ad-free browsing, clean feed filters, and link rewriting</summary>

- Ad blocker, telemetry-only analytics blocker, and tracking query parameter stripper
- Hide suggested posts, "Suggested for you" cards, Threads upsells, Paid Partnerships, Plus/Meta Verified prompts, and Meta AI surfaces
- Custom share link domain rewriter (e.g. `kkinstagram.com`), open links in external browser, and search history blocker

</details>

<details>
<summary><strong>4. Distraction Free</strong> — Selective focus modes across Instagram tabs</summary>

- Independently disable Stories, Home Feed, Reels (with an **Allow in DMs** exception), Explore, Comments, and Discover People
- Strict **Extreme Mode** for distraction-free usage

</details>

<details>
<summary><strong>5. Stories & Reels</strong> — Playback speed, seekbars, PiP, and archive tools</summary>

- Disable story auto-swipe, loop current story, start stories & feed videos unmuted
- Reels & Feed seekbars, 2x playback speed, background playback, and Picture-in-Picture (PiP)
- Hide already-seen Reels, disable video autoplay, story mentions viewer, long-press tray actions, custom emoji reactions, vote guards, 24h story viewer archive, timestamp HUD, and activity logger

</details>

<details>
<summary><strong>6. Downloader</strong> — Fast media & audio saving with custom folders</summary>

- Download Posts, Stories (single or 1-tap batch), Reels (3-dot menu or long-press Like), thumbnails, profile photos, comment GIFs/media, and CDN link copy
- Save Direct voice notes (`.m4a`) & original Reels audio (`.m4a`), save/upload Instants, and 24h local story cache
- Custom Storage Access Framework (SAF) folder, username subfolders, and filename timestamps

</details>

<details>
<summary><strong>7. Media Quality</strong> — High-resolution playback, uploads, and decoding</summary>

- Force max Reels playback quality, 100% JPEG photo upload quality, unlock 1440p / 60fps video uploads, and boost upload bitrate
- `ARGB_8888` image decoding, disable AV1 software decoder, anti-HDR brightness clamp, and cellular video prefetch blocker

</details>

<details>
<summary><strong>8. Appearance</strong> — Pure Black AMOLED, Theme Studio, fonts, and navigation layout</summary>

- Theme Engine & Customizer with 30 presets, per-slot hex editor, and **Pure Black AMOLED** Compose Prism support
- Custom UI & emoji `.ttf`/`.otf` fonts, bottom nav tab order/visibility/default tab customizer, classic post/reel menus, custom like burst animations, story ring sizes, share sheet emoji chips, and custom timestamp formats

</details>

<details>
<summary><strong>9. Miscellaneous</strong> — Everyday quality-of-life controls</summary>

- Long-press bio copy, Profile X-Ray card, caption & comment copy, and pinch-to-zoom on feed photos
- **Follows You** profile badge & toast, disable double-tap like, disable repost, and Like/Follow/Call/Refresh confirmation prompts

</details>

<details>
<summary><strong>10. Lock & Privacy</strong> — App/DM locks, hidden chats, and location spoofer</summary>

- Lock Instagram or Direct inbox with salted SHA-256 passcode + biometrics
- Biometric deep-link notification guard, hide specific chats, Stealth Panic Decoy Mode (long-press IG logo), and built-in GPS Location Spoofer

</details>

<details>
<summary><strong>11. Developer</strong> — Dev Options, MobileConfig editor, and traffic inspector</summary>

- Unlock Instagram Developer Options, suppress "Build Expired" dialog, and toggle **Local Instagram+**
- MobileConfig JSON import/export/reset, live API & GraphQL inspector, anti-ban rate-limit guard, disable rage-shake, and hook diagnostics

</details>

---

## Installation

### Rooted (LSPosed)
1. Download the latest **Insta Enhancer** APK from [Releases](https://github.com/irexanon/Insta-Enhancer/releases/latest).
2. Open **LSPosed Manager**, enable **Insta Enhancer**, and select **Instagram** in its scope.
3. Force-stop Instagram and launch it.

### Non-Root (LSPatch)
1. Patch a clean Instagram APK (from APKMirror) using [**LSPatch**](https://github.com/JingMatrix/LSPatch) with **Insta Enhancer** embedded or locally linked.
2. Install the patched Instagram APK alongside the **Insta Enhancer** companion app.

### Usage
- **Companion App:** Open **Insta Enhancer** to toggle features, manage Theme Studio & custom fonts, configure download folders, inspect logs, or back up/restore settings.
- **In-Instagram Menu:** **Long-press the Search icon** inside Instagram to open the floating settings sheet directly in-app.

---

## Building from Source

```bash
# Build debug APK
./gradlew :app:assembleDebug

# Run unit tests
./gradlew :app:testDebugUnitTest
```

Signed release APKs and SHA-256 checksums are automatically built and published via [`.github/workflows/release.yml`](.github/workflows/release.yml) on `v*` tags.

---

## Credits

- **Original Foundation:** Forked from [**InstaEclipse**](https://github.com/ReSo7200/InstaEclipse) by `@ReSo7200` and contributors.
- **Expanded Features, Redesign & Maintenance:** [@irexanon](https://github.com/irexanon/Insta-Enhancer).

<div align="center">
  <sub>Insta Enhancer — Released under <a href="LICENSE">LICENSE</a>. Please review <a href="DISCLAIMER.md">DISCLAIMER.md</a> before use.</sub>
</div>
