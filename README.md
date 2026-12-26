# Stremflix TV Lite

Ultra-light Android TV Stremio-addon client engineered specifically for **low-spec hardware**:
- **CPU:** 4× ARM Cortex-A55 @ 1.4 GHz
- **GPU:** Mali-G31 MP1 (1 GPU core — zero-overdraw, opaque overlay, no shadow animations)
- **RAM:** 1 GB (`largeHeap=false`, strict buffer & bitmap caps)
- **Target video:** 1080p **H.264 (AVC)** and **H.265 (HEVC)**

No WebView, no Compose, no Room, no heavy image libraries, no bundled software video decoders. Includes native ARMv7 (`armeabi-v7a`) + ARM64 (`arm64-v8a`) **libtorrent4j** so P2P torrent streams play **directly inside the built-in Media3 player**.

## Key Features & Smoothness Optimizations

1. **Zero-copy `SurfaceView` + Hardware-First `MediaCodecSelector`** (`HardwareFirstCodecSelector.kt`)
   - Clears window background behind video (`window.setBackgroundDrawable(null)`) and locks `PixelFormat.OPAQUE` so Hardware Composer bypasses Mali-G31 alpha blending completely.
   - Prioritizes genuine hardware decoders (`video/avc`, `video/hevc`). Supports **HW Preferred** (fallback SW) and **HW Strict** (blocks slow SW video decode).
2. **Built-In Low-RAM P2P Torrent Streaming** (`TorrentEngine.kt`)
   - Play `infoHash` / `magnet:` streams **directly inside the app's built-in player** via a local `127.0.0.1` HTTP `206 Range` server — no external app required.
   - Lazy-started only when playing a torrent (**0 MB RAM overhead** during browsing or HTTP playback).
   - Tuned for 1 GB RAM: **Soft 35 peers** (default), Balanced 60, or Fast 100; **50 KB/s upload cap** so Wi-Fi ACKs never choke; downloads only the selected video file; prioritizes header + tail (`moov`/cues) + sliding window pieces; auto-deletes temp files on exit to protect eMMC storage.
3. **Series Season Picker (`Season 1`, `Season 2`, …)** (`DetailActivity.kt`, `Adapters.kt`)
   - Episodes are grouped into selectable **Season 1**, **Season 2**, **Season 3**… tabs (with **Specials** last) showing episode counts and filtering the Episodes row cleanly.
4. **Stremio Account Sync & Full Plugin Import** (`StremioSync.kt`, `StremioAccountDialogs.kt`)
   - One-way read-only sync from official `api.strem.io` / `link.stremio.com` (never modifies or deletes anything on your Stremio account).
   - 3 sign-in methods: **Link Code** (easiest with a TV remote), **Email & Password**, or **Auth Key** (Google/Facebook accounts).
   - Imports **all** installed plugins/addons (preserving exact configured `transportUrl` & order) plus library items. Optional silent sync on startup.
5. **Real-Time `MediaCodecList` Inspector & Stream Scorer** (`CodecInspector.kt`, `StreamScorer.kt`)
   - Detects actual hardware support on your box for H.264, HEVC (8-bit & 10-bit), VP9, and AV1.
   - Automatically sorts & badges streams (`HTTP` and `P2P`) so smooth **1080p H.264/H.265** streams sit at the top and flags risky `AV1`, `Hi10P`, or `4K` streams.
6. **1 GB RAM–Safe Media3 Buffer** (`PlayerActivity.kt`)
   - Hard-caps ExoPlayer video buffer memory (**12 MB / 24 MB / 36 MB**, default **24 MB**) with `prioritizeTimeOverSizeThresholds = false` and `DefaultAllocator(trimOnReset = true)`.
   - Caps adaptive HLS/DASH track selection at **1920×1080** and disables mid-stream mixed-codec switching.
7. **Auto Frame-Rate Matching** (`DisplayModeHelper.kt`)
   - Matches TV output refresh rate to 23.976 / 24 / 25 / 30 / 50 / 60 fps (`Seamless` default, `Always` for exact 24 Hz HDMI switch, or `Off`). Restores original display mode on exit.
8. **Mali-G31 MP1 (1 Core) Zero-Overdraw UI**
   - `stateListAnimator="@null"` on all focusable buttons/tabs/rows (no elevation shadow animations).
   - Removed redundant root background layers (cuts UI fill-rate in half).
   - `ImageLoader` decodes posters as **`RGB_565`** (`180×270`, **8 MB** LRU max) and **evicts cache & pauses downloads** during playback.
   - Offscreen row texture cache capped (`setItemViewCacheSize(4)`).
   - Player controls hide with `View.GONE` (zero overdraw during playback).
9. **Optional Experimental Hardware Tunneling**
   - Toggle in **Settings** to test SoC hardware A/V tunneling on Amlogic/Realtek chips.

## Install on Android TV

Download `stremflix-tv-lite-v1.2.0.apk` from **Releases**, then either install directly on the TV box (Browser / Downloader app) or sideload via ADB:

```bash
adb connect <TV_BOX_IP>:5555
adb install -r stremflix-tv-lite-v1.2.0.apk
```

## Build from Source

Requirements: JDK 17+, Android SDK 35, Gradle 8.8+.

```bash
gradle assembleRelease --no-daemon
```

Output: `app/build/outputs/apk/release/app-release.apk`

## Controls (D-Pad / Remote)

- **OK / Space:** Play / Pause (shows controls)
- **Left / Right:** Seek −10s / +10s (configurable in Settings: 10s / 15s / 30s)
- **Up / Down:** Show control bar (Subs, Audio, Speed, Fit/Zoom, Stats)
- **MENU / INFO / `I`:** Toggle live HUD (Active Decoder, HW/SW, Codec, Resolution/FPS, Display Hz, Dropped Frames, Buffer seconds, P2P Peers/DL/Progress, App Heap & Free RAM)
- **Back:** Hide overlay, then exit player

## Legal

Ships with **no built-in content sources, addons, or copyrighted media**. Install only Stremio addons and play only media you have the rights to access.
