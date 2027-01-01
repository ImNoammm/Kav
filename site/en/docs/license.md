---
title: License
description: "Kav is free software under the GNU General Public License, version 3. This page also lists the projects and data it is built with."
---

# License

Kav, the app and its server, is free software under the
[GNU General Public License, version 3](https://github.com/ImNoammm/kav/blob/main/LICENSE). You can use it, study it,
change it and share it. If you share a changed version, it has to stay under the same license, with its source.

## Built with

- Map data © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors, from the
  [Protomaps](https://protomaps.com) build. Satellite photos from Esri.
- Kav's own map engine draws the map, with styles and a look as in [MapLibre](https://maplibre.org) (BSD 2-Clause), which
  draws it on phones the engine can't run on. The engine is built on the Rust libraries
  [earcut](https://github.com/georust/earcut), [glow](https://github.com/grovesNL/glow),
  [jni](https://github.com/jni-rs/jni-rs), [serde_json](https://github.com/serde-rs/json),
  [flate2](https://github.com/rust-lang/flate2-rs), [unicode-bidi](https://github.com/servo/unicode-bidi) and the ones
  they use, all under MIT and most under Apache 2.0 too
  ([the list](https://github.com/ImNoammm/kav/blob/main/android/map/Cargo.lock)).
- The Na'im weekend lines from Tel Aviv-Yafo Municipality, and Sababus's timetable and live reports from Ramat Gan
  Municipality and HopOn.
- Timetables and live buses from the Israel Ministry of Transport. Trips are planned on that timetable and OpenStreetMap
  by [OpenTripPlanner](https://github.com/opentripplanner/OpenTripPlanner). The lines of buses and trains are matched to
  OpenStreetMap ([ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/)) by
  [pfaedle](https://github.com/ad-freiburg/pfaedle).
- How busy, Kav's own, counts the Ministry of Transport's Rav-Kav taps by line and hour, from
  [data.gov.il](https://data.gov.il/dataset/tikufim-2021).
- The liquid glass shaders come from Kyant0's [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)
  (Apache License 2.0).
- The place search recipe is [Vela Maps](https://github.com/PimpinPumpkin/Vela)' (GPL-3.0), and Google alerts and How busy
  ask Google Maps the way its GoogleSession and BrowserHeaders do.
- English line alerts are translated by Helsinki-NLP's
  [opus-mt-tc-big-he-en](https://huggingface.co/Helsinki-NLP/opus-mt-tc-big-he-en) (OPUS-MT, CC-BY 4.0), run with
  [CTranslate2](https://github.com/OpenNMT/CTranslate2) (MIT).
- The operator colors come from [@szaionz](https://github.com/szaionz)'s route_colors branch.
- What kind of bus a live bus is comes from the Ministry of Transport's file of the operators' buses, from
  [data.gov.il](https://data.gov.il/dataset/bus_fleet).
- The self-hosted server's setup page uses [htmx](https://htmx.org) (0BSD) and Kazuhiko Arase's
  [QR Code Generator](https://github.com/kazuhikoarase/qrcode-generator) (MIT).
- This site is built with [VitePress](https://vitepress.dev) (MIT).
