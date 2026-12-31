# GitHub Copilot — APRS-IS Feed

This repository is **APRS-IS Feed**, a standalone ATAK-CIV 5.6.0 plugin
(`com.atakmap.plugins.aprsfeed`). It is unrelated to UV-PRO / MeshCore plugins.

## Read these first

- [`README.md`](../README.md) — full feature list, data flow, build/signing and usage.
- `RELEASE-*.md` — per-version behaviour and known limitations (latest: `RELEASE-1.4.1.md`).
- `.github/workflows/build.yml` — the CI build.

Do not reference files that are not in this repository (there is no `AGENTS.md`,
`CONSTITUTION.md`, or `docs/DEVELOPER-GUIDE.md` here).

## Architecture

- Entry point: `assets/plugin.xml` → `ApRsIsLifecycle` → `ApRsIsMapComponent`.
- `AprsIsManager` orchestrates: dropdown → APRS-IS client / Bluetooth TNC → filters →
  map display → gateways (RF→IS, IS→RF, RF→RF digipeater, RF→TAKserver CoT) and the
  Bluetooth voice gateway.
- Shared parsing/encoding lives in `ax25/` (KISS codec, APRS parser, WIDE-path
  digipeater, symbol mapping, weather) and `sbc/` (SBC voice codec) — pure Java,
  no ATAK dependency.
- Tests live in `test/aprsfeed/` with Android stubs in `test/aprsfeed/stubsrc/`.

## Invariants — do not break

- **Do not commit the ATAK SDK** (`app/libs/atak-civ/`, `*.jks`, `keystore.properties`
  are gitignored). CI and TPP provide the SDK.
- Keep the ATAK mapping / fingerprint setup. The release build signs with the
  developer's own keystore (`keystore.properties`), falling back to the SDK demo
  keystore only for local/CI debug builds.
- Keep UI text/log samples on fictional callsigns (e.g. `N0ABC`, `N0XYZ`); never put any
  real amateur callsign (Chinese format `B[A-Z][0-9][A-Z]{3}`, with or without SSID) into
  source, resources, tests, docs or commit messages.
- Gradle task `checkNoRealCallsigns` runs on `preBuild` and `tools/package-tpp.ps1`
  refuses to build a TPP source zip if such a callsign is found.
- The `g/` group-message filter, the no-GPS path, and emergency/SOS delivery must keep
  working when "read server data" is off (see `RELEASE-1.4.1.md`). Do not reintroduce
  the `continue` gates that were removed in 1.4.1.
- Track points use a sliding-window soft cap (`TRACK_MAX_POINTS`); keep disk and
  in-memory state in sync when trimming.
