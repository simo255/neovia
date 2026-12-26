<div align="center">

# Neovia

**A cinema-grade Android TV launcher — calm, fast, and built for the remote.**

<img src="docs/assets/scene-libre-home.png" alt="Neovia Scène Libre home screen on Android TV with full-bleed artwork, ratings, weather, glass app strip, and 4-pill dock" width="100%">

<br>

**Native Java** · **Android TV 8+** · **English &amp; French** · **Optional accounts** · **Zero telemetry**

[Install](#quick-start) · [Interface](#the-interface) · [Features](#what-it-does) · [Debloat &amp; Restore](#debloat-and-restore) · [Privacy](#privacy) · [Docs](docs/README.md)

</div>

---

Neovia is a personal Android TV launcher built on [CleanYourTV](https://github.com/Gathin23/cleanyourtv). It pairs the **Scène Libre** smoked-glass interface with Nuvio / Stremio resume, live **Nuvio + IPTV** channel launching, Watchly catalogs, and CleanYourTV's reversible debloat toolkit.

## The Interface

One unified theme — **Scène Libre**: OLED obsidian (`#06080C`), smoked glass surfaces, alabaster white focus (`#F8FAFC`), no neon accents, and no cluttered format badges.

Everything hangs off a **4-pill floating dock** with deterministic D-pad navigation:

> **Accueil** · **Reprendre** · **Tendances** · **Chaînes TV**

| **Tendances** | **Chaînes TV** |
| :---: | :---: |
| <img src="docs/assets/scene-libre-trending.png" alt="Tendances view with inline ratings, synopsis, posters, app strip, and 4-pill dock" width="100%"> | <img src="docs/assets/scene-libre-channels.png" alt="Chaînes TV view displaying only live Nuvio+IPTV channels" width="100%"> |
| Title preview, inline ratings (IMDb, TMDB, Metacritic, Letterboxd), one-line synopsis, and crisp poster carousel. | Live **Nuvio + IPTV** channels only — no movies, no series, no third-party rows. Selecting a channel opens it directly. |

<p align="center"><sub>Captured on an onn Streaming Device 4K Pro running Android TV 12. No account identifiers, location labels, or network details.</sub></p>

## What It Does

- **Scène Libre Home** — Full-bleed hero artwork, clean **Films / Séries** toggle, live clock and optional two-day weather forecast from the [Weather add-on](addons/weather/README.md).
- **Always-visible app strip** — Your top apps sit right above the dock, with **Toutes les applis** one press away.
- **Continue &amp; Progress (`Reprendre`)** — Pick up movies and episodes where you left off with remaining time and progress bars.
- **Discovery &amp; Trending (`Tendances`)** — Browse Cinemeta and Watchly catalogs with local taste filtering and optional MDBList / TMDB ratings.
- **Live IPTV (`Chaînes TV`)** — Syncs strictly from `com.nuvio.livetv` (`nuvio://livetv/`). Handles Nuvio + IPTV 1.2.0 cold-start deep links automatically so clicking a channel starts live playback instead of stopping at the app home screen.
- **Smooth &amp; lightweight** — Plain Java, AndroidX `RecyclerView`, bounded image decoding, idle holder warmup, and reduced-motion support.
- **Bilingual** — English and French throughout Neovia's interface (plus inherited upstream translations).

## Quick Start

**Requirements:** Android 8.0+ (`minSdk 26`), JDK 17, Android SDK platform 34 (`build-tools 34.0.0`), and `adb`.

```sh
git clone --branch main https://github.com/simo255/neovia.git
cd neovia/launcher
./gradlew assembleRelease
```

On Windows, run `gradlew.bat assembleRelease` (set `JAVA_HOME` and `ANDROID_HOME` first).

To install and verify locally:

```sh
adb connect <tv-ip>:5555
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell am start -n com.gathin.tvhome/.MainActivity
```

> **Next steps:** [Connect accounts](PERSONALIZATION.md#build-and-try-the-launcher) · [Set up Watchly](docs/watchly.md) · [Customize options](PERSONALIZATION.md#customize)

The Android package stays `com.gathin.tvhome` for seamless upgrade compatibility.

## Debloat and Restore

CleanYourTV's reversible cleanup tools remain built into the repo. Always back up first, disable rather than uninstall, keep essential system services enabled, and close ADB afterwards.

| Goal | Guide / Tool |
| :--- | :--- |
| Full safety procedure | [PROMPT.md](PROMPT.md) |
| Tested TV debloat lists | [examples/README.md](examples/README.md) · [Supported TVs](UPSTREAM.md#supported-tvs) |
| Inspect a TV &amp; take screenshots | [`tools/tv.py`](tools/tv.py) |
| Disable packages (with restore record) | [`tools/disable.sh`](tools/disable.sh) · [`tools/disable.ps1`](tools/disable.ps1) |
| Restore packages &amp; settings | [`tools/restore.sh`](tools/restore.sh) · [`tools/restore.ps1`](tools/restore.ps1) |
| Complete upstream tool reference | [UPSTREAM.md](UPSTREAM.md#doing-it-by-hand) |

## Privacy

- **Opt-in connections.** Catalogs, Stremio resume, ratings, and weather only run when configured.
- **On-device encryption.** Session keys and API keys stay encrypted in Android Keystore.
- **Zero telemetry.** No analytics, no tracking, no background polling outside active Home refresh windows.
- **Clean repository.** No accounts, tokens, playlists, device IPs, backups, or private configs are bundled.
- **Local feedback.** Marking a title *Not interested* stays on the device. Optional positive/watched sync writes only to your own connected account — never to Trakt.

See [docs/recommendations.md](docs/recommendations.md) and [docs/watchly.md](docs/watchly.md) for full details.

## Repository Map

| Path | Description |
| :--- | :--- |
| [`launcher/`](launcher/) | Neovia Android TV app (`com.gathin.tvhome`). |
| [`docs/`](docs/README.md) | Setup, Watchly, recommendations, and troubleshooting guides. |
| [`addons/`](addons/README.md) | Optional companion apps (including [Weather](addons/weather/README.md)). |
| [`themes/`](themes/README.md) | Legacy/configurable JSON theme definitions. |
| [`tools/`](UPSTREAM.md#doing-it-by-hand) | Reversible debloat, backup, restore, and diagnostic scripts. |
| [`examples/`](examples/README.md) | Community-tested TV debloat lists. |
| [`UPSTREAM.md`](UPSTREAM.md) | Inherited CleanYourTV documentation and reference tables. |

## Credits &amp; License

Built on **[CleanYourTV](https://github.com/Gathin23/cleanyourtv)** (formerly *tv-vibehack*) by **Gathin23 and contributors**. Original authorship, safety tooling, and upstream docs live in [UPSTREAM.md](UPSTREAM.md).

- License: [MIT](LICENSE)
- Font: Outfit — [SIL Open Font License](launcher/FONT-LICENSE-OFL.txt)
- Stremio, Watchly, and Nuvio are independent services; Neovia is not an official client of any of them.
- Contributing: [CONTRIBUTING.md](CONTRIBUTING.md) · Coding agents: [AGENTS.md](AGENTS.md)

---

<p align="center">
  <sub>Upstream documentation in other languages: <a href="README.ja.md">日本語</a> · <a href="README.vi.md">Tiếng Việt</a> · <a href="README.zh-CN.md">简体中文</a></sub>
</p>
