# MG4 EV Route Planner (Android)

Free, account-less, ABRP-style EV route planner for the MG MG4 family, with Android Auto support.
Physics-based consumption model + self-calibration + real charger data. No account, no paywall, no tracking.

## Stack

- Kotlin 2.1 + Jetpack Compose (phone UI)
- Car App Library 1.7.0 (`androidx.car.app`) — native Android Auto templates
- OSRM public routing (free) — `router.project-osrm.org`
- Open-Meteo elevation + weather (free, no key)
- Open Charge Map API (free key required) — charger locations + power
- Gradle 8.14.3, AGP 8.11, compileSdk 36, minSdk 29

## Architecture

```
phone UI (Compose) ──▶ RoutePlanner ──▶ OSRM (route)
                        │                Open-Meteo (elevation, weather)
                        │                OCM (chargers)
                        ▼
                   PlanResult (stops, SoC, times)
                        │
        RouteState (singleton, shared in-process)
                        │
Android Auto ──▶ CarNavigationService → PlannerSession
                  ├─ MapScreen        (route summary + actions)
                  ├─ StopListScreen   (charging stops)
                  └─ NavScreen        (travel estimate + action strip)
```

Accuracy model (`ConsumptionModel`): aero + rolling + gradient energy, HVAC/battery-thermal
load vs temperature, cold-battery efficiency factor, and a per-vehicle **calibration bias**
(`CalibrationStore`) that adapts to your real consumption over time — the ABRP mechanism.

## Vehicle profiles

`VehicleProfile.kt` — JSON-loadable data class. Bundled: MG4 51 LFP, MG4 64 EnerArc (default),
MG4 XPower. Add any EV by adding a profile (battery, mass, CdA, charge curve).

## Build & run

```bash
./gradlew :app:installDebug
```

## Setup

1. **OCM key**: register free at https://openchargemap.org → paste into
   `PlanViewModel.OCM_API_KEY`. Without it, planning fails at the charger step.
2. **Android Auto**: install on phone, connect USB/wireless to head unit. `ACCESS_SURFACE` /
   `NAVIGATION_TEMPLATES` are auto-granted by the AA host on first connect.

## Status / known limitations

- Car map surface (custom route drawing) not yet wired — MapTemplate shows summary rows;
  turn-by-turn guidance is the host-rendered travel estimate.
- Charge curve for MG4 64 is an approximation from public data (ev-database). Refine with
  real OBD logs.
- No OBD telemetry yet (ELM327 planned: live SoC → self-calibration loop).
- Elevation sampled at 150 m steps; wind = 50% of surface wind (no direction on road).
- OSRM demo server: ~250 req/min, production would self-host.

## Roadmap

1. MapLibre map on phone + route overlay
2. ELM327 OBD: live SoC/drive data → calibration feedback (`CalibrationStore.observe`)
3. Car surface rendering (projected canvas) for real map in Android Auto
4. Weather forecast along route (open-meteo hourly)
5. More vehicle profiles via JSON in assets/
