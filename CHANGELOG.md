# Changelog

Session history moved out of `README.md`, which describes only what the system is today.

## Unreleased — Audit Round 17

| # | Severity | Issue | Resolution |
|---|----------|-------|------------|
| M-1 | Medium | `layoutState.searchEnabled` is a structural render input of `renderTopBar()` (the Search segment) but was missing from `buildTopBarSignature()` — toggling "Show Search in top rail" / canvas "Hide Search" re-rendered nothing, and the leftover segment clicked through to a capsule that early-returns when disabled (a permanently dead button until an unrelated sig member changed) | `searchEnabled` joins the top-bar signature |
| M-2 | Medium | `theme.canvasImageFile` picks transparent-tile ink (fixed dark ink over a wallpaper vs theme ink) but was only in `canvasSig` (canvas render) — adding/removing a wallpaper left tile text/icon colors stale until an unrelated workspace change | `canvasImageFile` joins the workspace signature |
| M-3 | Medium | `activeProfile` gates rail padding, text caps, cast width, anchors, dock slot sizes and the Phone/TV readout in both top-bar and workspace renders, but appeared in neither signature — with Phone/TV scales customized equal, a profile switch (incl. the auto Phone↔TV switch) rendered mixed-profile chrome; the drawer/settings signatures got `activeProfile.name` in round-14, these two never did | `activeProfile.name` joins both signatures |
| M-4 | Medium | `onForegroundPause()` stopped only the 4s pulse — every observer/receiver stayed registered, so a paused HOME launcher (paused most of its life) ran full catalog re-enumerations with icon loads on every Linux provider `notifyChange`; the documented "scope the pulse and observers to the foreground" contract was half-true | Sensing stack extracted into `registerSensors()`/`unregisterSensors()`; pause unregisters all sensors, resume re-registers + single refresh; provider observers additionally require the sensing stack (`ensure*ProviderObserver`), so a probe landing after pause cannot re-register an observer while hidden |
| M-5 | Medium | Provider probes (no-timeout `ContentResolver` reads) shared the single-threaded ioPool with BT enumeration, Shizuku probes and drop-folder scans — a hung-but-alive provider stalled ALL telemetry, and the pulse piled tasks behind the hang unbounded | Linux and Cast probes each get a dedicated daemon pool with a main-thread in-flight guard (pulse probes skip while one is in flight; a skipped observer-driven reload self-heals on the next pulse); `refreshCatalogAndLinuxAsync` falls back to the catalog-only ioPool path when a probe is busy so package events still land |
| M-6 | Medium | The Start Menu Pinned↔Recent dedup compared raw launch keys: dock pins are canonicalized (`entropic-distro:<id>`) while recents record the launched ALIAS component, so one distro rendered in both panes; legacy dock state holding both key forms rendered two Pinned rows | Both comparisons run through `canonicalDockKey` (the same contract as every other pinned site in the file); Pinned rows dedupe by canonical key before resolving |
| M-7 | Medium | A dead/crash-looping EntropicCast provider made the dropdown loop "Checking Wi-Fi connection…" forever (unbounded 1.2s retry) — the round-15 P8 fault card needs the state `query()` to succeed to be reachable; `FIX_OPEN_APP` also ignored `openPicker()`'s boolean | Bounded readFailed retries (3) escalate to the same BRIDGE_UNAVAILABLE "Open EntropicCast" card; `FIX_OPEN_APP` falls back to Android Cast settings when `openPicker()` returns false |
| M-8 | Medium | `fill="url(#gradient)"` fell into `parseSvgColor` → null → `?: Color.BLACK` — every gradient-referencing shape rendered as a black blob | Gradient references degrade honestly: no invented flat fill (stroke still renders), and the shape stays tintable (`usesCurrentColor`) so mono-color contexts paint it flat; a full gradient implementation remains larger surgery |
| L-1 | Low | Opening/closing the settings drawer notified the store on no path (open) / only when a slider highlight happened to be armed (close's `clearHighlight`), so the gear glyph's r11 L-1 active bit lagged | `store.requestRender()` (a pure notify-listeners poke, no state change, no save) at the end of `open()` and `close()` |
| L-2 | Low | A display powered on from standby only fires `onDisplayChanged` — no attach event — so a launcher started while the display was in standby (forced to PHONE) stayed stuck in PHONE scale while projecting | The display-change fallthrough promotes PHONE→TV on the projecting rising edge only (a manual PHONE choice while projecting survives unrelated display events; mid-session standby never flaps) |
| L-3 | Low | Workspace anchors are computed from `rootFrame` at render time, but no signature member and no hook re-rendered on a pure multi-window resize — compact/full margin classification went stale (the drawer/settings sheets fixed this class in round-15 P7) | Viewport `width×height` joins the workspace signature, and the shell layout-change listener re-runs `renderDirtyLayers()` on size change (no-op for unchanged sigs; its own w/h guard stops re-entry) |
| L-4 | Low | r16 F1's "state re-checked at post time" was actually checked at ioPool task time and captured by the posted lambda — a BT-off landing between the check and the post republished stale enabled=true data | `adapter?.isEnabled` is evaluated INSIDE the posted lambda (one lightweight boolean binder read on main per refresh; the heavy bonded-set enumeration stays on ioPool) |
| L-5 | Low | The Linux bridge's `optStr/optInt/optBool` wrapped column reads in `runCatching` with fallbacks — a deterministic per-column failure (e.g. CursorWindow row-too-big) silently dropped/defaulted rows and still set `readOk`, publishing a truncated list as a GOOD snapshot; asymmetric with the cast bridge's non-swallowing `strCol/intCol/floatCol` | The helpers let column-read exceptions escape to the read loop's outer `runCatching` → `readFailed=true` → last-good kept and retried (R1's "every row/column consumed" contract now enforced at the column level) |
| L-6 | Low | The drawer footer's Console link is chrome gated on `entropicLinuxInstalled`, which was in neither the chrome tag nor the data signature — a peer (un)install mid-open left the link stale in both directions | `entropicLinuxInstalled` joins `currentChromeTag()` (the data signature already trips on install; the chrome now rebuilds with it) |
| L-7 | Low | Named-color support was limited to Android's ~22 `Color.parseColor` basics — `fill="orange"` rendered black, `stroke="orange"` vanished entirely | The full CSS3 extended keyword set (148 incl. `rebeccapurple`) is a lookup table ahead of the parseColor fallback |
| L-8 | Low | `opacity`/`fill-opacity`/`stroke-opacity` were ignored entirely; zero-length dasharray entries were treated as unset (spec: "0 4" + round caps = dotted line) | Opacity channels inherit down the group stack (pre-multiplied `eff*` fields) and scale the shape's fill/stroke alpha at draw (per-shape approximation — group opacity does not flatten first); dasharray accepts zero entries, rejects all-zero/negative, and doubles odd lists per SVG 1.1 §11.4 (DashPathEffect needs even arrays) |
| L-9 | Low | The tag scanner had no comment awareness — `<path>` inside `<!-- … -->` rendered as live geometry on top of the real one | XML comments are stripped before scanning |
| L-10 | Low | Two spec-default deviations: fill omitted while stroke set was treated as `fill:none` (spec initial fill is black — every conformant renderer paints a black fill under the stroke), and default stroke-width was 1.5 (spec: 1) | Both now spec-conformant |
| L-11 | Low | The root `<svg>` transform comment said "applies outside the viewport transform per spec" but `postConcat` composed it INSIDE the fit — identical for pure scales, mistranslated for translate-bearing root transforms when fit scale ≠ 1 | `preConcat` (M = T · fit), verified against SVG2: "The transform should be applied as if the 'svg' had a parent element with that transform set" |
| T-1 | Trivial | CHANGELOG cited round 13 as `355f082`; the actual commit is `359f082` | Fixed |
| T-2 | — | **Not applied — needs the owner's decision.** No LICENSE file: the repo is public and suite-framed but all rights are reserved by default; picking a license is not an implementable code fix | — |
| T-3/T-4 | — | **Not applied — README/PRs are outside this round's scope** (the README is under owner rewrite; the two stale Dec-25 PRs are GitHub-side; T-4's pulse/HID wording is a docs-only claim) | — |

## Unreleased — Audit Round 16

| # | Severity | Issue | Resolution |
|---|----------|-------|------------|
| F1 | Low-Medium | `adapter.bondedDevices` ran a synchronous Bluetooth-stack binder round-trip on the UI thread on every tray click (twice over, counting the popover's own paired enumeration), plus every BT broadcast and audio-callback refresh | Bonded-set enumeration moved to HardwareBridge's ioPool; the bonded list lands in `RuntimeState.pairedBtDevices` (state re-checked at post time so a mid-task BT-off never publishes stale enabled data); the Bluetooth popover renders from the store and re-renders via a signature-gated listener (the volume popover's r12 L-2 pattern) — `getPairedBluetoothDevices()`/`BluetoothDeviceSummary` deleted |
| F2 | Low | Bitmap cache keys were split-brained: import/download wrote the bare `fileName` while reads used `fileName\|width` — the same bitmap landed under two keys, and no `loadBackdropBitmap` read could ever hit the import's entry | One canonical `"$fileName\|$decodeWidth"` key: import/download write the full-width (1920) entry, `getCachedBitmap` serves that entry, and post-restart the canvas render's full-width entry serves tiles and the studio skeleton too (previously each decoded its own width) |
| F3 | Low | Drop-folder SAF grants were taken on every folder pick and never released — persisted-grant slot bleed (512 per app) and read access kept alive on abandoned folders | The previous folder's grant is released (guarded; same-folder re-picks skip it) before the new one is taken |

## Unreleased — Audit Rounds 13–15

Incremental audit-driven repair rounds over the Desktop Overhaul below, applied via
the round-bundle workflow (`entropicui-round13/14/15-fixes.bundle`).

### Round 13 (359f082 — "apply round-13 audit fixes (M-1..M-11, L-1..L-7, L-14)")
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
