# Self-hosted OSRM backend: road-type routing profiles (R12)

One gateway URL serves all three app modes:

| App mode   | Gateway path          | Backend                        |
|------------|-----------------------|--------------------------------|
| Both       | `/route/v1/car/…`     | stock car profile              |
| Highway    | `/route/v1/highway/…` | `car-highway.lua` (×4 penalty) |
| Normal     | `/route/v1/car/…` + `?exclude=motorway` | stock car profile |

The `table` service mirrors the same two paths. `GET /profiles` reports the
served profiles for the app's capability probe; unknown profile paths return
404 and never fall through to the default.

## Pinning

Image: `osrm/osrm-backend:v5.25.0` (pinned in `docker-compose.yml`).
`profiles/car.lua` is that tag's stock profile, copied verbatim —
`profiles/car-highway.lua` is the same file plus the marked penalty block.
Re-copy `car.lua` from the exact pinned tag after any image bump.

## Setup

```bash
# 1. fetch an extract (example: Switzerland + northern Italy)
curl -o backend/osrm/data/region.osm.pbf \
  https://download.geofabrik.de/europe/switzerland-latest.osm.pbf

# 2. preprocess once per profile (MLD pipeline for osrm-routed --algorithm mld)
podman run --rm -v $PWD/backend/osrm:/osrm docker.io/osrm/osrm-backend:v5.25.0 \
  osrm-extract -p /osrm/profiles/car.lua /osrm/data/region.osm.pbf
podman run --rm -v $PWD/backend/osrm:/osrm docker.io/osrm/osrm-backend:v5.25.0 \
  osrm-partition /osrm/data/region.osrm
podman run --rm -v $PWD/backend/osrm:/osrm docker.io/osrm/osrm-backend:v5.25.0 \
  osrm-customize /osrm/data/region.osrm
# repeat the three steps with car-highway.lua into region-highway.osrm

# 3. start everything
cd backend/osrm && docker compose up -d

# 4. point the app at it: Config → OSRM server → http://<host>:8080

# 5. verify
scripts/osrm-profiles-smoke.sh http://localhost:8080
```

## Penalty tuning

`HIGHWAY_NON_HIGHWAY_PENALTY = 4` in `car-highway.lua`: non-motorway/trunk
ways cost four times their stock weight, so the router leaves the highway
network only for short access stretches. Speeds are untouched, so durations
stay physical — only the weight changes. The smoke script records the worst
observed non-highway share on its corridor; raise the constant if long
secondary stretches survive, lower it if access detours become absurd.
