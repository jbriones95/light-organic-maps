# Verification

These commands were run from the repository root with JDK 21 and Android SDK
Platform 37. Use `./gradlew` instead of `gradlew.bat` on Linux or macOS.

## Build and unit tests

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-21.0.11.10-hotspot'
.\gradlew.bat :sdk:client:testDebugUnitTest :maps-backend:testDebugUnitTest :tool:testDebugUnitTest :tool:assembleDebug
```

Result: `BUILD SUCCESSFUL`, 229 tests, 0 failures or errors (`sdk:client` 121,
`maps-backend` 83, `tool` 25).

| Suite | Tests | What it covers |
| --- | --- | --- |
| `MapsModelsTest` (`maps-backend`) | 18 | Distance and duration formatting, distance-unit conversion/reformatting, native `Distance` unit conversion, route summaries, transit distance/leg formatting, profile cycling, place details, and Light Car command planning including the supported command set |
| `OfflineRegionControllerTest` (`maps-backend`) | 5 | Downloaded-region removal, blank/World guards, flattening nested downloaded groups into leaf areas, failed/updatable download actions, and hiding terrain-only update notices for current map files |
| `SearchControllerTest` (`maps-backend`) | 2 | Successive streaming search snapshots update results until completion; stale timestamps and idle state are ignored |
| `MapsStateSplitTest` (`maps-backend`) | 5 | Narrow snapshot slices carry their fields, and location, guidance, preference, projection or projection-error updates leave unrelated slices unchanged |
| `CarMapProjectorStatsTest` (`maps-backend`) | 2 | Projection frame/byte/rate/viewport counters, summary output, active-time accumulation and reset between runs |
| `CarMapPacingTest` (`maps-backend`) | 5 | Navigation, gesture, live-follow and idle frame pacing, pulse deadlines, and the idle-pause grace period for projected map frames |
| `NavigationGuidancePacingTest` (`maps-backend`) | 2 | Fresh location fixes suppress fallback polling; stalled fixes allow it at the interval |
| `RoutePositionRetryTest` (`maps-backend`) | 3 | Transient `NO_POSITION` retry eligibility, non-position errors and the attempt limit |
| `CarMapInputPolicyTest` (`maps-backend`) | 3 | Bounds, non-finite checks and minimum-size checks for Light Car map scroll, scale and viewport input |
| `PlaceCodecTest` (`maps-backend`) | 5 | Versioned favorites/recents encode/decode, arbitrary text, limits, legacy unversioned data, corrupt lines and empty places |
| `PlaceCollectionsTest` (`maps-backend`) | 4 | Favorite toggle/trim, recent ordering/deduplication and recent cycling |
| `PlaceStoreTest` (`maps-backend`) | 4 | Favorites/recents persistence, reload, limits, recents-only clear and legacy storage upgrade |
| `CarCommandControllerTest` (`maps-backend`) | 4 | Unsupported car commands, direct projection/result commands, route start/stop from car buttons and recent cycling |
| `VoiceGuidanceControllerTest` (`maps-backend`) | 3 | Persisted voice choice loaded into state, preference/snapshot/engine updates on change, and silence while disabled |
| `RouteProbeSamplerTest` (`maps-backend`) | 7 | Thinned route-probe sampling, continuous-curve and short-gap bend thinning, cumulative distances and step-interval selection |
| `RouteProbePolicyTest` (`maps-backend`) | 4 | Skipping the probe and its second route build while moving or after a slow auto-start build |
| `RouteProbeBudgetTest` (`maps-backend`) | 1 | The hidden route-step probe's time budget limit |
| `RouteProbeResultPolicyTest` (`maps-backend`) | 4 | Complete vs incomplete probe step assembly and cache eligibility |
| `RouteProbeCacheTest` (`maps-backend`) | 2 | Cache key sensitivity and bounded eviction |
| `ManeuverIconTest` (`tool`) | 2 | Structured turn arrows overriding conflicting street names, with title fallback for restored routes |
| `MapsCarAppTest` (`tool`) | 17 | Mapping `MapsSnapshot` to the Light Car state bundle: idle, search, results, route, transit, navigation and error states, projected map frames and projection errors, distance units, maneuver keys and search items |
| `NavigationStepsUiTest` (`tool`) | 6 | Driving page manoeuvres, upcoming turns from the captured step list, live-only next-turn/arrival fallback, hiding upcoming steps after arrival, and transit leg details |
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

- Release 0.1.13: GitHub Actions run `52894869157` built and signed
  `light-organic-maps-0.1.13.apk` (130,819,342 bytes, SHA-256
  `985b0b515b231545f796a437784412abbda1d0f6eb0f8c0f22b0de888de2dc30`)
  for `dev.jbrio.lightmaps` versionCode 14 / versionName 0.1.13. The workflow
  verified the v3 signer SHA-256
  (`1b0703d91b1eca9d2d5f1509763fd62cd66148522eeafa45fa93815fe5a9293b`)
  against `LIGHTMAPS_SIGNER_SHA256`, checked package metadata against
  `tool/lighttool.toml` and the tag, and published with
  `.github/release-notes/0.1.13.md`. The signer is
  `CN=Light Organic Maps Release, OU=Light Organic Maps, O=Light Organic Maps, C=US`.
- Release 0.1.12: GitHub Actions run `52802812492` built and signed
  `light-organic-maps-0.1.12.apk` (130,819,342 bytes, SHA-256
  `fd499204bf87f139a0a132a507f845d1353c50846401d75de8561984b9c328c4`)
  for `dev.jbrio.lightmaps` versionCode 13 / versionName 0.1.12. The workflow
  verified the v3 signer SHA-256
  (`1b0703d91b1eca9d2d5f1509763fd62cd66148522eeafa45fa93815fe5a9293b`)
  against `LIGHTMAPS_SIGNER_SHA256`, checked package metadata against
  `tool/lighttool.toml` and the tag, and published with
  `.github/release-notes/0.1.12.md`. The signer is
  `CN=Light Organic Maps Release, OU=Light Organic Maps, O=Light Organic Maps, C=US`.
- Release 0.1.11: GitHub Actions run `52793685917` built and signed
  `light-organic-maps-0.1.11.apk` (130,819,342 bytes, SHA-256
  `17199f319fc110eb4951946d4ac55b91dbcc8382f0d507f6f1f79b3e41b3e197`)
  for `dev.jbrio.lightmaps` versionCode 12 / versionName 0.1.11. The workflow
  verified the v3 signer SHA-256
  (`1b0703d91b1eca9d2d5f1509763fd62cd66148522eeafa45fa93815fe5a9293b`)
  against `LIGHTMAPS_SIGNER_SHA256`, checked package metadata against
  `tool/lighttool.toml` and the tag, and published with
  `.github/release-notes/0.1.11.md`. The signer is
  `CN=Light Organic Maps Release, OU=Light Organic Maps, O=Light Organic Maps, C=US`.
- Release 0.1.10: GitHub Actions run `52791361750` built and signed
  `light-organic-maps-0.1.10.apk` (130,819,342 bytes, SHA-256
  `18ea3113e1c8a700aa30a02c8b4e83609bc592567bfa449b34218e0e9743501f`)
  for `dev.jbrio.lightmaps` versionCode 11 / versionName 0.1.10. The workflow
  verified the v3 signer SHA-256
  (`1b0703d91b1eca9d2d5f1509763fd62cd66148522eeafa45fa93815fe5a9293b`)
  against `LIGHTMAPS_SIGNER_SHA256`, checked package metadata against
  `tool/lighttool.toml` and the tag, and published with
  `.github/release-notes/0.1.10.md`. The signer is
  `CN=Light Organic Maps Release, OU=Light Organic Maps, O=Light Organic Maps, C=US`.
- Release 0.1.9: GitHub Actions run `52669701262` built and signed
  `light-organic-maps-0.1.9.apk` (130,819,278 bytes, SHA-256
  `6e21658ae1cc0dc2d3b1df8d5142d2b4e045bf80e458141f207c511d8e86f87b`)
  for `dev.jbrio.lightmaps` versionCode 10 / versionName 0.1.9. The workflow
  verified the v3 signer SHA-256
  (`1b0703d91b1eca9d2d5f1509763fd62cd66148522eeafa45fa93815fe5a9293b`)
  against `LIGHTMAPS_SIGNER_SHA256`, checked package metadata against
  `tool/lighttool.toml` and the tag, and published with
  `.github/release-notes/0.1.9.md`. The signer is
  `CN=Light Organic Maps Release, OU=Light Organic Maps, O=Light Organic Maps, C=US`.
- Release 0.1.8: GitHub Actions run `52421020317` built and signed
  `light-organic-maps-0.1.8.apk` (130,819,278 bytes, SHA-256
  `e991216888dc989531a472d74d056f849d9d27588e3d4d593a777fbe32d58d18`)
  for `dev.jbrio.lightmaps` versionCode 9 / versionName 0.1.8. The workflow
  verified the v3 signer SHA-256
  (`1b0703d91b1eca9d2d5f1509763fd62cd66148522eeafa45fa93815fe5a9293b`)
  against `LIGHTMAPS_SIGNER_SHA256`, checked package metadata against
  `tool/lighttool.toml` and the tag, and published with
  `.github/release-notes/0.1.8.md`. The signer is
  `CN=Light Organic Maps Release, OU=Light Organic Maps, O=Light Organic Maps, C=US`.
- Release 0.1.7: GitHub Actions run `52065884677` built and signed
  `light-organic-maps-0.1.7.apk` (130,802,894 bytes, SHA-256
  `54aa1c549d3bd0c370f8c13e32b08b8419f95945680373cf047dc6d06cc768cd`)
  for `dev.jbrio.lightmaps` versionCode 8 / versionName 0.1.7. The workflow
  verified the v3 signer SHA-256 against `LIGHTMAPS_SIGNER_SHA256`, checked
  package metadata against `tool/lighttool.toml` and the tag, and published
  with `.github/release-notes/0.1.7.md`. The signer is
  `CN=Light Organic Maps Release, OU=Light Organic Maps, O=Light Organic Maps, C=US`.
- Release 0.1.6: GitHub Actions run `52063235534` built and signed
  `light-organic-maps-0.1.6.apk` (130,802,894 bytes, SHA-256
  `e7ee14b96612814d4dd8e65becad87541b9210499c11c17a198240298cfc80c1`)
  for `dev.jbrio.lightmaps` versionCode 7 / versionName 0.1.6. The workflow
  verified the v3 signer SHA-256 against `LIGHTMAPS_SIGNER_SHA256`, checked the
  package metadata against `tool/lighttool.toml` and the tag, and published
  the APK with `.github/release-notes/0.1.6.md`. The signer is
  `CN=Light Organic Maps Release, OU=Light Organic Maps, O=Light Organic Maps, C=US`.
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
  with the car projector. The guidance fallback is owned by the route
  controller and refreshes every five seconds only when location fixes have
  gone stale. Each projector logs a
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

## Performance follow-up

### Phased implementation

1. **Safe work reduction — implemented:** lazy search/navigation lists,
   navigation fallback polling only after location fixes go stale, and removal
   of redundant projected-frame pixel copies. These preserve map dimensions,
   JPEG quality, lifecycle behavior and existing pacing.
2. **Measure the remaining projector cost — implemented:** report average and
   maximum pixel-work and JPEG-work durations alongside existing frame/byte
   counters. Use these device measurements to identify the next bottleneck.
3. **Tune rendering only with device evidence — gated:** compare CPU/power,
   active and idle frame cadence, navigation behavior, route planning and label
   readability on the phone/head unit before changing surface lifecycle,
   resolution, JPEG quality or transport architecture. Release 0.1.6 ships
   only phases 1 and 2; this phase remains outstanding.

- Search results and navigation steps use lazy lists so off-screen rows are
  not composed up front.
- Navigation guidance polling is centralized in `RouteController`; location
  fixes continue to refresh guidance directly, and the five-second fallback
  only reads native route-following info after fixes go stale.
- Projected frame encoding no longer copies the pixel array into itself or
  copies the full pixel array to update the comparison baseline.
- Projector stats now include average and maximum pixel-work and JPEG-work
  durations in milliseconds (`pixelAvgMs`/`pixelMaxMs` and
  `jpegAvgMs`/`jpegMaxMs`). Pixel work covers Image plane copy, frame comparison
  and bitmap handoff; JPEG work covers compression and the output-byte copy.
  These measurements can show whether the next bottleneck is raster readback or
  JPEG encoding without logging map content or location.
- Post-change verification: `:maps-backend:testDebugUnitTest`,
  `:tool:testDebugUnitTest`, `:maps-backend:lintDebug` and `:tool:lintDebug`
  succeeded (92 JVM tests across the backend and tool suites; 213 with the
  client suite). No release build was run.
- Still requires device profiling before further tuning: compare phone CPU/GPU
  and power with the route form open versus the visible map; capture projected
  active/idle frame stats; and check route planning and label legibility before
  changing map-surface lifecycle, output size or JPEG quality.

### Upstream rendering comparison

- CoMaps' Android Auto `SurfaceRenderer` creates a `MapView(DisplayType.Car)`
  and `MapController`, then starts/stops the map lifecycle as the car surface
  is enabled or disabled. Its `SurfaceCallback` presents that map directly on
  the host-provided surface:
  [SurfaceRenderer.java](https://github.com/comaps/comaps/blob/main/android/app/src/main/java/app/organicmaps/car/renderer/SurfaceRenderer.java),
  [SurfaceCallback.java](https://github.com/comaps/comaps/blob/main/android/app/src/main/java/app/organicmaps/car/renderer/SurfaceCallback.java).
  This avoids image readback and JPEG encoding, but it is not a drop-in
  optimization for Light Car's current app-service contract, which transfers
  revisioned JPEG frames. A direct surface path would require a protocol and
  host architecture change, so it is not recommended without a measured
  end-to-end benefit.
- The projector uses `ImageReader.acquireLatestImage()` and closes each
  acquired image in `finally`; its three-image queue leaves room for
  `acquireLatestImage()` to discard stale frames. This matches Android's
  guidance to acquire and release images promptly to avoid producer stalls:
  [ImageReader reference](https://developer.android.com/reference/android/media/ImageReader).
- Keep the present output size, JPEG quality and map lifecycle unchanged until
  device measurements establish a bottleneck. Current safe reductions are
  allocation/copy work after raster capture and unnecessary Compose row work;
  remaining render/readback/encode costs are best evaluated from projected
  frame stats and device CPU/power, not inferred from upstream's different
  direct-surface topology.
- Revalidation after the follow-up edits: `:maps-backend:testDebugUnitTest`,
  `:tool:testDebugUnitTest`, `:maps-backend:lintDebug` and `:tool:lintDebug`
  completed successfully. No release build was run. The live projected-frame,
  idle CPU, navigation cadence and cross-aspect checks remain outstanding.

### First-fix route race

- A user screenshot showed a selected destination with "Your location is not
  available yet" and the generic downloaded-region hint. The route builder
  returns `ResultCodes.NO_POSITION` when Organic Maps' native
  `MyPositionMark` has no position. `LocationHelper` notifies app listeners
  before calling `LocationState.nativeLocationUpdated`, so preparing a pending
  route from the first location-listener callback asked the native router to
  build before the fix reached the engine.
- `RouteController` now posts pending-route preparation after the location
  callback unwinds, retries only `NO_POSITION` for up to 16 attempts at 250 ms
  while a fix exists, and keeps the route screen in its building state with
  "Finding your location…" during retries. Other errors are not retried. The
  planning error carries a dedicated location hint when retries exhaust.
- Backend/tool tests and lint passed after this fix (92 tests);
  `RoutePositionRetryTest` covers the retry policy. Live device verification of
  the first-fix flow is still needed; this fix shipped in release 0.1.7.

### Post-0.1.6 audit follow-up

- **Guidance after native location delivery:** `LocationHelper` notifies
  listeners before the native engine receives a fix. Route/guidance refresh and
  voice-notification generation are now coalesced onto a posted main-thread run
  after the current location callback, so they read the native position from
  the new fix instead of the previous one.
- **Car projection failure cleanup:** a failed projector now clears the
  projection request before stopping its resources and updates the background
  service. A failure no longer leaves the car foreground service and wake lock
  running when neither navigation nor a working projection needs them. The
  next `project_start` creates a fresh projector.
- **Projector fallback activity guard:** the delayed direct-surface fallback
  checks that projection is still active before replacing a failed
  Presentation. Leaving the car map page during the handoff no longer starts a
  new map surface in the background.
- **Offline region search robustness:** region search now has the same 7-second
  fallback timeout as place search (showing partial/empty results instead of a
  permanent loading state). Clearing the query clears the timeout and timestamp,
  and the missing-maps list resets the search timestamp so an older region
  reply cannot overwrite the route's required maps.
- Backend/tool unit tests and lint passed after these edits (92 backend/tool
  tests; 0 failures). Live device validation of guidance timing, failure
  cleanup, offline search and the first-fix retry remains outstanding for
  device validation after release 0.1.7.
- Low-priority follow-up: `OfflineMapsScreen` now uses a lazy list with stable
  keys for downloaded regions and search results, so off-screen region rows
  are not composed. A failed missing-maps batch download re-syncs the displayed
  statuses from the map manager. Map-tone updates use the car palette only
  while a car projector is actively wanted, not merely when an inactive
  projector object remains during navigation. Backend/tool tests and lint
  passed again (92 tests; 0 failures). No device build was run.

### Distance units and projected map zoom

- Settings now has a Distance units page with Kilometers (km) and Miles (mi).
  The choice persists in Light Maps preferences and defaults from the phone
  locale on first launch. Route summaries, search results, live guidance,
  captured steps, transit walking legs, and Light Car's projected speed pill
  all use it; captured steps reformat from stored metres when the setting
  changes. Guidance strings from older/cached routes are parsed back to metres
  for conversion.
- Light Organic Maps now publishes `distance_unit` (`km` or `mi`) in its Light
  Car state and both protocol copies serialize/read it. Light Car keeps the
  locale fallback when the field is absent for older apps.
- Light Car draws minus/plus zoom buttons on the bottom-left of the projected
  navigation map, aligned across from the bottom-right speed pill. They use
  the existing `map_scale` command with factors 2/3 and 3/2 around the visible
  map-frame center; steering-wheel and bottom-bar behavior are unchanged.
- Backend/tool/client tests passed (215 Light Organic Maps tests; 332 Light Car
  tests), tool lint passed in both repos, and the new projected zoom controls
  are covered by Light Car's `DriveUiTest`. The Light Car `sdk:client` lint
  task still reports its pre-existing `LightProjectionAudio` missing-permission
  errors; Light Car's release workflow lints `tool:lintRelease` and that passed.
  No release build or device projection test was run for these changes.

### Route planning while moving

- The hidden route-step probe used to stop the location provider for its
  entire simulated walk, then wait for a fresh fix after the probe and rebuild
  the route. `LocationHelper` now supports pausing only native location
  forwarding: app listeners keep receiving real fixes and the latest position
  is published immediately when probing ends, so GPS stays warm and the route
  rebuild starts from the user's current position.
- Consecutive sharp bends are treated as one continuous curve by
  `RouteProbeSampler` (bracketing edges, strongest apex and midpoint instead of
  every point), reducing the number of main-thread simulation samples without
  changing isolated sharp-turn sampling.
- `RouteStepProbe` now has a 1.2-second probe budget. Long or unusually dense
  routes finish with the turns observed so far, release the routing session and
  publish the route instead of delaying route readiness indefinitely. Partial
  probes are not cached. The existing reset delay and cached-step fast path are
  unchanged.
- The post-probe rebuild now prepares fresh start/finish points from the real
  fix and destination. The simulated drive previously reached the destination
  and marked the native finish route point as passed, so the rebuild returned
  `CANCELLED` and could leave moving routes at 100% indefinitely.
- `RouteProbePolicy` skips the probe and its second native route build when the
  user is moving or an auto-start route's initial build already took at least
  1.5 s. The built route is published immediately and live guidance starts;
  fast stationary planning still collects the full turn list. Live-only routes
  show the next turn and arrival as the upcoming steps.
- `RouteProbeSampler` now uses higher bend thresholds (8° local, 15° over
  100 m) and clusters local bends separated by up to 15 m, keeping bracketing
  points, apex and midpoint.
- Backend/tool tests and lint passed after these changes (222 total Light Maps
  tests including `sdk:client`; 0 failures), and the debug build was verified on
  a Light Phone III while moving. In the final moving-route run the initial
  native build took 13.9 s, then `Skipping step probe autoStart=true
  buildMs=13900 moving=true` was logged and navigation started 167 ms later.
  The earlier probe-enabled run spent 8.1 s on the initial build, 0.8 s on the
  probe (`2282/5535 samples`) and another 8.8 s rebuilding. The
  longer-route probe was not re-run on the device because moving auto-start
  routes now take the fast path; sampler changes are covered by unit tests.

### Offline region removal

- Downloaded regions can be removed from the Offline maps page. Installed
  regions show a delete icon; tapping it, or an up-to-date region row, opens a
  confirmation page with `CANCEL` and `REMOVE`. Updatable regions keep row-tap
  updates and also show the delete icon. Removing cancels any queued work,
  deletes the region through the Organic Maps map manager, and refreshes the
  downloaded list and navigation info. Bundled World maps are excluded.
- Verification: `:maps-backend:testDebugUnitTest` (78 tests),
  `:tool:testDebugUnitTest` (25 tests), `:maps-backend:lintDebug` and
  `:tool:lintDebug` passed. Device removal of a downloaded region remains to be
  checked.

### Downloaded map listing and download reliability

- The Offline maps downloaded list now expands downloaded group nodes into
  their leaf maps, so a manually downloaded state such as West Virginia appears
  by name instead of hiding under United States of America. Leaf rows show the
  parent region and can be removed individually once installed.
- Download progress and failures show on the downloaded list too, with Stop,
  Retry and Update actions. Failure details distinguish no internet connection,
  insufficient storage and generic download failures.
- Map downloads start, retry and update through a `dataSync` foreground service
  with a bounded partial wake lock, keeping the queue alive while the Maps UI is
  in the background or the screen is off. Retry uses `MapManager.retryDownload`
  and updates use `MapManager.startUpdate` instead of re-downloading.
- Route downloads keep passing `withTerrain = false` (matching Organic Maps'
  routing download flow), so maps are verified with `nativeHasLatestVersion`.
  When terrain is the only missing piece for a current leaf map, the UI shows it
  as downloaded instead of "Update available"; real map updates still appear.
- Verification: `:maps-backend:testDebugUnitTest` (81 tests),
  `:tool:testDebugUnitTest` (25 tests), `:maps-backend:lintDebug` and
  `:tool:lintDebug` passed. Device checks for a fresh download, background
  completion and the West Virginia listing remain outstanding.

### Bug-fix pass

- Streaming place search now accepts every successive result snapshot for the active query instead of dropping updates after the first one; stale response timestamps and an idle search state are ignored.
- Navigation cleanup no longer runs twice when a native cancel callback and the explicit stop path both finish guidance, and a failed navigation start preserves the captured route steps on the planning screen.
- The download foreground service clears its foreground notification and wake lock in `onDestroy`, and downloaded-region rows distinguish partly downloaded groups from fully available regions.
- The inline navigation map stays off when Light Car owns the projected surface, avoiding an empty map pane on the phone.
- Route-probe haversine math clamps its intermediate value to avoid NaN distances on floating-point edge cases.
- Verification: `:maps-backend:testDebugUnitTest` (83 tests),
  `:tool:testDebugUnitTest` (25 tests), `:maps-backend:lintDebug` and
  `:tool:lintDebug` passed. No release build was run for this pass.

### Location permission recovery

- The Home route form shows a "Location is off" / "Allow" row whenever LightOS
  location access is missing, and tapping it (or the From field/locate action)
  launches Light's permission prompt again. The Settings page also has a
  "Location access" row showing Allowed / Not allowed with an Allow action that
  re-launches the prompt and polls for the grant.
- All screens share one `hasLocationPermission()` check, and returning from the
  prompt or Light settings refreshes the shown status and backend location
  state.
- Verification: `:maps-backend:testDebugUnitTest`, `:tool:testDebugUnitTest`,
  `:maps-backend:lintDebug` and `:tool:lintDebug` passed. On-device permission
  re-prompt check remains outstanding.

### Map surface handoff after navigation cancel

- The process-wide MapView is no longer recreated when moving between the Home
  screen and the Map screen. The host holder waits for the previous
  SurfaceView's `surfaceDestroyed` callback before attaching the MapView to the
  next container, so only one GPU swap chain is live at a time. This targets the
  Adreno `IOCTL_KGSL_GPU_COMMAND failed, errno 35` deadlock that left the map
  black after cancelling navigation and reopening the map.
- Verification: backend/tool unit tests (83 + 25) and lint passed. On-device
  reproduction of the cancel-navigation and reopen-map sequence remains to be
  checked.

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
   tone (Dark / Clear) and About. In Offline maps, tap a downloaded region or its
   delete icon, confirm `REMOVE`, and check that it leaves the downloaded list
   and can be downloaded again from search.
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
