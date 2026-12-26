# SDK and vendored source delta

This file records why the repository carries local SDK and Organic Maps changes
and what must be checked before upgrading either dependency.

## Light SDK

- `gradle.properties` pins `sdkVersion=0.4.7`.
- Official Light SDK `0.4.8` has no `light-car` capability and no
  `com.thelightphone.sdk.car` client classes.
- `plugin/`, `sdk/client/` and `sdk/ui/` carry the local `light-car` capability:
  manifest generation for the exported `LightCarAppService`, the Messenger
  protocol classes, projected-audio support and the shared icons used by
  Light Car.
- `map_viewport` keeps its original video-frame fields and adds optional
  `map_frame_left`/`map_frame_top`/`map_frame_right`/`map_frame_bottom` fields
  in the map image frame, so hosts can account for their center crop without
  breaking older map apps.
- `LightCarCallerPolicy` restricts protocol messages to Light Car
  (`dev.jbrio.lightcar`). The development signing key is public, so package UID
  is the trust check rather than a signature permission.

**Upgrade check:** confirm whether upstream gained a supported car-app endpoint
before applying a new `sdkVersion`; otherwise port the local client classes and
manifest capability forward and rerun the `sdk:client` tests and lint.

## Organic Maps SDK

- The vendored engine, assets and binaries match upstream tag
  `2026.12.23-1-android`.
- Local Java SDK changes let one process-wide native engine be shared safely
  between the phone `MapView` and the off-screen car `Map` surface:
  - `Map.java` tracks the attached surface owner and `sCarProjectionActive`,
    and exposes `isEngineCreated()` and the visible-rect wrapper through
    `Framework.java`.
  - `MapView.java` / `MapController.java` expose the `DisplayType.Car` surface
    path and lifecycle callbacks used by `CarMapProjector`.
  - `LocationHelper.java` exposes the saved fix and pausing/resuming around the
    hidden route-step probe.
- **Upgrade check:** reapply or upstream these surface-ownership guards before
  replacing `third_party/organicmaps`, then verify phone map, projected map,
  route probe and favourites on a device.

## Signing

Published release APKs are signed in GitHub Actions with a private release key
stored in the `LIGHTMAPS_KEYSTORE_BASE64`, `LIGHTMAPS_KEYSTORE_PASSWORD`,
`LIGHTMAPS_KEY_ALIAS` and `LIGHTMAPS_KEY_PASSWORD` repository secrets. The
workflow requires that signing configuration, verifies the APK certificate
SHA-256 against `LIGHTMAPS_SIGNER_SHA256`, and removes the decoded keystore from
the runner afterward. The keystore is kept outside this repository.

Debug APKs and local release builds without signing secrets use the public
Light SDK development key (`sdk/keys/lightsdk-dev.jks`), which only keeps update
continuity for local builds and is not an access boundary. Do not publish those
APKs or store secrets in the app.
