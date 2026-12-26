# Neovia setup and personalization

Neovia is a customizable Android TV launcher built on [Gathin23/cleanyourtv](https://github.com/Gathin23/cleanyourtv), previously
**tv-vibehack**, with personalized recommendations on a clean Android TV home screen.
The recommendation integration has been tested on an **onn Streaming Device 4K Pro, Android TV 12**.
Other firmware needs its own compatibility check.

Cette version ajoute la connexion Nuvio (Reprendre, Bibliothèque et catalogues d’extensions synchronisés), un dock de sept applications modifiable
avec la télécommande, un menu rapide et un indicateur VPN. Chaque utilisateur connecte son
propre compte : aucun compte, historique personnel ou lien privé n'est inclus dans le code.

The app is named **Neovia**. Its Android package remains `com.gathin.tvhome` so updates with
the same signing key keep the existing installation and private app data. The cinema theme remains
in `themes/nocturne/` for compatibility with existing setups.

Current recommendations use your connected **Nuvio** account (tested target: **Nuvio+IPTV**, `com.nuvio.tv`,
with fallback to `com.nuvio.app` and `com.nuvio.tv.launcher`). Stremio and Watchly integrations have been
removed from Neovia.

## What Neovia adds

- **Nuvio Continue / Reprendre**: opt-in QR TV sign-in to your Nuvio account via `https://nuvio.tv/tv-login`
  (Supabase backend `https://api.nuvio.tv`). Resume movies and series with progress, remaining minutes and
  direct stream launch extras into Nuvio+IPTV. A Coming next view lists dated upcoming episodes for up to
  eight recently watched/followed IMDb series checked per refresh. Session tokens are encrypted using
  Android Keystore (`AES/GCM`); disconnecting deletes this launcher's session and local Nuvio caches
  (as well as any legacy Stremio cache files). Select **Continue → Connect Nuvio**, scan the QR with your
  phone and approve on Nuvio's site.
- **Nuvio Library / Bibliothèque**: Movies and TV shows synced from your Nuvio account library.
  OK opens the title directly in Nuvio (`nuvio://detail/{type}/{id}`).
- **Nuvio Catalogs / Catalogues Nuvio**: pulls non-search catalogs from your enabled, synced Nuvio addons
  (excluding Cinemeta, which powers New releases and Trending). Local positive-viewing preferences refine
  ordering.
- **Trending / Tendances**: public **Popular** movie/show catalogs from official Cinemeta,
  identified on screen and independent of your account history.
- **New releases / Nouveautés**: official Cinemeta catalogs for the current year and two previous years,
  deduplicated and ordered by known release date. Upcoming and undated entries are excluded.
  For shows this means their premiere, not a new season of an older show.
- **Simple recommendation shelf**: one control row and a full-width poster row, without a side
  summary or year selector. Trending automatically retains only the current release year and two
  previous years (2024–2026 in 2026). Nuvio Library and Nuvio Catalogs keep all valid years.
  The header and catalog menu show Continue, Library, Nuvio Catalogs, New releases and Trending;
  older saved TV/Google TV selections return to Continue without renumbering stored source IDs.
- **Positive-only viewing preferences**: a confirmed completed series is a positive example;
  unfinished viewing stays neutral. Hold OK for More like this, Not interested, Finished or Undo.
  Preferences remain private and refine Nuvio Catalogs/New releases, with a small diversity pass.
  Manual hidden/seen choices are explicit.
- **Automatic watched exclusions**: with Nuvio connected, returning Home refreshes Nuvio watched history
  and removes watched movies and completed series from Nuvio Catalogs, Discover and Trending.
  Optional **Home catalogs → Sync watched choices to Nuvio** pushes explicit watched/finished choices
  back to your Nuvio account. "More like this" and "Not interested" remain local.
- **Optional TMDB enrichment**: public recent candidates with IMDb mappings join New releases when
  the user's own private TMDB API read token is configured. Cinemeta remains usable without it.
- **Optional weather on Home**: a compact today/tomorrow band with daily highs/lows, conditions and
  precipitation probability when available, from this fork’s separate weather
  add-on, with dated saved readings when offline. Enable the private theme’s `home_weather` option;
  both apps must be signed with the same key. No city or coordinates are included in the launcher.
  The summary stays visible under the date and shows unavailable forecasts explicitly.
  It is informational, with no click action or remote focus; open Weather from the apps for settings.
- **Wallpaper controls**: the picture button on apps-first Home and **Quick menu → Wallpaper** offer
  Next wallpaper, Keep this one and Resume rotation. Keep persists across restarts; Next also works
  while a wallpaper is kept. Resuming advances once and restores the theme’s rotation interval.
- **Seven dock slots on one row**, with an editor controlled by the remote. Hold OK on an app
  to reorder, pin, remove or hide it. Hidden apps can be shown again from the menu.
- **Optional Nocturne cinema UI** with a solid background, title details, a larger poster strip, blue source indicators,
  a frameless app dock, restored poster focus and side menus. Available short synopses appear below the
  title; hold OK retains the classification menu. Enable `themes/nocturne/config.json`.
- **Optional apps-first Home (2.37)**: enable `apps_first_home` with Nocturne and the dock row.
  With uniform icon tiles enabled, favorite icons are enlarged on the main Home; the remaining-app grid keeps its normal icon size.
  Home shows favorite apps and the wallpaper; Down from favorites or a click on its bottom button
  opens recommendations directly with a poster selected. Up from the posters reaches the tabs.
  Down through the posters reaches All apps, which shows the remaining apps.
  Up and Back return through these levels; Home returns to favorites. The default layout is unchanged.
- **Quick menu** for recommendations, dock editing, network, Bluetooth pairing, sound,
  applications, an optional VPN app, inputs and system settings.
- **VPN indicator** from Android's VPN transport state, hidden while inactive in Nocturne. Optional country
  comes from the configured VPN application's ongoing connection notification, with explicit Android notification
  access via **Quick menu > VPN location**. Recognized English/French titles are supported; unknown formats or
  missing permission show VPN status alone. This is the app-advertised country, without an IP lookup, disk cache
  or account access. Nocturne uses rounded app banners with a subtle border and round header buttons.
  Apps without a usable banner keep an icon fallback. Uniform icon tiles remain an optional theme choice.
- **French and English**, cached catalogs/posters, finite network limits and no background catalog service.

The shelf is optional: without private configuration it stays hidden unless you explicitly select
public Trending or New releases from the menu. Watchly supplies private candidates and local positive
preferences can refine their ranking. Optional explicit-choice sync can write positive/watched choices
to Stremio; it does not report playback or write to Trakt.

This branch integrates upstream through `cc4c7c59`, including themes, adaptive tile sizes, module
cards, improved focus animation, remote navigation fixes and additional translations.
Version 2.35 selectively ports upstream wallpaper memory release, key-helper recovery with concurrent-change
checks, remote action targets, package-name launches, input targeting, App info availability and uniform icon
tiles. It preserves the private recommendation and Nocturne code; it does not merge upstream wholesale.
Version 2.36 displays JSON-encoded genres as readable labels, including in saved catalogs.
The VPN capsule uses upstream's network pill; Nocturne hides it while inactive and optionally adds the
country from the configured VPN app notification. Upstream keeps its reference launcher free of content feeds;
this fork deliberately takes a different direction. Original authorship and MIT licensing remain.

## Build and try the launcher

Requires JDK 17, Android SDK platform 34/build-tools 34.0.0, Python 3.9+, and official Android
platform-tools (`adb`). The launcher requires Android 8.0 or later; other devices are unverified.

```sh
git clone --branch main https://github.com/simo255/neovia.git
cd neovia/launcher
./gradlew assembleDebug
```

On Windows, use `gradlew.bat assembleDebug`. Set `JAVA_HOME` and `ANDROID_HOME` to your installed
JDK and SDK. A debug build is required for the current private-configuration tool.

Enable developer options and USB/network debugging on your own TV, then authorize this computer
when prompted on the TV. From the repository root:

```sh
adb connect YOUR_TV_IP:5555
adb -s YOUR_TV_IP:5555 install -r launcher/app/build/outputs/apk/debug/app-debug.apk
adb -s YOUR_TV_IP:5555 shell am start -n com.gathin.tvhome/.MainActivity
```

These commands open the launcher for a trial. To select it as Home afterwards:

```sh
adb -s YOUR_TV_IP:5555 shell cmd package set-home-activity --user 0 com.gathin.tvhome/.MainActivity
```

Firmware behavior varies. Record your original Home component before changing it so you can
restore it with the same command. Package disabling and idle/power changes are separate device
operations; they are not performed by this launcher or its recommendation setup tool. The legacy
debloat/install scripts and model examples are inherited from upstream and need review for your TV.

Updating an existing install requires the same signing key. Build from your original development
environment if you want to preserve its app data; an APK signed by a different key will not update it.

## Connect Nuvio

Select **Continue → Connect Nuvio** (or **Menu → Home catalogs → Connect Nuvio**), scan the QR code
on your phone (or open the shown `https://nuvio.tv/tv-login` link and enter the code), and approve the
sign-in. Neovia exchanges the code for an encrypted Nuvio session, refreshes JWTs automatically, and
syncs Continue Watching, Library, watched history, and enabled catalog addons from profile 1.

Choices stay local by default. Optional **Home catalogs → Sync watched choices to Nuvio** sends
saved and future explicit watched/finished choices to Nuvio. Hidden and "More like this" choices stay
local. All poster and resume actions target **Nuvio+IPTV (`com.nuvio.tv`)** first, falling back to
`com.nuvio.app` and `com.nuvio.tv.launcher`.

## Customize

The optional `themes/nocturne` theme provides a dark, readable Home layout: complete posters,
larger two-line titles, opaque caption panels, visible app names and a white focus outline.
Sources and categories share one navigation row. Refresh and Nuvio disconnect remain in
**Menu → Home catalogs**; an unconnected Nuvio view shows a large explanation and Connect button.
Up from a poster returns to the active source, Down returns to the dock, and another Down opens
the app grid. The `refined_home` switch is off for other themes.

The starter dock lists Nuvio+IPTV, YouTube, Prime Video and Netflix, with capacity for seven apps.
Choose any installed apps and their order from the TV; no device owner's favorites are bundled.
Missing applications are skipped. Use **Menu → Edit dock**, or hold OK on an app tile, to choose
your own order. Removing an app from the dock leaves it in the grid; hiding affects this launcher
only. Preferences survive restarts and updates.

Defaults live in
[`config.xml`](launcher/app/src/main/res/values/config.xml). Upstream's [themes](themes/README.md)
can overlay those defaults without rebuilding; saved dock edits take precedence over theme dock
defaults. Tiles automatically fit the configured column count. The quick menu's VPN shortcut uses
`vpn_app` (empty by default); the VPN status badge works independently of the VPN provider. Bluetooth pairing on
Android 12+ requests Nearby devices permission before opening the system pairing screen.

The catalog shelf shrinks to the space above the dock when a theme leaves grid rows visible.
If there is insufficient room, it stays hidden so the grid remains usable. Module cards and
the upstream input/Home accessibility helpers remain optional; pulling this code does not enable
services, change the device's default Home or install an APK.

## Compatibility and validation

The dock editor, VPN indicator, Stremio/Trakt catalogs, app channels and Termux-driven capture were
exercised on Android TV 12. The latest upstream merge also builds and passes its JVM and Python
tests. Other devices, firmware versions and streaming-app playback paths are not universally verified.
Each user supplies their own private account connection. No viewing history, device backup, ADB key,
capture, account export or private URL is bundled. See [upstream integration](docs/upstream-sync.md)
for build details and limits.

## License and credits

MIT, see [LICENSE](LICENSE). Based on the launcher and tooling by
[Gathin23 and contributors](https://github.com/Gathin23/cleanyourtv).
The Outfit typeface uses the [SIL Open Font License](launcher/FONT-LICENSE-OFL.txt).
Stremio and Trakt remain independent services; this fork is not an official client of either.

### Motion and image refresh

With Animations enabled, Nocturne uses restrained focus zooms and short page/title slides. Repeated
navigation cancels the previous transition; reduced motion keeps short focus feedback without page slides.
Poster metadata refreshes retain decoded artwork and update only changed cards. Cancelled image requests
without artwork can retry; recycled cards reject old image completions. Film/series selection remains click-only.

Apps-first page changes retain the measured recommendations layout and restore the previously selected
app without a temporary weather focus. Stale page-focus requests are cancelled when pages change.
A bounded pool prepares empty app holders after an idle interval, pauses with the activity, and performs
no artwork decoding. Collapsing the favorites row updates only the affected holders. These changes reduce
synchronous layout work; they are not a guarantee of a constant frame rate on every TV.
