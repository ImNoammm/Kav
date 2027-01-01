---
title: "The words a rider meets"
editLink: false
---

<div v-pre>

# The words a rider meets

When you tell riders how to use your extension, use Kav's own names for things. These are the exact words, in English
and Hebrew, taken from Kav 6.0's code (`ui/ExtensionsScreen.kt`, `ui/ExtensionParts.kt`, `ui/ExtSlots.kt`,
`ui/ExtPages.kt`, `ui/ExtHiddenRoutes.kt`, `ui/DirectionsOnline.kt`). **If the app and this page ever differ, the app
is right**: wording changes between versions, so quote a switch's name, and do not build a manual on a whole
sentence.

## Where things are

A rider reaches everything by one path: **Settings**, then **Extensions**. That screen lists each source with its
extensions, each with its own switch. A tap on an extension opens its page.

| English | Hebrew | Where, or when |
|---|---|---|
| Extensions | תוספים | the entry in Kav's Settings, and the screen's title |
| Add a source | הוספת מקור | the plus on the Sources screen, and the sheet it opens |
| Sources | מקורות | a row on the Extensions screen: every source; its header has Check now (a refresh icon) and the plus |
| Check now | בדיקה עכשיו | asks GitHub for every source's latest release now |
| Add a bundle file | הוספת קובץ חבילה | in the Add a source sheet: adds a `.kavb` from the phone as a source of its own |
| From the community list | מרשימת הקהילה | in the same sheet: up to five sources from kavapp.link/community not added yet |
| Private repository | מאגר פרטי | the lock in the same sheet: a field for a GitHub token |
| Themes, Languages | ערכות נושא, שפות | rows on the Extensions screen, once one is added |
| Options | אפשרויות | on the Extensions screen: the security block list, safe mode, About extensions |
| Security block list | רשימת חסימה אבטחתית | the switch there, on by default |
| Safe mode | מצב בטוח | the switch there: Kav starts with every extension off |
| Third-party | צד שלישי | under a source's or an extension's name. "Made by Kav" (נוצר על ידי Kav) for Kav's own source |
| Settings | הגדרות | the card on an extension's page, while it is on: its switches, its pages and widgets, then the settings your manifest declares |
| Details | פרטים | folded on an extension's page: what it can do (the lines below), when it was installed and its files' SHA-256 |
| Log | יומן | a row that opens its log: its `kav.log` lines and its failures |
| Report an issue | דיווח על בעיה | on an extension's page and a source's page |
| Remove | הסרה | on a source's page: removes the source, its extensions and their settings |

## The switches

At the top of an extension's page is its own switch: "On" (פועל) or "Off" (כבוי), with "Turn it on to use it" (הפעילו כדי להשתמש בו)
under it while it is off. The others are in its "Settings" card:

| English | Hebrew | For |
|---|---|---|
| Home card | כרטיס במסך הבית | `slot.home`. On from the start |
| Line under each route | שורה מתחת לכל מסלול | `slot.results`. On from the start |
| Part of a trip's page | חלק בעמוד של נסיעה | `slot.trip`. On from the start |
| Row on stop boards | שורה בלוחות תחנה | `slot.stop`. On from the start |
| Read your trip history | קריאת היסטוריית הנסיעות שלכם | `trips.history` |
| Follow your trips | מעקב אחרי הנסיעות שלכם | `trips.follow` |
| Plan trips | תכנון נסיעות | `plan.provide` |
| Time walks | חישוב זמני הליכה | `walk.time` |
| Judge changes | בדיקת החלפות | `transfer.policy` |
| Filter routes | סינון מסלולים | `results.filter` |
| Order Recommended | סידור "מומלץ" | `results.rank` |
| Show tags on routes | הצגת תגיות על מסלולים | `results.annotate` |
| Show no routes on a failure | לא להציג מסלולים כשיש תקלה | under a walking model, a transfer rule or a filter that is on. Starts on for the first two, and off for a filter |
| Use as my Home screen | שימוש כמסך הבית שלי | `home.body` |
| Use this look | שימוש במראה הזה | an extension's `theme` contribution |
| Use this theme | שימוש בערכת הנושא | a theme (`"kind": "theme"`): its switch at the top of its page. Elsewhere each theme has Apply (החלה), and a tick once applied |
| Use this font | שימוש בגופן הזה | the same for a theme that is only a font |
| Use this language | שימוש בשפה הזו | the same for a language (`"kind": "language"`) |
| Kav's own look | המראה של Kav | the "Kav" row of the themes list, which takes every theme off |
| Kav's own languages | השפות של Kav | the row for English, Hebrew, Arabic and Russian in the languages list |
| Runs its own code, with full access | מריצה קוד משלה, עם גישה מלאה | at the top of a theme's or a language's page, when it has `native` |

A page marked `"tab": true` gets a switch named after the page: "Show &lt;page title> as a tab" ("הצגת &lt;page title>
כלשונית"). Every other page that opens on its own gets a row "Open &lt;page title>" ("פתיחת &lt;page title>"), and every widget
"Add &lt;widget title> to the home screen" ("הוספת &lt;widget title> למסך הבית"). A stop board (`board.provide`) has no switch
of its own: its stops are there whenever the extension is on.

## The lines under "Details"

These are the lines of [what-riders-see.md](/en/docs/extensions/what-riders-see), in Kav's words. Where a line ends with a colon, Kav
adds the permissions or what is changed.

| English | Hebrew | Line |
|---|---|---|
| Trip planner | מתכנן מסלולים | `plan.provide` |
| Timetables and stop boards | לוחות זמנים ולוחות תחנה | `board.provide` |
| Stop photos | תמונות של תחנות | `stop.photo` (API 5) |
| Buttons on the trip's notification | כפתורים בהתראת הנסיעה | `trip.notification` (API 5) |
| Adds a button to trip results | מוסיף כפתור לתוצאות החיפוש | `results.button` (API 5) |
| Adds routes to your results | מוסיף מסלולים לתוצאות | `results.add` (API 5) |
| Reads your recent trips, if you allow it | קורא את הנסיעות האחרונות שלכם, אם תאשרו | `trips.history` (API 5) |
| Follows the trips you take, if you allow it | עוקב אחרי הנסיעות שלכם, אם תאשרו | `trips.follow` (API 5) |
| Walking model | מודל הליכה | `walk.time` |
| Transfer rule | כלל החלפות | `transfer.policy` |
| Route filter | מסנן מסלולים | `results.filter` |
| Ranker | מדרג מסלולים | `results.rank` |
| Route tags | תגיות למסלולים | `results.annotate` |
| Own screens | מסכים ייעודיים | key `page.provide` |
| A tab you can pin | לשונית שאפשר להצמיד | key `tab` |
| Can replace your Home screen | יכול להחליף את מסך הבית שלכם | key `home.body` |
| Changes how Kav looks | משנה את המראה של Kav | key `theme` |
| Puts Kav in another language | מעביר את Kav לשפה אחרת | key `language` |
| Map | מפה | `adds`: `map` |
| Notifications | התראות | `adds`: `notifications` |
| Location | מיקום | `adds`: `location` |
| Settings | הגדרות | `adds`: `settings` |
| Home card | כרטיס במסך הבית | key `slot.home` |
| Line on trip results | שורה בתוצאות החיפוש | key `slot.results` |
| Part on a trip's page | חלק בעמוד של נסיעה | key `slot.trip` |
| Row on stop boards | שורה בלוחות תחנה | key `slot.stop` |
| Home screen widgets | ווידג׳טים למסך הבית | key `widget.provide` |
| Takes over actions | לוקח על עצמו פעולות | key `actions` |
| Changes screen parts | משנה חלקי מסכים | key `parts` |
| Changes how Kav itself works | משנה את האופן שבו Kav עצמה פועלת | key `hooks` |
| Sees a picture of the screen | רואה תמונה של המסך | key `screen.capture` |
| Sees your trip searches | רואה את חיפושי המסלולים שלכם | key `searches` |
| Changes your results: | משנה את התוצאות שלכם: | key `results`, followed by what changes |
| Asks for: | מבקש הרשאות: | key `permissions` |

After "Changes your results:" Kav lists what changes: "walk times" (זמני הליכה), "which changes you can make" (אילו
החלפות אפשר לעשות), "which routes show" (אילו מסלולים מוצגים), "their order" (הסדר שלהם), "tags on routes" (תגיות על
מסלולים).

Your reason follows a line after "From the publisher:" ("מהמפרסם:").

A Home card of yours has your extension's name as its title. Nothing else of yours carries a label: not a route your planner gave, a line of yours under a search's route, a stop of yours in Kav's lists, nor a card on a trip's page or a stop board.

## When something of yours hides routes or does not run

| English | Hebrew | Where, or when |
|---|---|---|
| &lt;n> routes hidden by &lt;name> | &lt;n> מסלולים הוסתרו על ידי &lt;name> | under a search's routes, with a "Show" (הצגה) button; "1 route hidden by &lt;name>" for one |
| Showing &lt;n> hidden routes | מוצגים גם &lt;n> מסלולים שהוסתרו | after the rider tapped Show |
| Shown without &lt;name>: it didn't answer in time. | המסלולים מוצגים בלי &lt;name>, כי הוא לא ענה בזמן. | under a search, when a rule failed with "Show no routes on a failure" off |
| Shown without &lt;name>: Kav couldn't ask it about these routes. | המסלולים מוצגים בלי &lt;name>, כי Kav לא הצליחה לשאול אותו על המסלולים האלה. | under a search, the same, when what Kav would send the rule is more than one call carries |
| Can't use your walking rules (&lt;name>) right now, so no routes are shown. | אי אפשר להשתמש כרגע בכללי ההליכה שלכם (&lt;name>), ולכן לא מוצגים מסלולים. | a rule failed with "Show no routes on a failure" on; also "your transfer rules", "your route filter". With "Try again" and "Show routes without this check" |
| &lt;name> couldn't plan this trip. | &lt;name> לא הצליח לתכנן את הנסיעה הזו. | the planner failed; Kav's own planner isn't asked instead |
| &lt;name> answered something Kav can't read as routes. | &lt;name> החזיר תשובה שKav לא יכולה לקרוא כמסלולים. | the planner's answer was refused |
| Turned off by Kav | Kav כיבתה את התוסף | on the extension's page, with "Made Kav close twice" (גרם לKav להיסגר פעמיים) and a "Turn on" (הפעלה) button |
| &lt;name> was turned off after making Kav close | &lt;name> כובה אחרי שגרם לKav להיסגר | a popup as Kav opens |
| Made Kav close | גרם לKav להיסגר | on the Extensions screen, under that extension |

Under "&lt;n> routes hidden by &lt;name>" Kav puts the reasons your filter or transfer rule gave, in a small line, as you
wrote them. With two extensions it names both ("by &lt;one> and &lt;other>"); with more, "by &lt;n> extensions" ("על ידי &lt;n>
תוספים").

A card whose code fails shows nothing at all, not a message.

</div>
