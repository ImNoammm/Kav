---
title: לבדוק את ההורדה
description: "לבדוק שהAPK של Kav הוא זה שפרסמתי ושGitHub בנה מהקוד, או לבנות אותו בעצמכם ולהשוות."
---

# לבדוק את ההורדה

GitHub בונה את הAPK של Kav מהקוד, ואני חותם עליו במחשב שלי. אפשר לבדוק את שני הדברים, ואפשר גם לבנות את Kav בעצמכם
ולהשוות. זה עובד מגרסה 6.0 והלאה.

## לבדוק את הAPK {#check-the-apk}

צריך [GitHub CLI](https://cli.github.com) (מחובר לחשבון), GnuPG וPython 3.

```sh
git clone https://github.com/ImNoammm/kav.git
cd kav
tools/verify_release.sh ~/Downloads/kav-6.0.apk
```

הסקריפט בודק שלושה דברים:

1. **אני פרסמתי את הקובץ הזה.** בכל גרסה יש קובץ `SHA256SUMS` עם הhash של הAPK, חתום במפתח הPGP שלי, שלא נמצא בGitHub.
2. **GitHub בנה אותו מהקוד.** בגרסה נמצא גם הקובץ כמו שGitHub בנה אותו (`.unsigned`), וGitHub מאשר מאיזה קוד הוא נבנה.
3. **הקובץ שלכם הוא אותה בנייה.** הסקריפט משווה את כל מה שבתוך שני הקבצים. רק החתימה שלי נוספה, על Kav ועל תשלומי
   Kav, האפליקציה הקטנה שבתוכה.

## המפתח שלי {#my-key}

```
0699 BC45 D1CA FF01 A02D  39C6 229D 464E 76EE 3306
```

הוא מופיע גם ב[README](https://github.com/ImNoammm/kav#הורדה) בGitHub. אם השניים לא זהים, אל תתקינו את הקובץ
ו[ספרו לי](https://github.com/ImNoammm/kav/issues).

## לבנות בעצמכם {#build-it-yourself}

צריך Linux,‏ Git וPython 3. הפקודה הראשונה מורידה את כלי הבנייה לתוך `~/Android`.

```sh
tools/android_toolchain.sh
tools/rebuild.sh ~/Downloads/kav-6.0.apk
```

הסקריפט בונה את הקוד של הגרסה במחשב שלכם ומשווה כל קובץ לAPK שהורדתם. קובץ אחד יהיה חסר אצלכם:
`assets/kav-server-key`, המפתח שבו Kav חותמת על הבקשות לשרת שלי. הוא לא נמצא בקוד, ולכן הוא קיים רק בגרסאות שלי.

מדי פעם גם `assets/dexopt/baseline.prof` יוצא שונה, בגלל
[באג בכלי הבנייה של Android](https://f-droid.org/en/docs/Reproducible_Builds/). אין בו קוד, רק רשימה של מה שAndroid
צריכה להכין מראש. מריצים את הסקריפט שוב, והוא אמור לצאת זהה.

שלוש ספריות בAPK (`lib/`) נמצאות בקוד כבר בנויות, אז אין צורך במהדר שלהן כדי לבנות את Kav. קוד המקור של כל אחת והסקריפט שבונה
אותה נמצאים יחד: `android/map` (מנוע המפה), `android/glass` ו`android/hook`. הסקריפט של מנוע המפה מוציא בדיוק את אותם
קבצים, ולכן אחריו `git status` לא מראה שום שינוי. הוא צריך [rustup](https://rustup.rs), מהדר C וAndroid NDK r28c:

```sh
ANDROID_NDK_HOME=~/android-ndk-r28c android/map/build.sh
git status
```

זה מראה שהAPK נבנה מהקוד. מה הקוד עושה, אפשר לקרוא לבד.
