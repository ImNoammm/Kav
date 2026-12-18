<p align="right"><sub><a href="README.md">עברית</a></sub></p>

<p align="center">
  <img src=".github/icon.png" width="96" alt="Kav">
</p>

<h1 align="center">Kav</h1>

<p align="center">
  Public transport in Israel, without the ads, the account or the tracking.
</p>

<p align="center">
  <a href="https://github.com/ImNoammm/kav/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/ImNoammm/kav?label=release&labelColor=2D2438&color=8E3CC4&style=flat"></a>
  <img alt="Stars" src="https://img.shields.io/github/stars/ImNoammm/kav?label=stars&labelColor=2D2438&color=8E3CC4&style=flat">
  <img alt="Android 8.0 or newer" src="https://img.shields.io/badge/Android-8.0%2B-8E3CC4?logo=android&logoColor=white&labelColor=2D2438&style=flat">
  <a href="LICENSE"><img alt="GPL-3.0" src="https://img.shields.io/badge/license-GPL--3.0-8E3CC4?labelColor=2D2438&style=flat"></a>
</p>

<p align="center">
  <a href="https://kavapp.link/apk"><img alt="Download APK" src=".github/buttons/download-apk-en.png" height="40"></a>
  <a href="https://fdroid.link/#https://imnoammm.github.io/kav-fdroid/repo?fingerprint=01A2D98E221F2F0F7AE6211094D65D2E99BE2D7C2254B2264606E6BFD02B0D88"><img alt="Add to F-Droid" src=".github/buttons/add-to-fdroid-en.png" height="40"></a>
  <a href="https://kavapp.link/obtainium.html"><img alt="Add to Obtainium" src=".github/buttons/add-to-obtainium-en.png" height="40"></a>
</p>

https://github.com/user-attachments/assets/e24440ee-d630-4a5f-b054-bbb5be0134e7

**Contents:** [Why Kav](#why-kav) · [What it does](#what-it-does) · [Privacy](#privacy) · [Getting it](#getting-it) ·
[For developers](#for-developers) · [Credits](#credits) · [Contact](#contact)

## Why Kav

The app everyone uses for public transport in Israel has become unusable:

- Full-screen ads
- Subscription nags
- Permissions that have nothing to do with catching a bus

So I built Kav: it plans a trip, tells you which bus to take and walks you there.

## What it does

### Planning a trip

A few ways there, each with its fare.

<details>
<summary>More</summary>

- **Fares** by the Ministry of Transport's prices, with a day pass when that's cheaper
- **Ordered** by how likely each route is to work, from how late the buses really ran
- **Routes for you:** your walking pace, how much you walk, fewer changes
- **Up to three stops** on the way
- **Saved times:** a regular departure or arrival time, in one tap

</details>

### On the way

Step by step, with your bus on the map.

<details>
<summary>More</summary>

- **Moves on by itself** as you walk and ride, and the map turns with you
- **A floating window** with the current step when you leave the app
- **A new route** from where you are if you miss a bus or go off the route
- **In your notifications** all the way, as a live update on Android 16
- **Out loud** if you want, during a phone call too, only in your ear
- **Already on a bus?** Tap "Get off here" on the line's page and Kav follows it to your stop

</details>

### Line alerts

Detours, delays and moved stops on your rides.

<details>
<summary>More</summary>

- **Off** until you turn them on
- **From** Kav's server, Google or your own server
- **Private:** Kav's server sends the whole country's list, so it never learns your lines

</details>

### Live buses

Every bus on the map, live and free.

<details>
<summary>More</summary>

- **Straight from the Ministry of Transport**, through Kav's server ([its code](server))
- **A live screen** with every stop and bus around you

</details>

### Stations and lines

A departure board for every station and a page for every line.

<details>
<summary>More</summary>

- **A line's page:** both directions, the day's schedule, its route and its buses on the road
- **Delays:** how late the line usually runs at this time
- **A widget** with a stop's next buses, offline too
- **How busy** your next bus usually is
- **What kind of bus** on a live bus's card

</details>

### Map and look

Its own map, kept on the phone, in Hebrew or English.

<details>
<summary>More</summary>

- **Offline:** the map is kept on the phone, about 176 MB, once
- **Road numbers** drawn like Israel's road signs, and 3D buildings when you tilt the map
- **More maps:** satellite, OpenFreeMap's four maps and GovMap
- **Look:** OLED black, light or dark, with liquid glass
- **Who sees what:** on [How Kav works](https://kavapp.link/en/docs/how-it-works)

</details>

### Paying

Opens Rav-Pass or egg to pay for the ride.

<details>
<summary>More</summary>

- **Kav payments:** a separate app that reads your ticket and brings you back to Kav, on Android 11 or newer
- **A ride history** on your phone
- **No paying inside Kav**, and Kav tells the payment app nothing about you

</details>

### Reporting

Report a driver, a bus, an inspector or a train to the Ministry of Transport, on its own form, filled in from your ride.

### Extensions and themes

From the community: cards, tabs, map styles, route rules and more.

<details>
<summary>More</summary>

- **Added** from a GitHub repository or a bundle file
- **Settings of its own** for each one
- **Kav's own six** come in off
- **Making one?** Start with [the extensions guide](https://kavapp.link/en/docs/extensions), or give your AI agent [the agent file](https://kavapp.link/docs/extensions/agent.txt)

</details>

## Privacy

- **No ads, no account and no tracking**
- **Kav's server** only knows which lines, stops or rough area you look at, and keeps no logs
- **Your own server** for planning, live data and the timetable, each on its own
- **Private search** that doesn't send your exact location
- **Your own proxy**, HTTP or SOCKS5

Every service and what it sees: [the privacy policy](https://kavapp.link/en/privacy-policy).

## Getting it

- **APK** from [the download page](https://kavapp.link/en/download) or [Releases](https://github.com/ImNoammm/kav/releases), and it updates itself
- **F-Droid:** open [this link](https://fdroid.link/#https://imnoammm.github.io/kav-fdroid/repo?fingerprint=01A2D98E221F2F0F7AE6211094D65D2E99BE2D7C2254B2264606E6BFD02B0D88) on your phone and confirm
- **Obtainium:** [add Kav to Obtainium](https://kavapp.link/obtainium.html)

Every APK is built on GitHub straight from the code, and you can check yours with [GitHub CLI](https://cli.github.com):

```sh
gh attestation verify kav-5.5.apk --repo ImNoammm/kav
```

<details>
<summary>If Play Protect blocks installation</summary>

Kav payments' ticket reader is an Android accessibility service, so Play Protect may stop the install.

1. If it was blocked, the setup sheet shows how to pause scanning and try again, and reminds you to turn it back on.
2. If Android won't let you turn on Kav payments in accessibility settings, choose **Yes, Android stopped me** in Kav.
3. Tap **Open App info**, and in the three-dot menu choose **Allow restricted settings**.
4. Go back to Kav and turn on Kav payments in accessibility settings.

</details>

## For developers

```sh
tools/android_toolchain.sh
tools/android_build.sh :app:assembleRelease
```

- **Toolchain:** the first script downloads a JDK and the Android SDK into `~/Android`, without touching your system
- **The timetable** is built nightly on GitHub. To build it yourself: [Building from source](https://kavapp.link/en/docs/building)
- **Your own server:** [the full guide](server/selfhost/README.md). Kav's server only answers APKs from Releases
- **Kav's data** is open to everyone: [the files and their format](https://kavapp.link/en/docs/data)

## Credits

<details>
<summary>Kav is built on other people's maps, data and code, and on people who helped</summary>

- **Map:** data © OpenStreetMap contributors, built by Protomaps, drawn with MapLibre. Satellite photos from Esri
- **OpenFreeMap maps:** from [OpenFreeMap](https://openfreemap.org) (© OpenMapTiles, © OpenStreetMap contributors), in the styles OSM Bright (© MapTiler, OpenMapTiles contributors and Mapbox), OSM Liberty (Maputnik), Dark Matter and Fiord Color (© MapTiler, OpenMapTiles contributors and CARTO). Code under BSD 3-Clause, design under CC BY, Noto fonts under the SIL Open Font License
- **Road numbers** drawn like the Ministry of Transport's sign 611
- **Data:** timetables and live buses from the Ministry of Transport, Rav-Kav taps ([tikufim-2021](https://data.gov.il/dataset/tikufim-2021)) and the bus fleet ([bus_fleet](https://data.gov.il/dataset/bus_fleet)) from data.gov.il
- **Trip planning:** [OpenTripPlanner](https://github.com/opentripplanner/OpenTripPlanner)
- **Place search:** the instructions of [Vela Maps](https://github.com/PimpinPumpkin/Vela) (GPL-3.0), its GoogleSession and BrowserHeaders too. Addresses Google lacks from GovMap
- **Alert translation:** [opus-mt-tc-big-he-en](https://huggingface.co/Helsinki-NLP/opus-mt-tc-big-he-en) by Helsinki-NLP (CC-BY 4.0), on [CTranslate2](https://github.com/OpenNMT/CTranslate2) (MIT)
- **Liquid glass:** [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) by Kyant0 (Apache 2.0)
- **Your own server's setup page:** [htmx](https://htmx.org) (0BSD) and [QR Code Generator](https://github.com/kazuhikoarase/qrcode-generator) by Kazuhiko Arase (MIT)
- **Emissions:** the UK government's 2026 conversion factors per passenger
- **Operator colors:** the route_colors branch of [@szaionz](https://github.com/szaionz)

Code from contributors:

- [@szaionz](https://github.com/szaionz): trip planning on the server, the OpenFreeMap maps, line badge styles and the arrow on the stop rail
- [@o29mxuhta](https://github.com/o29mxuhta) (Gil): following the bus you're on, paying with egg and exact house numbers from GovMap
- [@Kido130](https://github.com/Kido130): last night's buses on the departure board after midnight
- [@donno2048](https://github.com/donno2048): building the APK on GitHub from the tag's code
- [@GbaGuy](https://github.com/GbaGuy): clear buttons in the search fields
- [@bhl0583273229-collab](https://github.com/bhl0583273229-collab): the next buses widget

Thanks to [HTTP Toolkit](https://httptoolkit.com) for a free Pro license, and a huge thank you to [@yair-654](https://github.com/yair-654) for all the support, the reports and the ideas.

The full list with licenses: [License](https://kavapp.link/en/docs/license).

</details>

## Contact

Questions, ideas or API access: [noam@kavapp.link](mailto:noam@kavapp.link). Kav is under GPL-3.0, details in [LICENSE](LICENSE).

<p align="center">
  Want to support Kav? You can buy me a coffee.
</p>

<p align="center">
  <a href="https://www.buymeacoffee.com/Noamm"><img alt="Buy Me A Coffee" src="https://cdn.buymeacoffee.com/buttons/v2/default-orange.png" height="37"></a>
</p>
