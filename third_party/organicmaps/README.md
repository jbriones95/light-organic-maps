# Organic Maps SDK inside Light Maps

These files are pinned to Organic Maps tag **`2026.12.23-1-android`**
(commit from https://github.com/organicmaps/organicmaps/releases/tag/2026.12.23-1-android).

Light Maps embeds Organic Maps as its map backend. This directory is upstream
source packaged as local Gradle modules, not a rewrite:

| Module | Source | Purpose |
| --- | --- | --- |
| `:om:sdk` | `android/sdk` (Java/Kotlin source, resources, manifest) | Map renderer, search, region downloads, routing, location, bookmarks |
| `:om:location-core` | `android/sdk/location/core` | Location provider interfaces |
| `:om:world` | `data/World.mwm`, `data/WorldCoasts.mwm` | Built-in world overview maps |

## Native libraries and engine assets

The official Organic Maps Android SDK Maven artifacts were not yet available on
Maven Central when this project was built, and compiling the C++ engine needs the
full Organic Maps native toolchain. To keep builds reproducible on a normal
Android SDK install, the modules package the engine binaries and engine assets
from the official upstream APK for the same tag:

- `sdk/src/main/jniLibs/arm64-v8a/liborganicmaps.so` — from
  `OrganicMaps-26122301-web-release.apk` (`lib/arm64-v8a/`).
- `sdk/src/main/jniLibs/x86_64/liborganicmaps.so` — from the same APK for the
  emulator.
- `sdk/src/main/assets/` — engine data from that APK (`fonts`, `drules_*.bin`,
  `classificatory.txt`/`types.txt`, `packed_polygons.bin`, `icudt78l.dat`,
  `countries.json`, `symbols`, `sound-strings`, etc.).
- `sdk/src/main/res/` and `src/main/java/` — SDK source from the matching tag.
  Two locale resource folders that are symlinks upstream (`values-zh-rHK`,
  `values-zh-rMO`) were materialized as copies of `values-zh-rTW`.
- `world/src/main/assets/World.mwm` and `WorldCoasts.mwm` — from `data/` at the
  same tag. They are stored uncompressed, as the native engine requires random
  access.

The `maps-backend` module (`OrganicMapsBackend` and its controllers) is the only
Light Maps code that calls Organic Maps APIs directly. The tool module itself
stays inside the Light SDK source sandbox.

The local surface-ownership, saved-location and route-probe additions, plus the
Light SDK delta, are listed in `docs/SDK_DELTA.md` at the repository root.

## Licences

Organic Maps is Copyright (c) Organic Maps contributors and licensed under the
Apache License 2.0. Map data is © OpenStreetMap contributors, available under
the Open Database License. Map files and other binary assets carry the Organic
Maps Binary Data License. See `LICENSE-Organic-Maps` and
`DATA_LICENSE-Organic-Maps` in this directory. The Light Maps UI, backend
adapter and tool code are separate from upstream Organic Maps.
