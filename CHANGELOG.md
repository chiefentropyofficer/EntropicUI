# Changelog

Session history moved out of `README.md`, which describes only what the system is today.

## Unreleased — Desktop Overhaul

### Added
- Real-time reactive sensing engine: `LauncherApps.Callback`, package broadcasts, minute-aligned clock, audio device and volume observers, foreground telemetry pulse, flicker-free in-place top bar.
- Bottom-right floating popup App Drawer with switchable **Start Menu** and **Ubuntu App Collection** layouts (compact, non-fullscreen).
- Component-aware `AppCatalog` that fixes EntropicLinux `<activity-alias>` distro icons and surfaces all 22 distros via `EntropicLinuxBridge`.
- Top-bar EntropicLinux Systems quick-dropdown and Start Menu live distro strip (hidden when standalone).
- Customization UX: touch long-press + mouse right-click parity, 1-click workspace presets, Theme Studio live preview and visual swatch picker, Start Menu `Pin to Empty Tile` / `Pin to Dock`.
- EntropicLinux v1.0.0 telemetry consumption (`is_running`, `session_phase`, `gui_tier`, `adapter_score`, `custom_icon_uri`, `pid_count`, `rss_mb`) and live session controls (Launch, Safe 2D, Suspend, Stop, Open Console).
- EntropicCast integration: top-bar Cast pill and 7-step dropdown via `CastBridge`.

### Bug Hunt — Diagnosed & Fixed

| # | Severity | Issue | Root Cause | Resolution |
|---|----------|-------|------------|------------|
| 1 | **Critical** | EntropicLinux "Show in App Drawer" distro icons never appeared in EntropicUI | `AppCatalog.loadLaunchableApps()` collapsed entries with `.distinctBy { it.packageName }`, discarding all `com.entropic.linux` `<activity-alias>` entries; `InstalledApp` lacked `ComponentName` launch keys; no `LauncherApps.Callback` or package receiver existed | Rebuilt `AppCatalog` around `LauncherApps.getActivityList()` + `ComponentName` deduplication (`pkg/cls`), composite `launchKey` support (`pkg`, `pkg/cls`, `entropic-distro:<id>`), and live `EntropicLinuxBridge` provider merging with zero duplicates |
| 2 | **Critical** | Entire app acted as a static state renderer with stale icons, delayed clock, and missed hardware changes | No `LauncherApps.Callback`, no `ACTION_PACKAGE_*` receiver, no `AudioDeviceCallback` or volume `ContentObserver`, arbitrary 15s clock timer, and workspace signatures ignored catalog/distro updates | Built live reactive sensing loop (`LauncherApps.Callback`, package receiver, minute-boundary + `ACTION_TIME_TICK` clock, `AudioDeviceCallback`, `Settings.System` observer, `DistroContentProvider` observer, and foreground-only 4s telemetry pulse) |
| 3 | **High** | Top bar flickered and dropped hover states on every battery/volume tick | `renderTopBar()` ran `topBar.removeAllViews()` on any telemetry change | Separated structural top-bar rebuilds from in-place live drawable & text updates (`updateTopBarTelemetryInPlace`) |
| 4 | **High** | Double full hardware & SAF disk scan on every `onResume()` | `MainActivity.onResume()` called both `hardware.start()` (which called `refreshAll()`) and `hardware.refreshAll()` back-to-back | Replaced with clean `hardware.onForegroundResume()` / `hardware.onForegroundPause()` lifecycle hooks |
| 5 | **Medium** | External display already connected at launcher startup failed to auto-switch to `TV` scale profile | `refreshDisplays()` only triggered `autoSwitchProfiles` when `justAttached == true`, ignoring initial launch state | Added `isInitial = true` check during startup display probe |
| 6 | **Medium** | Touch users couldn't edit tiles or dock icons without hunting inside `Session -> Touch Edit Mode` | `attachDesktopContextMenu()` explicitly set `isLongClickable = false` | Enabled clean touch long-press coordinate capture alongside instant Bluetooth mouse right-click |
| 7 | **Medium** | Theme customization required memorizing raw `#RRGGBB` hex strings and didn't show live desktop changes | `ThemeStudioModal` only exposed text prompts for hex codes and deferred applying to `Apply Theme` | Added Live Desktop Preview toggle (with cancel rollback) and a 24-swatch Visual Color Picker + hex input |
