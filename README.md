# Spatial Agent Ops Room

A multi-window spatial operations room for AI agent fleets, built with
Kotlin and the **PICO Spatial SDK** for PICO OS 6 (Track A: Android/Kotlin,
PICO Space Program — Build with AI).

Instead of alt-tabbing between an agent dashboard, a quota page and a log
tail, the operator stands in Shared Space with four planar windows
arranged around them, all rendering one shared fleet state:

| Window | What it shows |
| --- | --- |
| **Agent board** (default, 1600×900) | Every agent's status, load, latency and success rate, plus a dispatch console, display controls (text scale 85/100/115/130% and a high-contrast palette, applied room-wide) and a scenario switcher (Normal / Quota crisis / Log storm re-seed the shared store at tick 0, deterministically, so every window follows); tapping an agent (or dispatching) opens a detail panel with pool health, pool peers, recent logs and the router's full explanation — ranked candidates with score reasons, margin, and why each other agent was rejected |
| **Quota wall** | API credit pools ranked by forecast urgency: exhaustion countdown, warning/critical alert thresholds (≥80%/≥95% used or <3d/<1d left) with reasons, whether each pool survives to its reset, safety score; tap a pool to run the what-if simulator (burn-scale + one-off-spend sliders and throttle/+50%/x2/batch presets) showing baseline → projected countdown, health, alert and a plain-language verdict, simulated on a copy so exploring never spends the live pool |
| **Fleet health** | One-glance roll-up of the other three: 0–100 score and grade from a transparent deduction ledger (offline/degraded agents, quota alerts, firing incidents, uncovered capabilities, load, success rate), every lost point naming its driver, plus free slots, worst pool countdown and per-capability cover |
| **Incident stream** | The raw log firehose collapsed by fingerprinting into scored incidents, worst first; search box (space-separated AND tokens over message/agent/level) and All/Warn+/Error+/Critical level filter, applied before triage so counts stay honest; per-incident Ack / Silence 30m / Reopen state machine — acked repeats stay muted (label counts new repeats) but a severity escalation re-fires, silence holds until expiry, and "need attention" counts firing incidents only; clustering is incremental (polls/keystrokes diff the stream and touch only changed clusters, subtitle shows lines/clusters touched) and the card list is virtualised — fingerprint-keyed LazyColumn composing one 20-card page at a time with "show more" |

## Why spatial

Fleet operations is a peripheral-vision job: the quota wall should be
glanceable while you work the agent board, and a critical incident should
be visible without stealing focus from either. Four persistent windows
that never disagree (one shared `OpsStore`) is exactly what a flat
dashboard with tabs cannot do.

## Architecture

```mermaid
flowchart LR
    subgraph seed["Seed / scenarios"]
        SeedData["SeedData<br/>Normal · Quota crisis · Log storm"]
    end
    subgraph store["Shared state"]
        OpsStore["OpsStore<br/>one snapshot, one clock"]
    end
    subgraph domain["Domain (pure Kotlin, JVM-tested)"]
        QuotaEngine["QuotaEngine<br/>forecasts, alerts, what-if"]
        LogTriage["LogTriage<br/>filter, fingerprint, score"]
        IncidentDesk["IncidentDesk<br/>ack / silence state machine"]
        AgentRouter["AgentRouter<br/>route + explain"]
        AgentDetail["AgentDetail<br/>detail-panel assembly"]
        FleetHealth["FleetHealth<br/>score + deduction ledger"]
        Accessibility["Accessibility<br/>text scale, palettes, glyphs"]
    end
    subgraph windows["Four spatial windows (render only)"]
        Board["Agent board<br/>dispatch, scenarios, display"]
        QuotaWall["Quota Wall"]
        Health["Fleet Health"]
        Incidents["Incident Stream"]
    end
    SeedData -->|"deterministic re-seed"| OpsStore
    OpsStore -->|"OpsSnapshot"| Board
    OpsStore -->|"OpsSnapshot"| QuotaWall
    OpsStore -->|"OpsSnapshot"| Health
    OpsStore -->|"OpsSnapshot"| Incidents
    Board -->|"dispatch / scenario / display"| OpsStore
    Incidents -->|"ack / silence / reopen"| IncidentDesk
    QuotaEngine -.-> QuotaWall
    QuotaEngine -.-> AgentRouter
    LogTriage -.-> Incidents
    LogTriage -.-> FleetHealth
    IncidentDesk -.-> Incidents
    AgentRouter -.-> Board
    AgentDetail -.-> Board
    FleetHealth -.-> Health
    Accessibility -.-> Board
    Accessibility -.-> QuotaWall
    Accessibility -.-> Health
    Accessibility -.-> Incidents
```

Data flows one way: `SeedData` (or a future telemetry feed) produces an
`OpsSnapshot`, `OpsStore` holds the single shared copy and clock, and
the four windows render it. Operator actions (dispatch, scenario
switch, display settings, ack/silence) write back through the store or
the domain state machines, so no window can drift from another. The
dashed edges are pure functions the windows call while rendering —
they decide, the windows only draw. A timed walkthrough of the room
lives in [docs/demo-script.md](docs/demo-script.md).

```
app/src/main/java/com/lizi/spatialops/
  Main.kt                  Spatial layout: DefaultWindowContainer + 3 WindowContainers
  platform/
    SpatialOpsApplication  Application.launch { mainApp(store) }
    LaunchActivity         extends SpatialLaunchActivity (manifest-declared window)
  ui/OpsWindows.kt         Compose surfaces for the four windows
  domain/                  Pure Kotlin, no Android/SDK imports, JVM-tested
    Models.kt              AgentNode, QuotaPool, LogEvent, OpsTask, OpsSnapshot
    QuotaEngine.kt         Exhaustion forecasts, alert thresholds, countdown, urgency ranking,
                           what-if simulator (simulate/presets on a pool copy)
    LogTriage.kt           Search/level filter -> fingerprint -> cluster -> score -> escalate;
                           IncrementalIndex diffs stream slices (only changed clusters
                           rebuilt, batch-equal results) + incident paging for the window
    IncidentDesk.kt        Ack/silence state machine keyed by fingerprint (expiry and
                           severity-escalation re-fire, attention summary)
    FleetHealth.kt         Overview roll-up: score/grade + deduction drivers composed
                           from quota alerts, triaged incidents and capability cover
    AgentRouter.kt         Capability/slot/quota-legal routing; explain() ranks
                           candidates and names every rejection reason
    AgentDetail.kt         Detail-panel assembly: pool forecast/alert, peers, logs
    OpsStore.kt            Deterministic seeded fleet simulation (shared clock)
    SeedData.kt            Synthetic demo fleet (labelled sample data) + scenario
                           snapshots (Normal / Quota crisis / Log storm)
    Accessibility.kt       Text-scale steps, standard/high-contrast palettes with
                           WCAG contrast ratios, non-colour status/severity glyphs
app/src/test/...           JUnit tests for the whole domain layer
```

Accessibility: text scale rides on Compose `LocalDensity.fontScale`, so
every window scales together; the high-contrast palette is verified in
unit tests to clear WCAG AA (≥4.5:1) for every foreground on every
background (the standard palette's critical pink on panel, ~4.4:1, is the
pinned known miss it fixes). Status and severity are never colour-only —
each carries a distinct glyph (●/◐/▲/✕, ℹ/▲/✕/⬢) plus its name, progress
bars expose spoken percentages, and filter/display buttons meet the 48dp
minimum target.

Design rule: **decisions live in pure Kotlin, windows only render.**
Quota forecasts, log triage and routing are deterministic functions with
unit tests, so behaviour can be verified without a headset. The router is
also the seam where a frontier model plugs in as dispatcher: it already
returns a scored decision with human-readable reasons, which is the shape
a model explanation would take.

## PICO Spatial SDK usage

Verified against the official developer documentation
(developer.picoxr.com, SDK 6.2.8 API reference and spatial tutorial):

- `Application.launch { }` DSL entry point
  (`com.pico.spatial.ui.foundation.dsl.launch`)
- `DefaultWindowContainer { }` + `WindowContainer(id, form = Form.Planar) { }`
  for the four windows
- `SpatialLaunchActivity`
  (`com.pico.spatial.ui.platform.stub`) as the launch stub
- Manifest meta-data `pico.spatial.windowcontainer.id` /
  `.defaultsize` / `.resizetype`, theme `@style/Theme.SpatialApp`
- Dependencies via the `com.pico.spatial:bom:6.2.8` platform
  (`core`, `ui-platform`, `ui-foundation`, `ui-design`) from the
  Volcengine Maven repository configured in `settings.gradle.kts`

### Not yet verified (first-build checklist)

This project was authored on a machine without a JDK/Android SDK, so it
has **not been compiled or run in the PICO Emulator yet**. On first open
in Android Studio, verify:

1. PICO artifact names in `gradle/libs.versions.toml` resolve
   (marked `TODO(verify-on-first-build)` there).
2. `gradle-wrapper.jar` generation (Android Studio creates it on open).
3. Whether the manifest needs `pico.spatial.windowcontainer.style`
   for the Planar form (TODO in `AndroidManifest.xml`).
4. Emulator rendering of all four windows and the shared clock.

## Build and run

Requirements: Windows 10/11 or macOS, JDK 17, Android Studio 2025.1.x+,
PICO Spatial Plugin + PICO Emulator (PICO OS 6), Android SDK platform 35.

```powershell
# Open the folder in Android Studio (provisions the Gradle wrapper), then:
.\gradlew.bat :app:testDebugUnitTest   # domain unit tests, no device needed
.\gradlew.bat :app:assembleDebug       # build the APK
# Install/run on the PICO Emulator from Android Studio's device picker.
```

## Demo data

All agents, balances and logs are synthetic seed data
(`domain/SeedData.kt`) so the room is alive on first launch, including one
quota pool forecast to die before its reset. The agent board's scenario
switcher re-seeds the room into Normal (calm pools, quiet logs), Quota
crisis (pools near exhaustion, fleet saturated) or Log storm (a
60-line error firehose that triage collapses into a few incidents) for
demos; loading the same scenario twice replays identically. Replacing the seed with a
real telemetry feed only means producing `OpsSnapshot`s from that feed;
no UI or domain changes are needed.

## AI tools disclosure

Built with an AI coding agent (Muse) writing the Kotlin/Compose code and
tests, per the program's agentic-workflow encouragement. Architecture,
quota/triage/routing logic and this README were produced in that
workflow; PICO API usage was checked against the official
developer.picoxr.com documentation rather than generated from memory.

## Status

- [x] Domain layer + unit tests (quota, triage, routing, simulation)
- [x] Four-window spatial layout on the PICO Spatial SDK DSL
- [ ] First compile in Android Studio + PICO Spatial Plugin
- [ ] PICO Emulator verification and demo recording
- [ ] Real telemetry source behind `OpsSnapshot`
