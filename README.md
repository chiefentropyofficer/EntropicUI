# EntropicUI

**A zero-dependency, desktop-first Android Home Launcher engineered for wireless projection, external displays, pointer + keyboard workstations, and seamless coexistence with [EntropicLinux](https://github.com/chiefentropyofficer/entropiclinux).**

EntropicUI rejects the stretched-phone aesthetic of conventional Android launchers. Built directly on the native Android SDK and `kotlin-stdlib` with **zero AndroidX, Material, or third-party framework bloat**, it turns an Android phone or tablet into a responsive, flat hairline-framed desktop shell — whether running completely standalone or paired alongside EntropicLinux's bare-metal ARM64 Linux container hypervisor.

---

## Core Architecture

```
+---------------------------------------------------------------------------------+
| [Cast]  [Session]  [Linux · N Live*]            [Drop APK*] [Vol][BT][WiFi][Bat][Clock][Gear][Pwr] |
+---------------------------------------------------------------------------------+
|                                                                                 |
|   +-------------------------------+   +------------------+------------------+   |
|   |                               |   |    Subtile 1     |    Subtile 2     |   |
|   |         Hero Tile 1           |   +------------------+------------------+   |
|   |     (Custom SVG / Wallhaven   |   |    Subtile 3     |    Subtile 4     |   |
|   |      / Live Linux Badge)      |   +------------------+------------------+   |
|   +-------------------------------+                                             |
|                                                                                 |
|                      [  Floating Search Capsule (AABB-Solved)  ]                |
+---------------------------------------------------------------------------------+
| [Apps] |  [Pinned App]  [Pinned App]  [+ Pin]                   | 2:1 · Phone   |
+---------------------------------------------------------------------------------+
                                                             * Shown only when active / installed
```

### What Makes EntropicUI Different

1. **Real-Time Reactive Sensing (Not a Static Renderer)**
   - **Live Package & Component Watchers:** Combines Android's official `LauncherApps.Callback` with package lifecycle broadcasts (`PACKAGE_ADDED`, `PACKAGE_REMOVED`, `PACKAGE_CHANGED`, `PACKAGE_REPLACED`) so app installs, uninstalls, and `<activity-alias>` enable/disable events update the workspace, dock, search index, and open app drawer live.
   - **Precision Hardware & Clock Telemetry:** Minute-aligned clock scheduling synchronized with `ACTION_TIME_TICK` / timezone changes, live `AudioManager.AudioDeviceCallback` + `Settings.System` volume observer, DisplayManager hot-plug auto-switching (`Phone` ↔ `TV` profiles including startup projection detection), HID mouse/keyboard sensing, Wi-Fi RSSI, `0.1°C` battery thermals, and incoming Drop Folder APK detection.
   - **Flicker-Free In-Place Updates:** Continuous telemetry updates mutate active tray drawables and text handles in place instead of tearing down and recreating the top bar, keeping mouse hover highlights and anchored popovers rock-solid.

2. **Desktop App Drawer (Start Menu + Ubuntu App Collection)**
   - A compact, anchored popup opened from the dock's **Apps** button — **never** a full-screen mobile overlay.
   - Switch instantly between two desktop paradigms:
     - **Start Menu:** Windows-style 2-pane split with Pinned (Dock), live-tracked Recent apps, Quick Places, and a 3-column desktop app grid.
     - **Ubuntu Grid:** Modern Ubuntu App Collection with category pills (`All`, `Recent`, `Linux`, `Media`, `Web`, `Tools`, `Games`, `System`), instant fuzzy search, and spacious hoverable icon tiles.
   - Supports mouse right-click and touch long-press on any entry to **Launch**, **Pin/Unpin to Dock**, **Pin to Empty Desktop Tile**, or open **App Info**.

3. **Independent by Default, Supercharged with EntropicLinux**
   - **Standalone Guarantee:** EntropicUI has zero hard dependency on EntropicLinux. When EntropicLinux is not installed, zero Linux UI chrome is rendered and zero cross-app overhead is incurred.
   - **Automatic Coexistence Discovery:** When `com.entropic.linux` is installed alongside EntropicUI:
     - **True `<activity-alias>` Support:** Component-aware catalog enumeration preserves every enabled EntropicLinux "Show in App Drawer" distro icon with its exact alias icon and label instead of collapsing by `packageName`.
     - **All-Distro Provider Sync:** Queries `content://com.entropic.linux.provider/distros` asynchronously and registers a `ContentObserver` so all deployed distributions — even those without static manifest aliases — appear with zero duplicates, live status badges (`LIVE` / `LINUX`), and custom monogram/icon rendering.
     - **Top-Bar Linux Systems Dropdown:** Surfaces an anchored **Linux** pill in the top bar displaying deployed count, live running count, 1-click Launch, Safe 2D launch, Dock pinning, and direct Console access.
     - **Start Menu Linux Strip:** Adds a compact live distro strip directly inside the bottom-right App Drawer with right-click session controls.

4. **Desktop-First Customization Without Friction**
   - **2-Level Modular Grid:** Scale from `1×1` up to `4×8` outer cells, with any cell independently subdividable up to `4×4` sub-tiles.
   - **1-Click Desktop Workspace Presets:** Instantly switch between `Workstation`, `TV Cast`, `Ubuntu Deck`, `Dense 3×6`, and `Clean Canvas` with full undo history.
   - **Pointer + Touch Parity:** Instant mouse right-click AND touch long-press open the same floating desktop context menu on tiles, dock icons, drawer entries, and wallpaper canvas.
   - **Theme Studio with Live Desktop Preview:** Real-time background preview (auto-reverts on cancel), harmonic palette generator with token locking, 24-swatch visual color picker + custom hex input, keyless Iconify SVG browser, and Wallhaven / local wallpaper manager.
   - **Display & Audio Routing Architecture:** Built-in TV-first Miracast audio preservation, plus optional grant-once `MEDIA_ROUTING_CONTROL` (via Shizuku) for direct TV / Bluetooth / PC output routing and optional privacy-locked Accessibility bridge for Sleep, Power Dialog, and Recents.

---

## Bug Hunt — Diagnosed & Fixed

| # | Severity | Issue | Root Cause | Resolution |
|---|----------|-------|------------|------------|
| 1 | **Critical** | EntropicLinux "Show in App Drawer" distro icons never appeared in EntropicUI | `AppCatalog.loadLaunchableApps()` collapsed entries with `.distinctBy { it.packageName }`, discarding all `com.entropic.linux` `<activity-alias>` entries; `InstalledApp` lacked `ComponentName` launch keys; no `LauncherApps.Callback` or package receiver existed | Rebuilt `AppCatalog` around `LauncherApps.getActivityList()` + `ComponentName` deduplication (`pkg/cls`), composite `launchKey` support (`pkg`, `pkg/cls`, `entropic-distro:<id>`), and live `EntropicLinuxBridge` provider merging with zero duplicates |
| 2 | **Critical** | Entire app acted as a static state renderer with stale icons, delayed clock, and missed hardware changes | No `LauncherApps.Callback`, no `ACTION_PACKAGE_*` receiver, no `AudioDeviceCallback` or volume `ContentObserver`, arbitrary 15s clock timer, and workspace signatures ignored catalog/distro updates | Built live reactive sensing loop (`LauncherApps.Callback`, package receiver, minute-boundary + `ACTION_TIME_TICK` clock, `AudioDeviceCallback`, `Settings.System` observer, `DistroContentProvider` observer, and foreground-only 4s telemetry pulse) |
| 3 | **High** | Top bar flickered and dropped hover states on every battery/volume tick | `renderTopBar()` ran `topBar.removeAllViews()` on any telemetry change | Separated structural top-bar rebuilds from in-place live drawable & text updates (`updateTopBarTelemetryInPlace`) |
| 4 | **High** | Double full hardware & SAF disk scan on every `onResume()` | `MainActivity.onResume()` called both `hardware.start()` (which called `refreshAll()`) and `hardware.refreshAll()` back-to-back | Replaced with clean `hardware.onForegroundResume()` / `hardware.onForegroundPause()` lifecycle hooks |
| 5 | **Medium** | External display already connected at launcher startup failed to auto-switch to `TV` scale profile | `refreshDisplays()` only triggered `autoSwitchProfiles` when `justAttached == true`, ignoring initial launch state | Added `isInitial = true` check during startup display probe |
| 6 | **Medium** | Touch users couldn't edit tiles or dock icons without hunting inside `Session -> Touch Edit Mode` | `attachDesktopContextMenu()` explicitly set `isLongClickable = false` | Enabled clean touch long-press coordinate capture alongside instant Bluetooth mouse right-click |
| 7 | **Medium** | Theme customization required memorizing raw `#RRGGBB` hex strings and didn't show live desktop changes | `ThemeStudioModal` only exposed text prompts for hex codes and deferred applying to `Apply Theme` | Added Live Desktop Preview toggle (with cancel rollback) and a 24-swatch Visual Color Picker + hex input |

---

## TODO & Roadmap

### Completed in This Overhaul
- [x] Real-time reactive sensing engine (`LauncherApps.Callback`, package broadcasts, minute-aligned clock, audio device & volume observers, foreground telemetry pulse, flicker-free in-place top bar)
- [x] Bottom-right floating popup App Drawer with switchable **Start Menu** and **Ubuntu App Collection** layouts (compact non-fullscreen desktop popup)
- [x] Component-aware `AppCatalog` fixing EntropicLinux `<activity-alias>` distro icons and unlocking all 22 distros via `EntropicLinuxBridge`
- [x] Top-bar EntropicLinux Systems quick-dropdown & Start Menu live distro strip (100% hidden when standalone)
- [x] Customization UX overhaul: touch long-press + mouse right-click parity, 1-click workspace presets, Theme Studio live preview & visual swatch color picker, Start Menu `"Pin to Empty Tile"` & `"Pin to Dock"`

### Planned / Next Milestones
- [ ] **EntropicLinux v1.0.0 Deep Telemetry Sync:** Consume extended `DistroContentProvider` v1.0.0 columns (`is_running`, `session_phase`, `gui_tier`, `adapter_score`, `custom_icon_uri`, `pid_count`, `rss_mb`) and live `notifyChange()` push broadcasts (already pre-wired forward-compatibly in `EntropicLinuxBridge.kt`)
- [ ] **EntropicLinux Live Session Controls:** Complete 1-click Suspend / Stop / Switch Display actions from EntropicUI's Linux dropdown once EntropicLinux v1.0.0 `DistroLaunchTrampolineActivity` authorizes `com.entropic.ui` UI actions
- [ ] **Drag-and-Drop Tile Reordering:** Direct mouse & touch drag-to-swap between workspace grid cells and drag-from-drawer-to-tile placement
- [ ] **Multi-Desktop / Virtual Workspaces:** Optional 2–4 switchable workspace pages in the top bar (`Workspace 1 | 2 | Linux`) with keyboard shortcut switching (`Ctrl+Alt+Arrow`)
- [ ] **Portrait / Foldable Adaptive Layout Option:** Optional orientation unlock setting (`Auto` / `Landscape Desktop` / `Portrait`) for handheld pocket use without sacrificing casting ergonomics
- [ ] **Keyboard Navigation Inside App Drawer:** Arrow-key grid traversal and `Enter` to launch directly from the bottom-right Start Menu / Ubuntu Grid search bar
- [ ] **Notification Counter Badges:** Unread-dot indicators on pinned tiles and dock icons built on the shipped `EntropicNotificationListenerService` (the 5-field forward-to-EntropicLinux spool bridge already ships, is off by default, and is enabled from Settings → Display, audio & Linux; strictly opt-in, privacy-locked)
- [ ] **Direct Tile Icon Pack Support:** Optional Android Icon Pack loader alongside the built-in keyless Iconify vector browser

---

## Building

EntropicUI is structured for **Android CodeAssist** via `app/module.toml` (no Gradle build files are included):
- **Package:** `com.entropic.ui`
- **SDK:** `minSdk = 30` (Android 11+), `compileSdk = 36`, `targetSdk = 36`
- **Language / Dependencies:** Pure Kotlin (`kotlin-stdlib` only — zero AndroidX / Material / Coroutines dependencies)
- **Java Target:** Java 8 (`nonTransitiveRClass = true`)
