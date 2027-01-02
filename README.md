<div align="center">

<h1><img src="assets/banner.svg" alt="ENTROPIC — .: disordering the order back into disordered order :. — ENTROPIC UI" width="880"></h1>

**A zero-dependency, desktop-first Android workspace shell — each installed Linux distro becomes its own first-class workspace beside native Android apps, built for pointer + keyboard with full touch parity.**

![Platform](https://img.shields.io/badge/Platform-Android%2011%2B%20(API%2030--36)-191B1E?style=flat-square&labelColor=111214&color=474C54)
![Privilege](https://img.shields.io/badge/Privilege-100%25%20Rootless-191B1E?style=flat-square&labelColor=111214&color=7DA678)
![Stack](https://img.shields.io/badge/Stack-Pure%20Kotlin%20%C2%B7%20kotlin--stdlib%20only-191B1E?style=flat-square&labelColor=111214&color=474C54)
![Build](https://img.shields.io/badge/Build-CodeAssist%20(module.toml)-191B1E?style=flat-square&labelColor=111214&color=D4A14A)
![Role](https://img.shields.io/badge/Shell-Home%20Launcher-191B1E?style=flat-square&labelColor=111214&color=474C54)
![Suite Role](https://img.shields.io/badge/Suite%20Role-Workspace%20Shell-191B1E?style=flat-square&labelColor=111214&color=E05A2B)

</div>

> EntropicUI rejects the stretched-phone launcher. Built on the bare Android SDK and `kotlin-stdlib`, it senses the device in real time (packages, clock, audio, displays, peers) and mutates its hairline-framed desktop **in place** instead of re-rendering. It treats Linux distros and Android apps as equal citizens, and renders zero peer chrome when EntropicLinux or EntropicCast aren't installed.

<img src="assets/rule.svg" alt="" width="880">

<a name="1-the-entropic-suite"></a>
<h2><img src="assets/sections/01.svg" alt="1. The Entropic Suite" width="880"></h2>

Modern smartphones ship with desktop-grade ARM64 silicon and a native Linux kernel, yet mobile software traps them behind stretched phone grids, remote-desktop lag, and vendor-locked casting silos. **Entropic Suite** is a trio of rootless, standalone-capable Android workstation components built to turn stock unrooted hardware into a modular Linux + Android desktop:

| Pillar | Role | Architecture Spine |
| :--- | :--- | :--- |
| **[EntropicLinux](https://github.com/chiefentropyofficer/EntropicLinux)** | Bare-metal ARM64 Linux execution & hardware conduit handler | Multi-Hydrant nodes, direct HWC/Wayland & KGSL Turnip+Zink, 9-slot GPU ConduitCube |
| **[EntropicCast](https://github.com/chiefentropyofficer/EntropicCast)** | High-fidelity, low-latency wireless display sender | 8-slot algebraic ConduitCube v2, brand-blind media pipelines, open protocols only |
| **[EntropicUI](https://github.com/chiefentropyofficer/EntropicUI)** *(this repo)* | Multi-distro + native Android desktop workspace shell | Real-time reactive sensing, pointer+keyboard with touch parity, zero-bloat modular grid |

> **EntropicUI (this repo)** runs 100% standalone with zero hard dependency on the other two. Peer features appear only when the peer app is installed (see [§7](#7-suite-integration-contracts)).

<img src="assets/rule.svg" alt="" width="880">

<a name="2-background--purpose"></a>
<h2><img src="assets/sections/02.svg" alt="2. Background &amp; Purpose" width="880"></h2>

**Workspace philosophy.** A conventional desktop OS binds one machine to one monolithic desktop. EntropicUI inverts that: every installed Linux distro is its own first-class workspace (productivity, media, design, dev) living beside native Android apps under one shell, with desktop pointer-and-keyboard ergonomics and full touch parity.

- **The Wall in Conventional Stacks:**
  - **Full-screen mobile drawers** on external displays and wireless casts, where a phone grid stretched onto a monitor wastes the whole screen.
  - **Static polling UIs** that render a snapshot and miss package changes, audio-route changes, and display hot-plug until the next refresh.
  - **Missing desktop ergonomics** — no right-click, no keyboard shortcuts, no hover state, hover lost whenever the bar rebuilds.
  - **`<activity-alias>` collapse** — catalogs that dedupe by `packageName` discard every per-distro launcher alias an app like EntropicLinux exposes.
- **The Entropic Stance:** a launcher is a live instrument panel, not a renderer. Subscribe to the platform's real change signals, diff against the last state, and mutate drawables and text handles in place.

| Dimension | Conventional Android Launcher | Conventional Single-OS Desktop | **EntropicUI** |
| :--- | :--- | :--- | :--- |
| **Layout** | Phone grid, stretched on monitors | One monolithic desktop | 2-level modular grid (`1×1`–`4×8` cells, `4×4` sub-tiles) with Phone ↔ TV profiles |
| **App drawer** | Full-screen overlay | Start menu of one OS | Compact anchored popup: Start Menu or Ubuntu App Collection |
| **Linux** | Not represented | One OS per machine | Every distro = first-class workspace + live `LIVE` / `LINUX` badges |
| **Catalog identity** | Dedupe by `packageName` | N/A | Component-aware: `pkg/cls` keys preserve every `<activity-alias>` |
| **State freshness** | Polling / stale | OS-native | Event-driven sensing; in-place mutation, no view teardown |
| **Input** | Touch-first | Pointer + keyboard only | Pointer + keyboard **and** touch parity: right-click ≡ long-press |

<img src="assets/rule.svg" alt="" width="880">

<a name="3-engineering-methodology"></a>
<h2><img src="assets/sections/03.svg" alt="3. Engineering Methodology" width="880"></h2>

**Real-Time Reactive Sensing & In-Place Mutation.** Each signal source below feeds one diff step; only changed drawables and text handles are touched, so hover highlights and anchored popovers survive every telemetry tick.

| Signal | Source |
| :--- | :--- |
| Installs, removals, alias enable/disable | `LauncherApps.Callback` + `ACTION_PACKAGE_ADDED/REMOVED/CHANGED/REPLACED` |
| Clock | Minute-aligned scheduling + `ACTION_TIME_TICK` + timezone changes |
| Audio routes & volume | `AudioManager.AudioDeviceCallback` + `Settings.System` observer |
| Displays | `DisplayManager` hot-plug, including already-connected-at-startup → auto `Phone` ↔ `TV` profile |
| Linux distros | `ContentObserver` on `content://com.entropic.linux.provider/distros` |
| Cast state | `ContentObserver` on `content://com.entropic.cast.provider/state` |
| Telemetry | Foreground-only 4 s pulse: HID mouse/keyboard, Wi-Fi RSSI, battery `0.1 °C`, Drop Folder APKs |

**Operational loop:** **Sense** (callback / broadcast / observer) → **Diff** (signature comparison against last state) → **Mutate In-Place** (drawable / text update; structural rebuild only when structure changes).

**Pointer + Touch Parity.** Mouse right-click and touch long-press open the same floating context menu on tiles, dock icons, drawer entries, and wallpaper canvas.

<img src="assets/rule.svg" alt="" width="880">

<a name="4-architectural-walls"></a>
<h2><img src="assets/sections/04.svg" alt="4. Architectural Walls" width="880"></h2>

| Wall | Reason |
| :--- | :--- |
| **Rootless, public Android SDK (API 30–36, target 36)** | Runs on stock, unrooted hardware |
| **Dependency Floor: pure Kotlin, `kotlin-stdlib` only** | Zero AndroidX, Material, or Coroutines (per `app/module.toml`) |
| **On-Device Buildability** | CodeAssist `app/module.toml`; no Gradle build files in the repo |
| **Standalone guarantee** | Zero Linux or Cast chrome and zero cross-app overhead when peers aren't installed |
| **Privacy-locked opt-in boundaries** | Shizuku audio routing, the Accessibility bridge, and the Notification Listener are off by default and user-enabled |
| **Component-aware catalog** | Never collapse launcher entries by package name |

<img src="assets/rule.svg" alt="" width="880">

<a name="5-system-architecture"></a>
<h2><img src="assets/sections/05.svg" alt="5. System Architecture" width="880"></h2>

```mermaid
%%{init: {'theme':'base','themeVariables':{'background':'#111214','primaryColor':'#191B1E','primaryBorderColor':'#474C54','primaryTextColor':'#ECEAE4','secondaryColor':'#0A0B0C','tertiaryColor':'#0A0B0C','lineColor':'#9E9C94','textColor':'#ECEAE4','clusterBkg':'#0A0B0C','clusterBorder':'#2A2D32','edgeLabelBackground':'#111214','fontFamily':'Liberation Mono, ui-monospace, monospace','noteBkgColor':'#191B1E','noteTextColor':'#ECEAE4'}}}%%
flowchart TB
    subgraph SENSE["Reactive Sensing Loop — HardwareBridge"]
        LA["LauncherApps.Callback + package broadcasts"]
        CLK["Minute-aligned clock"]
        AUD["AudioDeviceCallback + volume observer"]
        DSP["DisplayManager hot-plug"]
        OBS["ContentObservers: Linux distros, Cast state"]
    end

    STATE["StateEngine — signature diff + in-place mutation"]

    subgraph SHELL["MainActivity — Desktop Shell"]
        TOP["Top Bar: Cast, Session, Linux, Drop APK, Vol, BT, WiFi, Bat, Clock, Gear, Pwr"]
        GRID["2-Level Modular Workspace Grid<br/>1x1 to 4x8 cells, 4x4 sub-tiles"]
        CAP["AABB-solved Search Capsule"]
        DOCK["Dock: Apps button, pinned apps, scale chip"]
        DRAW["Bottom-Right Floating Drawer<br/>Start Menu / Ubuntu Grid"]
    end

    subgraph PEERS["Optional peers"]
        LIN["EntropicLinux provider + trampolines"]
        CST["EntropicCast provider + picker"]
    end

    SENSE --> STATE --> SHELL
    TOP <--> CST
    TOP <--> LIN
    DRAW <--> LIN
```

### Core Subsystems

#### 5.1 Reactive Sensing Loop
- **Problem:** a launcher that renders once goes stale and flickers when it redraws.
- **Mechanism:** the signals in [§3](#3-engineering-methodology) feed `HardwareBridge` → `StateEngine`. `renderTopBar()` handles structure; `updateTopBarTelemetryInPlace` handles drawable and text deltas. `hardware.onForegroundResume()` / `onForegroundPause()` scope the pulse and observers to the foreground, with a single refresh on resume.
- **Invariant:** hover states and anchored popovers are never torn down by telemetry.

#### 5.2 Multi-Distro Workspace Model
- **Problem:** Linux distros appear as one indistinct app, or not at all.
- **Mechanism:** `EntropicLinuxBridge` merges launcher-component entries with provider rows into `entropic-distro:<id>` launch keys, so even distros without a manifest alias appear with zero duplicates, a custom monogram / icon, and live `LIVE` / `LINUX` badges. Launch, Safe 2D, Suspend, Stop, and Open Console go through EntropicLinux's trampolines.
- **Invariant:** with EntropicLinux absent, `isInstalled()` is O(1) false and nothing Linux-related is rendered.

#### 5.3 Compact Desktop App Drawer
- **Problem:** full-screen drawers are wrong on monitors.
- **Mechanism:** `AppDrawerPopupView` opens anchored above the dock's **Apps** button. **Start Menu** is a 2-pane layout (Pinned, live Recent apps, Quick Places, 3-column grid). **Ubuntu App Collection** is a desktop-style grid. Both carry a live Linux distro strip with right-click session controls, plus `Pin to Empty Tile` / `Pin to Dock`.
- **Invariant:** never a full-screen overlay.

#### 5.4 Modular Grid, Presets & Theme Studio
- **Mechanism:** the workspace grid scales `1×1`–`4×8` with cells subdividable to `4×4`; dense grids switch to hairline seams. One-click presets with undo history. **Theme Studio** offers a live desktop preview (rolled back on cancel), a harmonic palette generator with token locking, a 24-swatch picker with hex input, a keyless Iconify SVG browser, and Wallhaven / local wallpapers.
- **Invariant:** the default theme (`Datum Graphite`) is built from `DatumTokens`.

#### 5.5 Input, Display & Audio Routing
- **Mechanism:** the pointer engine covers hover, right-click, and keyboard shortcuts (`Esc`, `Alt+Space`, digit slots `1–9`). Phone ↔ TV scale profiles switch automatically on display attach. Miracast audio is preserved on TV. Optional grant-once `MEDIA_ROUTING_CONTROL` (via Shizuku) routes audio to TV / Bluetooth / PC. An optional Accessibility bridge provides Sleep, the Power Dialog, and Recents.
- **Invariant:** every privileged bridge is opt-in and degrades gracefully when not granted.

<img src="assets/rule.svg" alt="" width="880">

<a name="6-coverage--capabilities-matrix"></a>
<h2><img src="assets/sections/06.svg" alt="6. Coverage &amp; Capabilities Matrix" width="880"></h2>

| Area | Coverage |
| :--- | :--- |
| **Workspace presets** | `Workstation` (2×3) · `TV Cast` · `Ubuntu Deck` · `Dense 3×6` · `Clean Canvas` — one click, with undo |
| **Grid** | `1×1` to `4×8` outer cells; up to `4×4` sub-tiles per cell |
| **Display profiles** | `Phone` ↔ `TV`, auto-switched on display hot-plug (including startup projection) |
| **Drawer layouts** | Start Menu · Ubuntu App Collection |

| Input | Pointer | Keyboard | Touch |
| :--- | :---: | :---: | :---: |
| Context menu (tiles, dock, drawer, canvas) | Right-click | — | Long-press |
| Hover highlight | ✓ | — | — |
| Drawer / slot shortcuts | — | ✓ | — |
| Pin, edit, undo | ✓ | ✓ | ✓ |

| Optional bridge | Mechanism | Default |
| :--- | :--- | :--- |
| **Shizuku audio routing** | Grant-once `MEDIA_ROUTING_CONTROL` | Off |
| **Accessibility** | `EntropicAccessibilityService` — Sleep, Power Dialog, Recents | Off |
| **Notification Listener** | `EntropicNotificationListenerService` — 5-field forward-to-EntropicLinux spool | Off (Settings → Display, audio & Linux) |

<img src="assets/rule.svg" alt="" width="880">

<a name="7-suite-integration-contracts"></a>
<h2><img src="assets/sections/07.svg" alt="7. Suite Integration Contracts" width="880"></h2>

**Standalone Mode.** Workspace, drawer, themes, and routing all work with no peer installed. Zero Linux or Cast chrome is shown.

**Paired with EntropicLinux** (`com.entropic.linux`) — implemented:
- **Component-aware catalog:** `<activity-alias>` entries keep their own icon and label (`pkg/cls` dedupe).
- **Provider sync:** `content://com.entropic.linux.provider/distros`, plus a `ContentObserver` for live updates. Consumed columns: `is_running`, `session_phase`, `gui_tier`, `display_slot`, `adapter_score`, `custom_label`, `custom_icon_uri`, `drawer_pinned`, `pid_count`, `rss_mb`.
- **Session controls:** `LAUNCH`, `SAFE_2D`, `SUSPEND`, `STOP`, and `OPEN_CONSOLE` via `EXTRA_UI_ACTION` to `DistroLaunchTrampolineActivity` / `DistroControlTrampolineActivity` (signature-gated by `com.entropic.linux.permission.CONTROL_SESSION`).
<img src="assets/datum-palette.svg" alt="ENTROPIC // DATUM palette" width="880">

- **Surfaces:** top-bar **Linux** dropdown (deployed and live counts, Launch, Safe 2D, Dock pin, Console) and the Start Menu Linux strip.
- **Notification spool:** opt-in forward to EntropicLinux.

**Paired with EntropicCast** (`com.entropic.cast`) — implemented:
- **Top-bar Cast pill** (`CastDropdownPopover`) observes `content://com.entropic.cast.provider/state` and updates in place: `Cast` → `Cast · Probing` → `Cast · <device>` → `Cast · Blocked`.
- **7-step dropdown** driven by signature-gated `ContentProvider.call()` (`check_wifi`, `scan_devices`, `probe_and_solve`, `start_cast`, `save_cast`), guarded by `com.entropic.cast.permission.CONTROL_CAST`. The MediaProjection consent `PendingIntent` launches from EntropicUI's foreground process; a 1-tap **Stop** is included.
- **Fallback:** if EntropicCast is missing, `openPicker()` returns false and EntropicUI falls back to Android's Cast settings.

<img src="assets/rule.svg" alt="" width="880">

<a name="8-design-language-entropic--datum"></a>
<h2><img src="assets/sections/08.svg" alt="8. Design Language (ENTROPIC // DATUM)" width="880"></h2>

- **Surfaces:** `#111214` ground · `#191B1E` plate · `#0A0B0C` well · `#22252A` hover · `#2A2D32` rule · `#474C54` active rule
- **Accents:** `#E05A2B` signal (`#24E05A2B` wash) · `#7DA678` proven · `#D4A14A` caution · `#C94A4A` stop
- **Ink:** `#ECEAE4` primary · `#9E9C94` secondary · `#63615A` muted

**In-repo implementation:** `DatumTokens.kt` (`HEX_GROUND`, `HEX_SIGNAL`, …, plus a paper palette), `DatumDrawables.kt`, `DatumAnchors.kt`. `ThemeState` defaults in `StateEngine.kt` (`Datum Graphite`) resolve to these tokens.

<img src="assets/rule.svg" alt="" width="880">

<a name="9-repository-layout--building"></a>
<h2><img src="assets/sections/09.svg" alt="9. Repository Layout &amp; Building" width="880"></h2>

```text
EntropicUI/
└── app/
    ├── module.toml                           # CodeAssist build definition (no Gradle files)
    └── src/main/
        ├── AndroidManifest.xml
        ├── kotlin/com/entropic/ui/
        │   ├── MainActivity.kt               # Desktop shell, top bar, grid, dock
        │   ├── StateEngine.kt                # State, presets, themes, scale profiles
        │   ├── HardwareBridge.kt             # Sensing loop, Shizuku routing, Accessibility bridge
        │   ├── EntropicLinuxBridge.kt        # Linux provider, trampolines, distro catalog
        │   ├── EntropicCastBridge.kt         # Cast provider state and control calls
        │   ├── CastDropdownPopover.kt
        │   ├── AppDrawerPopupView.kt         # Start Menu / Ubuntu App Collection
        │   ├── SearchCapsuleView.kt
        │   ├── SettingsDrawerView.kt
        │   ├── ThemeStudioModal.kt
        │   ├── WorkspaceViews.kt             # Tiles and sub-tiles
        │   ├── InputAndMenus.kt              # Pointer, keyboard, context menus
        │   ├── EntropicNotificationListenerService.kt
        │   ├── AssetEngine.kt, VectorKit.kt  # Wallpapers and icons, vector drawing
        │   └── Datum{Tokens,Drawables,Anchors}.kt
        └── res/                              # drawable, values, xml
```

### Build Contract
- **Package ID:** `com.entropic.ui` (`versionName 1.0`, `versionCode 1`)
- **SDK / Java:** `minSdk 30`, `compileSdk 36`, `targetSdk 36`, Java 8, `nonTransitiveRClass = true`
- **Dependencies:** `kotlin-stdlib` only
- **Build Environment:** Android CodeAssist via `app/module.toml` (no Gradle build files; no NDK)
- **Recommended Host Settings:** Set EntropicUI as the Home app. Optionally grant Shizuku `MEDIA_ROUTING_CONTROL` for audio routing and enable the Accessibility bridge / Notification Listener from Settings.

<img src="assets/rule.svg" alt="" width="880">

<a name="10-deep-dive-docs--status"></a>
<h2><img src="assets/sections/10.svg" alt="10. Deep-Dive Docs &amp; Status" width="880"></h2>

- [`CHANGELOG.md`](CHANGELOG.md) — shipped overhaul history and the diagnosed-and-fixed bug log.
- Sibling repos: [EntropicLinux](https://github.com/chiefentropyofficer/EntropicLinux) · [EntropicCast](https://github.com/chiefentropyofficer/EntropicCast).
- **Roadmap (unshipped, checked against the live tree):**
  - Drag-and-drop tile reordering and drag-from-drawer placement (mouse and touch).
  - Multi-desktop / virtual workspace pages in the top bar with keyboard switching.
  - Portrait / foldable layout option (the activity is currently locked to `sensorLandscape`).
  - Arrow-key grid traversal and `Enter` to launch inside the App Drawer.
  - Notification counter badges on tiles and dock icons, plus an Android icon-pack loader.
