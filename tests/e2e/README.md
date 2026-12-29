# Vision Stage 9 — Opaque-Box 4-Tier E2E Test Suite

This directory contains the independent, opaque-box End-to-End (E2E) test suite for **Stage 9 Media Controller**:
- **Android Kiosk (`android-kiosk/`, Stages 9A–9B):** Manifest permissions, models, SharedPreferences, NDJSON protocol, pairing/auth security, multi-PC "Last Playing Wins" selector, TCP `:8765` receiver, NSD advertiser, vector icons, top-bar 4th pill (`Medya`), `layout_media.xml`, 4 themes + CyberTerminal monospace, Night Mode, bitmap RAM lifecycle, and Settings paired-PC reset.
- **PC Media Agent (`media-agent/`, Stage 9C):** Package layout, config persistence, Windows SMTC / Linux MPRIS2 backends, proportional JPEG artwork processing + non-blocking `file://`/`http(s)://` fetch, `--host` / mDNS / `last_host` discovery chain, `asyncio` NDJSON client, CLI (`pair` / `run`), and OS startup scripts.

## Test Tiers

| Tier | File | Marker | Scope | Count |
|---|---|---|---|---|
| Self-check | `test_selfcheck.py` | `selfcheck` | Harness syntax, collection (`>= 225`), 20-feature coverage, helper & JVM bridge compilation | 10 |
| Tier 1 | `tier1_features.py` | `tier1` | Isolated happy-path feature coverage (`>= 5` per feature #1–#20) | 105 |
| Tier 2 | `tier2_boundaries.py` | `tier2` | Boundary, edge, error, layout, and security checks (`>= 5` per feature #1–#20) | 106 |
| Tier 3 | `tier3_pairwise.py` | `tier3` | Pairwise cross-feature integrations & live Python↔JVM TCP NDJSON bridge | 23 |
| Tier 4 | `tier4_scenarios.py` | `tier4` | Full real-world scenarios + live `SM-T530` ADB checks (`adb` marker) | 12 |

Total across Tiers 1–4: **245 E2E test cases**.

## Quick Start

From `projectVision/`:

```bash
# Verify harness integrity (can run while M1-M3 are still building)
./tests/e2e/run_e2e.sh selfcheck

# Run individual tiers
./tests/e2e/run_e2e.sh tier1
./tests/e2e/run_e2e.sh tier2
./tests/e2e/run_e2e.sh tier3
./tests/e2e/run_e2e.sh tier4

# Run all 4 tiers sequentially (Final Milestone Phase 1 gate)
./tests/e2e/run_e2e.sh all
```

## CLI Flags & Environment Variables

- `--tier <tier1|tier2|tier3|tier4|all|selfcheck>` (or positional `<name>`)
- `--no-adb`: deselect `@pytest.mark.adb` tests
- `--require-adb` / `E2E_REQUIRE_ADB=1`: fail instead of skipping if no ADB device is attached
- `--skip-gradle` / `E2E_SKIP_GRADLE=1`: reuse existing Gradle test-results/APK without re-running `./gradlew`
- `ANDROID_SERIAL=<serial>`: target a specific ADB device (default prefers `SM_T530` / first connected `device`)

## ADB Live Verification Notes (`SM-T530`)

`uiautomator dump` fails on `SM-T530` (`ERROR: could not get idle state.`) because `MainActivity`'s 500 ms `clockRunnable` keeps the main thread active. Therefore live view hierarchy and pixel-bounds checks use `adb shell dumpsys activity top`, memory checks use `adb shell dumpsys meminfo com.vision.kiosk` (`TOTAL PSS < 45 MB`), and TCP roundtrip uses `adb forward`.
