# Light Organic Maps

Light Organic Maps is an offline maps and navigation tool for the Light Phone
III. It combines the [Light SDK](https://github.com/lightphone/light-sdk)
interface with the [Organic Maps](https://organicmaps.app) engine and presents
search and guidance in the style of LightOS's built-in Directions tool.

It also implements the Light Car app protocol (`NAVIGATION`), so it can project
its map and guidance to a car head unit when
[Light Car](https://github.com/jbriones95/light-car) is installed.

## Download

The latest APK is on the
[Releases](https://github.com/jbriones95/light-organic-maps/releases/latest)
page. Open the APK on the phone to install it, or use adb:

```powershell
adb install -r light-organic-maps-0.1.12.apk
```

Release APKs are signed by the GitHub Actions release workflow with the
project's release key stored in repository secrets. Debug builds use the public
Light SDK development key. If an installed copy was signed with a different key,
uninstall it before installing this build.

## Features

- Offline vector maps, place search, background region downloads with retry
  and removal, routing and location through Organic Maps.
- Location access can be re-requested from the Home route form or Settings
  when the initial LightOS permission prompt is missed or denied.
- Driving, transit, walking and cycling routes. Transit routes list their
  walking and ride legs instead of turn-by-turn guidance.
- Spoken turn instructions with street names through the phone's Android
  TextToSpeech engine while navigating, with a Voice guidance setting.
- Favorite places pinned above recent destinations, with one-tap stars on
  search results and the map.
- Background navigation and Light Car projection through a location foreground
  service, keeping location updates and guidance running with the screen off.
- Directions-style screens for the route form, search, recents, offline maps,
  route details, navigation, turn steps and the map.
- A Light Car endpoint that shows map frames and guidance on the car screen,
  accepts car search and map gestures, and starts navigation from a result.

## Screens

The map opens as its own page from the route form and planning screens, and
expands inline during guidance so it appears without leaving the driving
screen.

| Screen | Contents |
| --- | --- |
| Home | Route form with current location, destination, mode of transportation, Settings, `START` and Map |
| Mode | Driving, Transit, Walking or Bicycling |
| Route | Planning percentage, then `START` or retry/cancel; transit routes list the legs |
| Navigating | Current turn, next two turns, destination, and Map / summary / Steps |
| Steps | Full turn list ending at the destination |
| Map | Map canvas with attribution, place or route details, and contextual actions |
| Search | Light's search keyboard and results with distances |
| Recents & favorites | Favorite places pinned at the top, then recent destinations with star toggles and Clear |
| Offline maps | Downloaded leaf areas with removal, and region search with download progress |
| Settings | Location access, Offline maps, Recents & favorites, Voice guidance, Distance units, Map tone and About |

## Architecture

```
+---------------------------------------------------------------+
| tool (Light SDK sandbox)                                      |
|   MapsHomeScreen (Compose + Light UI)   MapsCarApp (handler)  |
+------------------------------+--------------------------------+
                               |
+------------------------------+--------------------------------+
| maps-backend (Android library)                                |
|   OrganicMapsBackend: StateFlow<MapsSnapshot>                 |
|   search, recents, regions, routing, guidance, car commands   |
|   OrganicMapHost: shared MapView + MapController              |
+------------------------------+--------------------------------+
                               |
+------------------------------+--------------------------------+
| third_party/organicmaps                                       |
|   :om:sdk  :om:location-core  :om:world                       |
+---------------------------------------------------------------+
```

- `tool` is the Compose UI and the Light Car handler. The Light SDK plugin
  validates its sources, so it does not import Android `Context` or Organic
  Maps types directly.
- `maps-backend` wraps the Organic Maps SDK and exposes `MapsSnapshot` plus
  narrow distinct state flows (`location`, `locationStatus`, `navigation`,
  `places`, `projection`, `settings`, `searchState`, `offlineState`,
  `noticeState`) so screens only recompose for state they read.
  `OrganicMapsBackend` wires focused controllers for routing, location, offline
  regions, search, voice guidance, map style, the navigation background
  service, Light Car commands, the hidden route-step probe and car projection.
  A thread-safe latest-frame holder serves the car endpoint.
  `OrganicMapHostHolder` keeps one active `MapView` and `MapController` for the
  process; guidance expands the warm view inline rather than recreating its
  surface.
- `third_party/organicmaps` contains the Organic Maps SDK sources, engine
  assets, world maps and native libraries as local Gradle modules.

### Car map projection

`CarMapProjector` in `maps-backend` renders an Organic Maps `DisplayType.Car`
surface into an off-screen `ImageReader` at 960x540 (same logical layout as
1280x720 at 160 dpi) and publishes JPEG frames while Light Car's map page is
open. It sends the visible map rectangle to the engine so the route and vehicle
arrow stay clear of the guidance band and bottom bar. Light Car also sends the
same rectangle in the 960x540 map-frame coordinates after its center crop, so
the visible area lines up on non-16:9 and inset head-unit layouts; older hosts
fall back to the video-frame rectangle. The
`Presentation`/`VirtualDisplay` path is tried first, with a direct `Map` surface
fallback when needed. The phone and car map surfaces attach at their final
laid-out size, and the projector waits for renderer initialization before
publishing its first frame. Projection failures are surfaced in Light Car's
state `error` field, and a failed projector is released so retrying the car map
page creates a fresh instance.

The inline phone map on Home coordinates surface ownership with the car
projector in the same way as the full Map page. Each projector run also logs a
`Projection stats` line under `LightMapsCarMap` at idle pause and shutdown with
observed/published/encoded/unchanged/paced/inactive frame counts, encoded byte
average and maximum, encoded/published frame rates, idle pauses, active time,
and the normalized visible viewport. These counters carry no location or user
content.

To keep projection inexpensive in the background, the virtual display is
requested at 10 fps and frames are encoded on a worker thread with reused
buffers after comparing incoming pixels with the last published frame. Identical
frames skip JPEG encoding, frame publishing and revision increments. Navigation
and gestures target 200 ms or less (5 fps at the display refresh), live location
following targets 250 ms, and a static map drops to a 1 s keep-alive before
pausing the native renderer; movement, gestures or route changes resume it. The
latest frame and publication counter are thread-safe, and projector teardown
waits for the encoder off the main thread. The latest frame is kept outside the
main UI state, and Light Car's state replies are marshalled on a reply thread.
When the client sends its known `map_revision`, unchanged bytes are omitted from
the reply. Unbinding Light Car stops the projector and foreground service when
navigation is not active.

### Organic Maps integration

`third_party/organicmaps` is based on upstream tag `2026.12.23-1-android`.
The engine assets, world maps and `liborganicmaps.so` binaries for `arm64-v8a`
and `x86_64` match that release. See `third_party/organicmaps/README.md` for
provenance and licence details, and `docs/SDK_DELTA.md` for local SDK and
Organic Maps patches and their upgrade checks.

Local changes include:

- A route probe reads every turn from the native router for the Steps page and
  upcoming-turn display, then rebuilds the route for guidance. Moving routes
  and slow auto-start routes skip that second build so live guidance starts as
  soon as the route is ready; their Steps page shows the live next turn and
  arrival. Transit routes skip the probe and are shown as walking and riding
  legs.
- Native `Distance` values are converted to metres before formatting.
- A Distance units setting chooses kilometres or miles; it defaults from the
  phone locale, persists across launches, and reformats route summaries,
  guidance, steps, transit legs and the projected speed pill.
- The tool supplies the unit strings Organic Maps resolves through JNI.
- `MapView(Context, DisplayType)` is exposed for the car renderer, and the
  transit route info exposes its total distance and units. The SDK manifest
  declares the TextToSpeech service query for voice guidance.

### Light Car integration

With Light Car installed, Maps appears on its projected launcher. The car page
shows map frames behind a guidance band, runs address search from the car
keyboard, selects a result and starts guidance, and forwards map gestures to
Organic Maps. Light Car draws minus/plus zoom buttons on the bottom-left of the
map page (mirroring the speed pill) and sends them through `map_scale`.

| Light Car command | Maps action |
| --- | --- |
| `project_start` / `project_stop` | Start or stop publishing map frames |
| `search` + `text` | Offline place search; up to 8 results |
| `select_result` + `item_index` | Select a result, plan a route and start guidance |
| `toggle` / `play` / `pause` | Start or stop guidance, or plan the selected destination |
| `next` / `previous` | Cycle recent destinations when not navigating |
| `map_scroll` / `map_scale` | Pan or pinch-zoom the map |
| `map_locate` | Recenter or cycle location mode |
| `map_viewport` | Set the visible map rectangle from the car layout (optional `map_frame_*` fields account for the car's crop) |

Map frame fields (`map_image`, `map_revision`, `map_mime`, `speed_mps`,
`speed_limit_mps`, `distance_unit`), guidance text (`title`, `subtitle`,
`album`) and the structured turn direction (`maneuver`) are described in the
Light Car protocol documentation. `distance_unit` is `km` or `mi` and lets the
projected speed pill follow the Distance units setting. State requests and commands may include `map_known_revision`;
when it matches `map_revision`, the reply omits the unchanged `map_image` bytes.
`map_viewport` keeps the original `map_left`/`map_top`/`map_right`/
`map_bottom` video-frame fields and adds optional `map_frame_left`/
`map_frame_top`/`map_frame_right`/`map_frame_bottom` in the map image frame.
The endpoint accepts protocol messages only from the Light Car package
(`dev.jbrio.lightcar`); other UIDs are ignored and logged.

## Build

Requirements: JDK 17 or 21, Android SDK Platform 37 and Android build-tools 36.0.0.
Set `ANDROID_HOME` or add a `local.properties` file pointing at the SDK.

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-21.0.11.10-hotspot'

# Unit tests
.\gradlew.bat :maps-backend:testDebugUnitTest :tool:testDebugUnitTest

# Release APK
.\gradlew.bat :tool:assembleRelease

# Debug APK
.\gradlew.bat :tool:assembleDebug
```

Debug APKs are installed with `adb install -r`. The build has no network APK
upload task; releases are built and verified only in GitHub Actions.

The APK is written under `tool/build/outputs/apk/`. It is large because it
contains the Organic Maps engine for two ABIs, the world maps and the Light
SDK libraries. The 32-bit x86 and ARM slices are excluded in
`tool/build.gradle.kts`.

Debug and local release builds use the public Light SDK development key.
Published release APKs are built and signed only by the GitHub Actions workflow
in `.github/workflows/release.yml` using the repository signing secrets. The
workflow fails when the release keystore is missing, verifies that the APK
certificate SHA-256 matches the configured release signer, and checks that the
APK package id, `versionCode` and `versionName` match `tool/lighttool.toml` and
the release tag before publishing. The public development key is not an access
boundary; signing the Light Car endpoint relies on the package check above.
Local release builds without signing secrets are for development only and must
not be published.

## Privacy

- No accounts, analytics, ads or tracking.
- Search, routing and rendering run on-device through Organic Maps.
- Network access is used by Organic Maps for region downloads, map updates and
  A-GPS when allowed.
- Recents and favorites are stored in the tool's private preferences,
  excluded from Android cloud backup and device-to-device transfer. Favorites
  stay pinned at the top of Recents & favorites, and Clear only clears recents.
- Logs omit search text, coordinates and guidance instructions.
- Location access is requested through Light's permission prompt and is
  optional. A persistent notification is shown while navigation or the Light
  Car map projection is active.

## Limitations

- Voice guidance uses the Android TextToSpeech engine and voice installed on
  the phone. On Light Phone III this is the Light Speech engine with its English
  voice model. Guidance is also visual on the phone and car screen. While Light
  Car is projecting, voice guidance is captured as media speech and played
  through the car while phone media output is muted.
- The car map is a JPEG frame stream over the Light Car protocol, not a native
  surface handoff.
- Detailed search and routing need the relevant offline region.
- Transit routing depends on the transit data in Organic Maps for the
  downloaded region and is shown as steps, not live guidance.
- The car map page needs location permission to be granted to Maps.
- The Light Car app protocol is unauthenticated and intended for local,
  trusted tools.

## Licence and attribution

The Light SDK code in this repository is MIT-licensed; see `LICENSE`. The
Light Organic Maps tool is released under GPL-3.0; see `tool/LICENSE`.
Organic Maps is Copyright (c) Organic Maps contributors and licensed under the
Apache License 2.0. Map data is (c) OpenStreetMap contributors under the Open
Database License. Bundled map files and engine assets use the Organic Maps
Binary Data License. See `NOTICE` and `THIRD_PARTY_NOTICES.md` for details.

The map page shows OpenStreetMap and Organic Maps attribution, and the About
page lists credits.

## Verification

See [`docs/VERIFICATION.md`](docs/VERIFICATION.md) for test commands, test
coverage and manual checks.
