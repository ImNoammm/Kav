#!/bin/sh
# Matches the buses' lines the last timetable brought, and a few of the others again, to OpenStreetMap's roads
# (bus_shapes.py), for prepare.py to put in: tonight's when rebuild.sh has fetched it already, and the weekend lines'. If a
# step fails or takes too long, the lines matched before stay as they were.
#   bus-lines.sh [most]   at most that many lines (1000); the first time, run by hand until it says none are left
set -eu
cd "$(dirname "$0")"
D=data/bus-lines
rm -rf $D && mkdir -p $D
FEEDS=$(find data/build/mot-gtfs.zip -mmin -180 2>/dev/null || true)
FEEDS=${FEEDS:-data/official/mot-gtfs.zip}
for f in naim sababus; do
  if [ -s data/official/$f-gtfs.zip ]; then FEEDS=$FEEDS,data/official/$f-gtfs.zip; fi
done
# The light rail and the Carmelit by themselves: whatever happens to them, the buses' lines go on.
timeout -k 30 600 docker run --rm --init --user 1000:1000 -e HOME=/tmp --memory=2g --cpus=2 --cpu-shares=128 -v "$PWD:/otp" -w /otp \
  python:3.12 sh -c "pip install -q --user --no-warn-script-location numpy==2.3.5 osmium==4.3.2 &&
    python3 bus_shapes.py rails ${FEEDS%%,*} data/official/bus-lines.tsv data/build/israel.osm.pbf" ||
  echo "light rail not on its tracks tonight: the last ones kept"
timeout -k 30 300 docker run --rm --init --user 1000:1000 --memory=2g --cpus=2 --cpu-shares=128 -v "$PWD:/otp" -w /otp \
  python:3.12-slim python3 bus_shapes.py pick "$FEEDS" data/official/bus-lines.tsv $D "$@"
# Each place along a line is about where the bus drives: OpenStreetMap's own stops are left out, a place may move only a
# little to its road, and a way between two places longer than it needs to be costs more.
PARAMS='[bus]
osm_filter_station:
osm_max_station_cand_distance: 0
routing_use_stations: no
routing_non_station_penalty: 0
routing_station_unmatched_penalty: 0
routing_emission_method: norm
routing_station_move_penalty_fac: 0.1
routing_transition_method: exp
routing_transition_penalty_fac: 0.05'
pfaedle() {
  timeout -k 30 600 docker run --rm --init --user 1000:1000 --memory=2g --cpus=2 --cpu-shares=128 -v "$PWD/data:/w" -w /w/bus-lines \
    ghcr.io/ad-freiburg/pfaedle:latest -x ../build/israel.osm.pbf -m bus -i feed.zip "$@" >> $D/pfaedle.log 2>&1
}
shapes() {
  timeout -k 30 900 docker run --rm --init --user 1000:1000 -e HOME=/tmp --memory=2g --cpus=1 --cpu-shares=128 -v "$PWD:/otp" -w /otp \
    python:3.12-slim sh -c "pip install -q --user --no-warn-script-location numpy==2.3.5 && python3 bus_shapes.py $*"
}
pfaedle -X roads.osm  # the map's roads by themselves: they tell where the ministry's line is on none
shapes thin $D
pfaedle -P "$PARAMS"
shapes keep data/official/bus-lines.tsv $D
rm -rf $D
