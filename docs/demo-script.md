# Demo script — Spatial Agent Ops Room

A repeatable walkthrough for recording or presenting the room. Every
button label below is the literal on-screen text, and every scenario is
deterministic (re-seeding the same scenario replays identically), so a
retake never drifts.

> **Before you record:** this project has not been compiled or run in
> the PICO Emulator yet (see "Not yet verified" in the README). Do the
> first-build checklist first, confirm all four windows render and the
> shared clock advances, and only then treat the timings below as real.
> If the emulator will not cooperate, use the fallback at the bottom —
> do not narrate behaviour you have not seen on screen.

## Setup (once)

1. Open the project in Android Studio (JDK 17, PICO Spatial Plugin,
   Android SDK platform 35) and let it provision the Gradle wrapper.
2. Run the domain tests: `.\gradlew.bat :app:testDebugUnitTest`
   (macOS/Linux: `./gradlew :app:testDebugUnitTest`).
3. Launch on the PICO Emulator (PICO OS 6). Arrange the four windows —
   **Spatial Agent Ops Room** (agent board, default), **Quota Wall**,
   **Fleet Health**, **Incident Stream** — so all four are visible in
   one frame; the whole pitch is that they never disagree.
4. On the agent board, press **Pause clock** so the tick counter holds
   still while you frame the shot, then **Resume clock** when ready.

## 3-minute walkthrough

| Time | Do | Say (adapt freely) |
| --- | --- | --- |
| 0:00 | Frame all four windows; point at the tick counter | "One shared fleet state, four windows. Nothing here is a tab — the quota wall stays in my peripheral vision while I work the board." |
| 0:20 | **Scenario: Normal** | "Calm room: healthy pools, fleet up, quiet logs. Fleet Health sits near the top of its scale with an empty deduction ledger." |
| 0:45 | **Dispatch code task** | "Dispatching a code task. The router only picks agents that are online, have a free slot, and whose quota pool can legally pay — and it explains itself: score, reasons, and why every other agent was rejected." |
| 1:10 | Tap an agent card | "The detail panel shows the agent's pool forecast, its pool peers, recent logs, and that full routing explanation." |
| 1:30 | **Scenario: Quota crisis**; glance at Quota Wall | "Same fleet, pools near exhaustion. The wall re-ranks by forecast urgency — countdown, alert threshold and its reason, and whether each pool survives to its reset." |
| 1:55 | Tap the most urgent pool; try a what-if preset (**Throttle to half burn** / **Burn +50%** / **Burn x2** / **One-off batch**), then **Reset** | "What-if runs on a copy: baseline versus projected countdown, health and a plain-language verdict. Exploring never spends the live pool." |
| 2:20 | **Scenario: Log storm**; look at Incident Stream | "A 60-line error firehose, collapsed by fingerprint into a few scored incidents, worst first. Search is space-separated AND over message, agent and level; the level filter applies before triage so the counts stay honest." |
| 2:45 | **Ack** the top incident, then **Silence 30m** another; check Fleet Health | "Acked repeats stay muted but a severity escalation re-fires; silence holds until expiry. Fleet Health only counts firing incidents, and every lost point names its driver." |
| 3:00 | cycle **Text …%** up to 130%, toggle **High contrast** | "Text scale and the AA-verified high-contrast palette apply room-wide, and status is never colour-only — glyph plus name. Decisions live in pure Kotlin with unit tests; the windows only render." |

## 90-second cut

1. All four windows in frame; **Scenario: Normal** (10s).
2. **Dispatch code task** and read the router's explanation aloud (25s).
3. **Scenario: Quota crisis**; tap the worst pool, run one what-if
   preset, **Reset** (25s).
4. **Scenario: Log storm**; **Ack** the top incident and show Fleet
   Health reacting (20s).
5. Close on **High contrast** + the pure-Kotlin design rule (10s).

## Shot list (stills / social post)

- Wide shot: all four windows, **Quota crisis** loaded.
- Close-up: Quota Wall with a what-if verdict visible.
- Close-up: Incident Stream in **Log storm** with the search box used.
- Close-up: agent detail panel showing ranked candidates and
  rejection reasons.
- Fleet Health deduction ledger with at least two named drivers.

## Fallback if the emulator blocks recording

- Show the passing domain test suite
  (`:app:testDebugUnitTest`) and walk the README architecture diagram:
  seed/scenario → `OpsStore` → four windows, with quota, triage,
  routing, incident and fleet-health decisions as pure functions.
- Be explicit that emulator verification is still pending; the README
  "Not yet verified" list is the honest status, not fine print.

## Reset between takes

Press the scenario button again (or switch away and back): re-seeding
is deterministic at tick 0 and clears stale dispatch/detail state.
**Step +1 min** advances the shared clock one tick without waiting for
the 2-second auto-advance.
