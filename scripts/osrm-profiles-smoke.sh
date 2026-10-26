#!/usr/bin/env bash
# Smoke the reference OSRM backend: all three modes answer Ok, the three
# responses differ where they should, and the highway penalty does not move
# durations on a pure-motorway corridor (speeds untouched, weight only).
set -euo pipefail
BASE="${1:-http://localhost:8080}"
# Zürich HB → Milano Centrale: motorway available, urban access at both ends
A="8.5403,47.3779"
B="9.2070,45.4862"

route() { # $1 = profile path, $2 = extra query
  curl -s --max-time 30 "$BASE/route/v1/$1/$A;$B?overview=false&steps=false$2"
}

code() { python3 -c "import json,sys; print(json.load(sys.stdin).get('code'))" ; }
dist() { python3 -c "import json,sys; print(json.load(sys.stdin)['routes'][0]['distance'])" ; }
dur()  { python3 -c "import json,sys; print(json.load(sys.stdin)['routes'][0]['duration'])" ; }

BOTH_JSON="$(route car "")";          echo "$BOTH_JSON" | code | grep -qx Ok
NORMAL_JSON="$(route car "&exclude=motorway")"; echo "$NORMAL_JSON" | code | grep -qx Ok
HW_JSON="$(route highway "")";        echo "$HW_JSON" | code | grep -qx Ok

D_BOTH="$(echo "$BOTH_JSON" | dist)"; D_NORM="$(echo "$NORMAL_JSON" | dist)"; D_HW="$(echo "$HW_JSON" | dist)"
T_BOTH="$(echo "$BOTH_JSON" | dur)";  T_HW="$(echo "$HW_JSON" | dur)"
echo "distances: both=$D_BOTH normal=$D_NORM highway=$D_HW"
echo "durations: both=$T_BOTH highway=$T_HW"
python3 - "$D_BOTH" "$D_NORM" "$D_HW" "$T_BOTH" "$T_HW" <<'EOF'
import sys
d_both, d_norm, d_hw, t_both, t_hw = map(float, sys.argv[1:])
assert d_norm > d_both, "normal should detour around motorways"
assert abs(t_hw - t_both) / t_both < 0.05, "highway duration must stay within 5% on this corridor"
print("smoke OK")
EOF

PROFILES="$(curl -s --max-time 10 "$BASE/profiles")"
echo "$PROFILES" | grep -q '"highway"' && echo "profiles OK"
curl -s -o /dev/null -w "%{http_code}\n" --max-time 10 "$BASE/route/v1/rail/$A;$B?overview=false" | grep -qx 404
echo "unknown-profile 404 OK"
