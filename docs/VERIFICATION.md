# Verification

These commands were run from the repository root with JDK 21 and Android SDK
Platform 37. Use `./gradlew` instead of `gradlew.bat` on Linux or macOS.

## Build and unit tests

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-21.0.11.10-hotspot'
.\gradlew.bat :sdk:client:testDebugUnitTest :maps-backend:testDebugUnitTest :tool:testDebugUnitTest :tool:assembleDebug
```

Result: `BUILD SUCCESSFUL`, 208 tests, 0 failures or errors (`sdk:client` 121,
`maps-backend` 64, `tool` 23).

| Suite | Tests | What it covers |
| --- | --- | --- |
| `MapsModelsTest` (`maps-backend`) | 17 | Distance and duration formatting, native `Distance` unit conversion, route summaries, transit distance/leg formatting, profile cycling, place details, and Light Car command planning including the supported command set |
| `MapsStateSplitTest` (`maps-backend`) | 5 | Narrow snapshot slices carry their fields, and location, guidance, preference, projection or projection-error updates leave unrelated slices unchanged |
| `CarMapProjectorStatsTest` (`maps-backend`) | 2 | Projection frame/byte/rate/viewport counters, summary output, active-time accumulation and reset between runs |
| `CarMapPacingTest` (`maps-backend`) | 5 | Navigation, gesture, live-follow and idle frame pacing, pulse deadlines, and the idle-pause grace period for projected map frames |
| `CarMapInputPolicyTest` (`maps-backend`) | 3 | Bounds, non-finite checks and minimum-size checks for Light Car map scroll, scale and viewport input |
| `PlaceCodecTest` (`maps-backend`) | 5 | Versioned favorites/recents encode/decode, arbitrary text, limits, legacy unversioned data, corrupt lines and empty places |
| `PlaceCollectionsTest` (`maps-backend`) | 4 | Favorite toggle/trim, recent ordering/deduplication and recent cycling |
| `PlaceStoreTest` (`maps-backend`) | 4 | Favorites/recents persistence, reload, limits, recents-only clear and legacy storage upgrade |
| `CarCommandControllerTest` (`maps-backend`) | 4 | Unsupported car commands, direct projection/result commands, route start/stop from car buttons and recent cycling |
| `VoiceGuidanceControllerTest` (`maps-backend`) | 3 | Persisted voice choice loaded into state, preference/snapshot/engine updates on change, and silence while disabled |
| `RouteProbeSamplerTest` (`maps-backend`) | 6 | Thinned route-probe sampling, cumulative distances, step-interval selection and probe timing budgets |
| `RouteProbeResultPolicyTest` (`maps-backend`) | 4 | Complete vs incomplete probe step assembly and cache eligibility |
| `RouteProbeCacheTest` (`maps-backend`) | 2 | Cache key sensitivity and bounded eviction |
| `ManeuverIconTest` (`tool`) | 2 | Structured turn arrows overriding conflicting street names, with title fallback for restored routes |
| `MapsCarAppTest` (`tool`) | 16 | Mapping `MapsSnapshot` to the Light Car state bundle: idle, search, results, route, transit, navigation and error states, projected map frames and projection errors, maneuver keys and search items |
| `NavigationStepsUiTest` (`tool`) | 5 | Driving page manoeuvres, upcoming turns from the captured step list, hiding upcoming steps after arrival, and transit leg details |
| `sdk:client` suite (including `LightCarCallerPolicyTest`) | 121 | Existing SDK audio, NFC, USB and alert tests, plus the Light Car caller allowlist |

```powershell
.\gradlew.bat :maps-backend:lintDebug :tool:lintDebug :sdk:client:lintDebug
```

Lint succeeds. The release APK is built, signed and verified only by the GitHub
Actions workflow in `.github/workflows/release.yml`. The workflow requires the
`LIGHTMAPS_KEYSTORE_BASE64`, `LIGHTMAPS_KEYSTORE_PASSWORD`,
`LIGHTMAPS_KEY_ALIAS`, `LIGHTMAPS_KEY_PASSWORD` and `LIGHTMAPS_SIGNER_SHA256`
repository secrets, decodes the keystore into the runner temp directory, runs
the `sdk:client`, `maps-backend` and `tool` tests and lint, and builds with
`-PlightMaps.requireReleaseSigning=true`. It verifies the APK signer SHA-256,
package id, `versionCode` and `versionName` against `tool/lighttool.toml`, and
that the release tag matches `versionName`, before publishing with
`.github/release-notes/<version>.md` when present. Local release builds without
those environment variables fall back to the public development key and are for
development only.

- Release 0.1.5: GitHub Actions run `51887433776` built the APK with the
  `LIGHTMAPS_*` signing secrets, verified the v3 signer certificate SHA-256
  against `LIGHTMAPS_SIGNER_SHA256` and the package metadata
  (`dev.jbrio.lightmaps`, versionCode 6, versionName 0.1.5) against the tag,
  then published `light-organic-maps-0.1.5.apk` (130,704,590 bytes) with
  `.github/release-notes/0.1.5.md`. The signer is
  `CN=Light Organic Maps Release, OU=Light Organic Maps, O=Light Organic Maps, C=US`.

The debug APK is written to `tool/build/outputs/apk/debug/tool-debug.apk`
(about 188 MB). It is large because it bundles the Organic Maps native engine
for `arm64-v8a` and `x86_64`, the world maps, fonts and symbols, and the Light
SDK debug dependencies. The 32-bit x86 and ARM slices are excluded in
`tool/build.gradle.kts`.

## State split, measurements and limits

- `OrganicMapsBackend.kt` is now 583 lines (496 non-blank), down from 1,487
  lines at the start of this pass. Routing, location lifecycle, offline
  regions, search, voice guidance, map style, background service, car commands,
  route probing, places and car projection each live in a focused controller
  under `maps-backend`.
- The full `MapsSnapshot` flow remains for the car endpoint and compatibility.
  The phone screens collect only the narrow flows they read: `projection`,
  `navigation`, `places`, `searchState`, `offlineState`, `noticeState`,
  `locationStatus` and `settings`. Before this split, 9 `collectAsState()` sites
  across 3 tool files collected the full state; now no Compose screen collects
  the full snapshot and 20 reads use narrow slices. `MapsStateSplitTest` checks
  that location or guidance changes do not alter the unrelated slices.
- Light Car on LP3 was relaunched after installing this build: it discovered
  `Maps (dev.jbrio.lightmaps, NAVIGATION)`, bound to the app service and
  connected, with no `Rejected Light Car message` logs. The service record
  showed caller `dev.jbrio.lightcar` (uid 10175).
- The 0.1.4 debug build (versionCode 5) was installed on LP3; About shows
  `Version 0.1.4` and Light Car rebound to the updated service. These audit
  changes were verified with JVM tests and lint; no new device build was made.
- Audit fixes: projected frame publication uses an atomic counter, renderer
  readiness time is shared safely with the frame worker, and encoder teardown
  joins off the main thread. `map_viewport` accepts optional map-frame
  coordinates and validates them; older hosts still use the video-frame fields.
  Search text, coordinates and guidance text are no longer logged. The merged
  manifest has `allowBackup="false"` with explicit extraction rules excluding
  shared preferences. The trust-all network APK upload task was removed;
  debug installs use `adb install -r`.
- Companion Light Car patch: its map destination crop and viewport use one
  center-crop geometry, fixing a horizontal stretch and aligning the optional
  map-frame viewport on wide, tall and inset layouts. `ProjectedMapInputTest`
  covers the crop mapping and `CarAppRegistryTest` covers the eight-field
  viewport command. It was verified with the `sdk:client` and `tool` unit
  tests in a clean detached worktree at `26ef691`; the main Light Car working
  tree had unrelated in-progress edits and was left uncommitted.
- Next slice: projection failures (initialization, Presentation/raw surface
  failure, no first frame) are stored in `carProjectionError`, shown by Light
  Car, and the failed projector is released so the next `project_start`
  recreates it. Home's inline map now coordinates `onMapScreenShown/Hidden`
  with the car projector. The five-second guidance fallback poll refreshes
  while navigating even when location is marked active. Each projector logs a
  compact `Projection stats` line at idle pause and stop for the remaining
  frame-cadence and JPEG-size measurements.
- Device UI smoke on LP3: the home form, mode page (selected Transit and
  Walking, then restored Driving), Settings, Map tone page and Map page all
  opened and returned normally, with no crash-buffer entries.
- CPU samples on LP3 (`/proc/<pid>/stat` over 10 s) with the Maps route form
  visible: 19.3% of one core before the state/UI split and 17.3% afterward.
  These are single informal samples on the phone UI with the map view warm and
  Light Car polling; they are not the projected-map acceptance measurement.
- Not yet verified: live projected frames, parked idle-pause CPU, follow and
  navigation frame cadence, and car search/select/step-probe on a Light Car
  map page or head unit, including cross-aspect viewport alignment. Capture
  `LightMapsCarMap` `Projection stats` lines at idle and shutdown for the
  cadence/byte/viewport measurements. On-device recomposition counters were
  not captured; use Compose Layout Inspector or a temporary counter if
  profiling again. Release builds are produced by GitHub Actions.

## Manifest and APK contents

Check the generated Light Car endpoint in the built APK:

```powershell
aapt2 dump xmltree --file AndroidManifest.xml tool/build/outputs/apk/debug/tool-debug.apk
```

The manifest should contain an exported service with this shape:

```text
E: service
  A: android:name="com.thelightphone.sdk.car.LightCarAppService"
  A: android:exported=true
  E: intent-filter
    E: action
      A: android:name="dev.jbrio.lightcar.action.APP"
  E: meta-data
    A: android:name="dev.jbrio.lightcar.protocol"
    A: android:value=1
  E: meta-data
    A: android:name="dev.jbrio.lightcar.kind"
    A: android:value="NAVIGATION"
```

That is the service, action and metadata contract Light Car's app discovery
looks for. The merged application element also sets `android:allowBackup="false"`,
`android:dataExtractionRules="@xml/light_maps_data_extraction_rules"` and
`android:fullBackupContent="@xml/light_maps_backup_rules"`; the rules exclude
shared preferences from cloud backup and device transfer.

The APK should also contain:

```text
lib/arm64-v8a/liborganicmaps.so   ~15.9 MB
lib/x86_64/liborganicmaps.so      ~16.7 MB
assets/World.mwm                  ~54.5 MB
assets/WorldCoasts.mwm             ~7.9 MB
```

## Manual checks

The unit tests run on the JVM. Earlier builds were also checked on a Light
Phone III (Android 14) and an emulator; repeat these checks before a release.

Phone:

1. Install `tool/build/outputs/apk/debug/tool-debug.apk` and open Maps.
   Home should show the route form: clock, `From: Current location`, `To:`,
   `Mode of Transportation`, and the Settings / `START` / Map bar.
2. Open the mode page and choose Driving, Transit, Walking or Bicycling. Open
   Settings and visit Offline maps, Recents & favorites, Voice guidance (On / Off), Map
   tone (Dark / Clear) and About.
3. Tap `To:`, type a place on Light's keyboard and submit. Results should show
   distances; selecting one fills the `To:` field. With a region downloaded
   and no network connection, search and routing should still work.
4. Tap `START` from a fresh launch. The route should plan with a centred
   percentage, then open guidance with the current manoeuvre and the next two
   turns. Turn instructions with street names should be spoken while Voice
   guidance is On, and stop when it is turned Off or navigation ends. On Light
   Phone III, confirm the Light Speech engine has its English voice model
   under `/storage/emulated/0/Android/data/com.lightos.speech/files`. No "Add
   string id" toast should appear. `X` ends guidance.
   Switch to another app or lock the phone during guidance: location, route
   progress and voice prompts should continue under the navigation
   notification, and reopening Maps should show current guidance.
5. Open LIST for the full steps page, ending with arrival. Choose Transit and
   plan a route where Organic Maps has transit data; the route page should list
   the walking and ride legs and offer Map / cancel without a `START` action.
   Open MAP during guidance to check the inline Organic Maps canvas and
   attribution, then Back to return to guidance. Open the Map page from the
   route form to check its info band and bottom actions, and open and close it
   several times: the map surface should appear at its final size without a
   tiny-frame flash or location restart.
6. Turn location permission off and on from Light's settings to confirm the
   permission flow still works.

Light Car:

7. Install Light Car, open the projected launcher and open Maps. Light Car
   sends `project_start`; the map page should show frames from Maps with the
   guidance band and `BACK`, `SEARCH`, `START/STOP`, `NEXT`. The first map
   frame should already be positioned and styled, without a partial frame or
   viewport jump. Repeat on a non-16:9 or inset layout if available: the map
   should not be stretched, and the vehicle arrow should sit in the clear area
   above the control bar.
8. Tap `SEARCH`, type an address on the car keyboard (number row, QWERTY,
   hyphen and delete, with `CANCEL / SPACE / SEARCH`) and submit. Select a
   result; Maps should plan a route from the current location and start
   guidance. Drag, pinch and double-tap the map to pan, zoom and recenter.
   Turn arrows should match the instruction even when a street name contains
   "Left" or "Right". Spoken guidance and supported media playback should be
   heard through the car while the phone's media output stays muted; the
   session page's Test chime should play through the car.
9. Leave the map page, or disconnect Light Car, and confirm frames stop
   (`project_stop` or service unbind); when not navigating, the navigation
   foreground service and its notification should also stop. On the projected
   map page, guidance should update smoothly while driving; when parked, the
   map should settle and then stop producing frames until a gesture, movement
   or route change wakes it. If anything fails, check `adb logcat -b crash -d`
   and the `LightMaps`, `LightMapsCarMap` and `LightCarApps` tags.
