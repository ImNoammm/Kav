<p align="left"><sub><a href="README.en.md">English</a></sub></p>

<p align="center">
  <img src=".github/icon.png" width="96" alt="Kav">
</p>

<h1 align="center">Kav</h1>

<p align="center" dir="rtl">
  תחבורה ציבורית בישראל, בלי פרסומות, בלי הרשמה ובלי מעקב.
</p>

<p align="center">
  <a href="https://github.com/ImNoammm/kav/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/ImNoammm/kav?label=release&labelColor=2D2438&color=8E3CC4&style=flat"></a>
  <img alt="Stars" src="https://img.shields.io/github/stars/ImNoammm/kav?label=stars&labelColor=2D2438&color=8E3CC4&style=flat">
  <img alt="Android 8.0 or newer" src="https://img.shields.io/badge/Android-8.0%2B-8E3CC4?logo=android&logoColor=white&labelColor=2D2438&style=flat">
  <a href="LICENSE"><img alt="GPL-3.0" src="https://img.shields.io/badge/license-GPL--3.0-8E3CC4?labelColor=2D2438&style=flat"></a>
</p>

<p align="center" dir="rtl">
  <a href="https://kavapp.link/apk"><img alt="הורדת APK" src=".github/buttons/download-apk-he.png" height="40"></a>
  <a href="https://fdroid.link/#https://imnoammm.github.io/kav-fdroid/repo?fingerprint=01A2D98E221F2F0F7AE6211094D65D2E99BE2D7C2254B2264606E6BFD02B0D88"><img alt="הוספה לF-Droid" src=".github/buttons/add-to-fdroid-he.png" height="40"></a>
  <a href="https://kavapp.link/obtainium.html"><img alt="הוספה לObtainium" src=".github/buttons/add-to-obtainium-he.png" height="40"></a>
</p>

https://github.com/user-attachments/assets/e24440ee-d630-4a5f-b054-bbb5be0134e7

<div dir="rtl">

**תוכן עניינים:** [למה Kav](#למה-kav) · [מה Kav עושה](#מה-kav-עושה) · [פרטיות](#פרטיות) · [להורדה](#להורדה) ·
[למפתחים](#למפתחים) · [קרדיטים](#קרדיטים) · [יצירת קשר](#יצירת-קשר)

## למה Kav

האפליקציה שכולם משתמשים בה לתחבורה ציבורית בישראל הפכה לבלתי שמישה:

- פרסומות על כל המסך
- נדנודים למנוי
- הרשאות שאין להן שום קשר לאוטובוס

אז בניתי את Kav: היא מתכננת נסיעה, אומרת באיזה אוטובוס לעלות ומלווה אתכם עד היעד.

## מה Kav עושה

### תכנון נסיעה

כמה דרכים להגיע, כל אחת עם המחיר שלה.

<details>
<summary>עוד</summary>

- **מחיר** לפי התעריפים של משרד התחבורה, עם חופשי יומי כשהוא זול יותר
- **סדר** לפי הסיכוי שהמסלול יצליח, מכמה שהאוטובוסים באמת איחרו
- **מסלולים בשבילכם:** קצב הליכה, כמה ללכת ופחות החלפות
- **עד שלוש עצירות** בדרך
- **זמנים שמורים:** שעת יציאה או הגעה קבועה, בהקשה אחת

</details>

### בדרך

שלב אחרי שלב, עם האוטובוס שלכם על המפה.

<details>
<summary>עוד</summary>

- **מתקדמת לבד** בזמן שאתם הולכים ונוסעים, והמפה מסתובבת איתכם
- **חלון צף** עם השלב הנוכחי כשיוצאים מהאפליקציה
- **מסלול חדש** מהמקום שלכם אם פספסתם אוטובוס או יצאתם מהמסלול
- **בהתראות** כל הדרך, ובAndroid 16 כעדכון חי
- **בקול** אם רוצים, גם בשיחת טלפון, רק באוזן
- **כבר באוטובוס?** מקישים "ירידה כאן" בדף של הקו, וKav עוקבת עד התחנה

</details>

### התראות על הקווים

עיקופים, עיכובים ותחנות שזזו בנסיעות שלכם.

<details>
<summary>עוד</summary>

- **כבויות** עד שמפעילים אותן
- **מקור:** השרת של Kav, Google או השרת שלכם
- **פרטיות:** השרת של Kav שולח את הרשימה של כל הארץ, אז הוא לא יודע באילו קווים אתם נוסעים

</details>

### אוטובוסים בזמן אמת

כל האוטובוסים על המפה, בזמן אמת ובחינם.

<details>
<summary>עוד</summary>

- **ישר ממשרד התחבורה**, דרך השרת של Kav ([הקוד שלו](server))
- **מסך חי** עם כל התחנות והאוטובוסים סביבכם

</details>

### תחנות וקווים

לוח יציאות לכל תחנה ודף לכל קו.

<details>
<summary>עוד</summary>

- **דף לכל קו:** שני הכיוונים, לוח הזמנים, המסלול והאוטובוסים על הכביש
- **איחורים:** כמה הקו מאחר בדרך כלל בשעה הזאת
- **ווידג׳ט** עם האוטובוסים הבאים בתחנה, גם בלי קליטה
- **עומס:** כמה עמוס בדרך כלל האוטובוס הבא
- **סוג האוטובוס** בכרטיס של אוטובוס בזמן אמת

</details>

### מפה ומראה

מפה משלה, שמורה בטלפון, בעברית או באנגלית.

<details>
<summary>עוד</summary>

- **בלי קליטה:** המפה נשמרת בטלפון, בערך 176 MB, פעם אחת
- **מספרי כבישים** כמו בשלטים, ובניינים בתלת-ממד כשמטים את המפה
- **עוד מפות:** לוויין, ארבע המפות של OpenFreeMap וGovMap
- **מראה:** שחור OLED, בהיר או כהה, עם זכוכית נוזלית
- **מי רואה מה:** בדף [איך Kav עובדת](https://kavapp.link/docs/how-it-works)

</details>

### תשלום

פותחת את רב-פס או את egg כדי לשלם על הנסיעה.

<details>
<summary>עוד</summary>

- **תשלומי Kav:** אפליקציה נפרדת שקוראת את הכרטיס ומחזירה לKav, בAndroid 11 ומעלה
- **היסטוריית נסיעות** בטלפון שלכם
- **לא משלמים בתוך Kav**, וKav לא מספרת לאפליקציית התשלום כלום עליכם

</details>

### דיווח

דיווח למשרד התחבורה על נהג, אוטובוס, פקח או רכבת, בטופס של המשרד, ממולא מהנסיעה שלכם.

### תוספים וערכות נושא

מהקהילה: כרטיסים, לשוניות, סגנונות מפה, כללים למסלולים ועוד.

<details>
<summary>עוד</summary>

- **מוסיפים** ממאגר בGitHub או מקובץ חבילה
- **הגדרות משלו** לכל תוסף
- **ששת התוספים של Kav עצמה** כבויים עד שמפעילים אותם
- **לכתוב תוסף:** [מדריך התוספים](https://kavapp.link/docs/extensions), או [קובץ הסוכן](https://kavapp.link/docs/extensions/agent.txt) לסוכן AI

</details>

## פרטיות

- **אין פרסומות, אין חשבון ואין מעקב**
- **השרת של Kav** יודע רק אילו קווים, תחנות או אזור כללי אתם בודקים, ולא שומר לוגים
- **שרת משלכם** לתכנון, לזמן אמת וללוח הזמנים, כל אחד בנפרד
- **חיפוש פרטי** שלא שולח את המיקום המדויק שלכם
- **פרוקסי** HTTP או SOCKS5 משלכם

הפירוט המלא, שירות אחרי שירות: [מדיניות הפרטיות](https://kavapp.link/privacy-policy).

## להורדה

- **קובץ APK** מ[דף ההורדה](https://kavapp.link/download) או מ[Releases](https://github.com/ImNoammm/kav/releases), שמתעדכן לבד
- **במאגר בF-Droid:** פותחים בטלפון את [הקישור הזה](https://fdroid.link/#https://imnoammm.github.io/kav-fdroid/repo?fingerprint=01A2D98E221F2F0F7AE6211094D65D2E99BE2D7C2254B2264606E6BFD02B0D88) ומאשרים
- **בObtainium:** [מוסיפים את Kav לObtainium](https://kavapp.link/obtainium.html)

כל APK נבנה בGitHub ישר מהקוד, ואפשר לבדוק אותו עם [GitHub CLI](https://cli.github.com):

```sh
gh attestation verify kav-5.5.apk --repo ImNoammm/kav
```

<details>
<summary>אם Play Protect חוסם את ההתקנה</summary>

קורא הכרטיסים של תשלומי Kav הוא שירות נגישות של Android, ולכן Play Protect עלול לעצור את ההתקנה.

1. אם ההתקנה נחסמה, חלון ההגדרה מראה איך להשהות את הסריקה ולנסות שוב, ומזכיר להפעיל אותה שוב בסוף.
2. אם Android לא נותנת להפעיל את תשלומי Kav בהגדרות הנגישות, בוחרים בKav **כן, Android עצרה אותי**.
3. מקישים **פתיחת פרטי האפליקציה**, ובתפריט שלוש הנקודות בוחרים **הרשאה להגדרות מוגבלות**.
4. חוזרים לKav ומפעילים את תשלומי Kav בהגדרות הנגישות.

</details>

## למפתחים

```sh
tools/android_toolchain.sh
tools/android_build.sh :app:assembleRelease
```

- **כלי הבנייה:** הסקריפט הראשון מוריד JDK וAndroid SDK לתוך <span dir="ltr">`~/Android`</span>, בלי לגעת במערכת
- **לוח הזמנים** נבנה כל לילה בGitHub. איך לבנות אותו אצלכם: [לבנות מהקוד](https://kavapp.link/docs/building)
- **שרת משלכם:** [המדריך המלא](server/selfhost/README.he.md). השרת של Kav עונה רק לקובצי הAPK מReleases
- **הנתונים של Kav** פתוחים לכולם: [הקבצים והפורמט](https://kavapp.link/docs/data)

## קרדיטים

<details>
<summary>האפליקציה בנויה על מפות, נתונים וקוד של אחרים, ועל אנשים שעזרו</summary>

- **מפה:** נתונים © תורמי OpenStreetMap, מהבנייה של Protomaps, מוצגת עם MapLibre. תמונות הלוויין מEsri
- **מפות OpenFreeMap:**<br><span dir="ltr">[OpenFreeMap](https://openfreemap.org) (© OpenMapTiles, © OpenStreetMap contributors). Styles: OSM Bright (© MapTiler, OpenMapTiles contributors and Mapbox), OSM Liberty (Maputnik), Dark Matter and Fiord Color (© MapTiler, OpenMapTiles contributors and CARTO). Code under BSD 3-Clause, design under CC BY, Noto fonts under the SIL Open Font License.</span>
- **מספרי הכבישים** מצוירים כמו תמרור 611 של משרד התחבורה
- **נתונים:** לוחות הזמנים והאוטובוסים בזמן אמת ממשרד התחבורה, תיקופי הרב-קו ([tikufim-2021](https://data.gov.il/dataset/tikufim-2021)) וצי האוטובוסים ([bus_fleet](https://data.gov.il/dataset/bus_fleet)) מdata.gov.il
- **תכנון מסלולים:** [OpenTripPlanner](https://github.com/opentripplanner/OpenTripPlanner)
- **חיפוש מקומות:** ההוראות של [Vela Maps](https://github.com/PimpinPumpkin/Vela) (GPL-3.0), גם GoogleSession וBrowserHeaders שלה. כתובות שאין לGoogle מGovMap
- **תרגום ההתראות:** [opus-mt-tc-big-he-en](https://huggingface.co/Helsinki-NLP/opus-mt-tc-big-he-en) של Helsinki-NLP (CC-BY 4.0), על [CTranslate2](https://github.com/OpenNMT/CTranslate2) (MIT)
- **זכוכית נוזלית:** [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) של Kyant0 (Apache 2.0)
- **דף ההגדרה של שרת משלכם:** [htmx](https://htmx.org) (0BSD) ו[QR Code Generator](https://github.com/kazuhikoarase/qrcode-generator) של Kazuhiko Arase (MIT)
- **פליטות:** מקדמי ההמרה לנוסע של ממשלת בריטניה לשנת 2026
- **צבעי המפעילים:** ענף route_colors של <span dir="ltr">[@szaionz](https://github.com/szaionz)</span>

קוד מהתורמים:

- **תכנון המסלולים בשרת**, מפות OpenFreeMap, תגי הקווים והחץ בפס התחנות: <span dir="ltr">[@szaionz](https://github.com/szaionz)</span>
- **מעקב אחרי האוטובוס שאתם בו**, תשלום עם egg ומספרי בתים מGovMap: <span dir="ltr">[@o29mxuhta](https://github.com/o29mxuhta)</span> (גיל)
- **אוטובוסים של אתמול בלילה** בלוח היציאות אחרי חצות: <span dir="ltr">[@Kido130](https://github.com/Kido130)</span>
- **בניית הAPK בGitHub** מהקוד של התג: <span dir="ltr">[@donno2048](https://github.com/donno2048)</span>
- **כפתורי ניקוי** בשדות החיפוש: <span dir="ltr">[@GbaGuy](https://github.com/GbaGuy)</span>
- **הווידג׳ט** של האוטובוסים הבאים: <span dir="ltr">[@bhl0583273229-collab](https://github.com/bhl0583273229-collab)</span>

תודה ל[HTTP Toolkit](https://httptoolkit.com) על רישיון Pro בחינם, ותודה ענקית ל<span dir="ltr">[@yair-654](https://github.com/yair-654)</span> על כל התמיכה, הדיווחים והרעיונות.

הרשימה המלאה עם הרישיונות: [רישיון](https://kavapp.link/docs/license).

</details>

## יצירת קשר

שאלות, רעיונות או גישה לAPI: [noam@kavapp.link](mailto:noam@kavapp.link). הרישיון הוא GPL-3.0, הפרטים ב[LICENSE](LICENSE).

</div>

<p align="center" dir="rtl">
  רוצים לתמוך בKav? אפשר לקנות לי קפה.
</p>

<p align="center">
  <a href="https://www.buymeacoffee.com/Noamm"><img alt="Buy Me A Coffee" src="https://cdn.buymeacoffee.com/buttons/v2/default-orange.png" height="37"></a>
</p>
