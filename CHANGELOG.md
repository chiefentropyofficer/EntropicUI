# Changelog

Session history moved out of `README.md`, which describes only what the system is today.

## Unreleased — Audit Round 16

| # | Severity | Issue | Resolution |
|---|----------|-------|------------|
| F1 | Low-Medium | `adapter.bondedDevices` ran a synchronous Bluetooth-stack binder round-trip on the UI thread on every tray click (twice over, counting the popover's own paired enumeration), plus every BT broadcast and audio-callback refresh | Bonded-set enumeration moved to HardwareBridge's ioPool; the bonded list lands in `RuntimeState.pairedBtDevices` (state re-checked at post time so a mid-task BT-off never publishes stale enabled data); the Bluetooth popover renders from the store and re-renders via a signature-gated listener (the volume popover's r12 L-2 pattern) — `getPairedBluetoothDevices()`/`BluetoothDeviceSummary` deleted |
| F2 | Low | Bitmap cache keys were split-brained: import/download wrote the bare `fileName` while reads used `fileName\|width` — the same bitmap landed under two keys, and no `loadBackdropBitmap` read could ever hit the import's entry | One canonical `"$fileName\|$decodeWidth"` key: import/download write the full-width (1920) entry, `getCachedBitmap` serves that entry, and post-restart the canvas render's full-width entry serves tiles and the studio skeleton too (previously each decoded its own width) |
| F3 | Low | Drop-folder SAF grants were taken on every folder pick and never released — persisted-grant slot bleed (512 per app) and read access kept alive on abandoned folders | The previous folder's grant is released (guarded; same-folder re-picks skip it) before the new one is taken |

## Unreleased — Audit Rounds 13–15

Incremental audit-driven repair rounds over the Desktop Overhaul below, applied via
the round-bundle workflow (`entropicui-round13/14/15-fixes.bundle`).

### Round 13 (355f082 — "apply round-13 audit fixes (M-1..M-11, L-1..L-7, L-14)")
Drawer/dock geometry correctness: measured dock-rect insets for the app drawer
sheet, drawer visibility in re-render signatures, RTL physical-side derivation for
left/right docks, non-rendering SVG container skipping (`defs`/`clipPath`/`mask`
nesting), cast popover state-read failure marking (`readFailed`), cast-bridge
duplicate-save dedup, tray-item reorder guards, and a live Linux strip in both
drawer modes.

### Round 14 (1947e8b — "apply round-14 audit fixes (H-1, M-1..M-5, L-1..L-12)")
The cast dropdown's ASK_SAVE poll fall-through (H-1: the poll survives the save
prompt so a stream dying behind it still surfaces ERROR), profile-aware bottom
insets and Phone↔TV auto-switch re-anchoring, distro-read failure propagation into
the store/catalog contract, search/drawer typing-session restore across in-place
rebuilds, `isShizukuServiceAlive` daemon-semantics fix, checked-compress failure
surfacing for imported icons, and the checkWifi transient-failure save-list guard.

### Round 15 (this round)
| # | Severity | Issue | Resolution |
|---|----------|-------|------------|
| R1/R6 | Medium | `readOk` set before the row/column reads in both provider bridges — a mid-read provider death (CursorWindow refill) published a TRUNCATED list as a good snapshot | Marker set only after every row/column is consumed |
| R2 | Medium | readFailed path skipped the `appCatalogVersion` bump after the forced catalog reload — drawer/search never re-rendered on an app install during a failed Linux read | Bump the version on the readFailed path (Linux fields keep last-good) |
| R3 | Medium | checkWifi call failure on first entry re-prompted Save for an already-saved cast (second Save = duplicate profile row); provider-answered soft errors wrongly discarded valid saves | `callFailed` distinguishes call failure from soft error; bounded retry on unknown save-state; every ASK_SAVE transition gated on a known save-state |
| P8 | Low | Dead provider rendered as "Wi-Fi disconnected" with a dead Open Wi-Fi button | The bridge's real fault card (Open EntropicCast) is surfaced instead |
| R4 | Medium | Drawer `close()` left the search field focused inside the hidden card — reopen auto-summoned the IME | `clearFocus()` on close |
| R7 | Low | `hasFocus()` used as "IME deliberately up" proxy — a BACK-dismissed IME was re-summoned by rebuilds | IME re-summon gated on real IME visibility (`rootWindowInsets`, minSdk 30) |
| R8 | Low | Capsule's focus restore fired the focus listener → runQuery → selection/scroll reset on a mid-typing rebuild | Programmatic restore suppresses the listener's query |
| R5 | Medium | The L-12 posted drawer geometry sync ran BEFORE the traversal that measures the rebuilt dock — est→measured flip-flop, double chrome rebuild, 4px weld jump | One-shot pre-draw listener (layout-ordered) instead of a bare post |
| R9 | Low | VectorMaskHelper's shared-drawable fallback arms mutated the caller's shared icon bounds | Private-copy path unchanged; shared arm saves/restores bounds around the draw |
| P1 | Medium | Settings drawer signature omitted `customThemes` — Library deletions left a stale preset list that re-activated deleted themes | Custom-theme names are signature members |
| P2 | Medium | Icon-only `GlyphButtonView`s (close/undo/lock/reorder) invisible to TalkBack | `label` parameter → contentDescription, set at every call site |
| P3 | Medium | GlyphDrawable hardcoded dark-palette battery/badge status colors — light themes got dark badges | Theme-aware `statusOkColor`/`statusStopColor` (caller-themed) |
| P4 | Low | A stale `searchQuery` silently swallowed settings deep links | Deep-link opens clear the filter |
| P5 | Low | "Status tray" Reset force-restored `trayEnabled` (Workspace chrome's) and skipped the 24h/date toggles it renders | Section reset scoped to its own controls |
| P6 | Low | Drawer close mid-drag: drag-dimmed scrim stuck for the next open; in-flight gesture kept blind slider writes until finger-up | Scrim restored on close; slider self-cancels when hidden; value writes gated on an open drawer |
| P7 | Low | Viewport size/density in neither open-sheet signature — stale chrome across HDMI/cast/fold changes | Viewport+density signature members and `onSizeChanged` re-anchors (both sheets) |
| P9 | Low | Manual canvas/wallpaper picks desynced the studio's `darkMode` draft; name-only Library draft highlight mis-highlighted same-named themes | Polarity synced at every canvas-changing pick; highlight is structural |
| P10a | Low | Root `<svg transform="scale(k)>` scaled geometry but not stroke width/dash | Root transform's scale folded into the stroke scale |
| P10c | Low | Fresh `DashPathEffect` + intermediates per dashed shape per draw | Per-shape effect cache; rebuilt only when the fit scale changes |
| P10d | Low | Slider touch surface was only the 24dp bar (label/badge taps dead) | Whole row forwards touches to the bar (48dp guidance) |
| P10e | Low | `GlyphButtonView` had no pressed-state visual | Pressed wash via `setPressed`/`applyBg` |
| P10f | Low | `EntropicSwitch` never exposed checked state to TalkBack | contentDescription carries on/off and announces on toggle |
| P11 | Low | 240dp sheet floor + dock inset pushed the drawer sheet ~26dp off-screen on compact displays | Width clamped to the space beside the dock |
| P10b | — | **Not applied — audit finding contradicts the SVG spec.** SVG 1.1/2 state S reflects only after C/c/S/s and T only after Q/q/T/t, exactly what the parser does (`w3.org/TR/SVG11/paths.html` §8.3.5–8.3.6); "fixing" it would deviate from every conformant renderer | Parser left spec-correct |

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
