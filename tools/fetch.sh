#!/bin/sh
# Fetch the Israeli MOT GTFS feed into .cache/ (~180 MiB, rebuilt nightly).
set -e
cd "$(dirname "$0")/.."
mkdir -p .cache
# The ministry's server goes quiet for minutes at a time: tried again every minute, for about an hour.
curl -fsSL --connect-timeout 30 --retry 45 --retry-delay 60 --retry-all-errors -o .cache/israel-gtfs.zip \
  https://gtfs.mot.gov.il/gtfsfiles/israel-public-transportation.zip
ls -l .cache/israel-gtfs.zip
