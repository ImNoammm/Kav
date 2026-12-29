---
title: לאמת הורדה
description: "לבדוק שהAPK שהורדתם נבנה בGitHub מהקוד, שהוא מה שהמפתח פרסם, ושהוא זהה לבנייה מהקוד."
---

# לאמת הורדה

מורידים את Kav מדף ההורדה או מ[Releases](https://github.com/ImNoammm/kav/releases), ומשם היא מעדכנת את עצמה. שלוש בדיקות עונות על שלוש שאלות שונות. כל אחת מהן עומדת בפני עצמה, ואף אחת מהן לא מחליפה את האחרות.

## שהקובץ נבנה בGitHub מהתג {#built-on-github}

כל גרסה נבנית בGitHub Actions מהתג שלה, וזו חתימה קריפטוגרפית שמקשרת את הגיבוב של הקובץ לריפו, לcommit ולקובץ הworkflow שבנה אותו. [GitHub CLI](https://cli.github.com) בודק אותה:

```sh
gh attestation verify kav-5.5.apk --repo ImNoammm/kav \
  --signer-workflow ImNoammm/kav/.github/workflows/release.yml
```

אפשר לבדוק גם בלי לחבר את המחשב לאינטרנט: מורידים פעם אחת את החתימה ואת שורשי האמון, ומעבירים אותם למחשב המנותק.

```sh
gh attestation download kav-5.5.apk -R ImNoammm/kav
gh attestation trusted-root > trusted_root.jsonl
# על המחשב המנותק:
gh attestation verify kav-5.5.apk -R ImNoammm/kav \
  --bundle sha256:....jsonl --custom-trusted-root trusted_root.jsonl
```

הבדיקה מוכיחה שהבנייה הזאת רצה בGitHub, מהקוד שבתג, ולא במקום אחר. היא לא מוכיחה שהבנייה עצמה נאמנה לקוד: שרת שהשתלט על הworkflow או על אחת התלויות יכול לבנות משהו אחר ולהחתים גם אותו. בשביל זה יש את הבדיקה השלישית.

## שהקובץ הוא מה שהמפתח פרסם {#published-by-the-maintainer}

לכל גרסה מפורסמת יחד עם הAPK גם `SHA256SUMS` וחתימת PGP עליו, `SHA256SUMS.asc`. החתימה נעשית במחשב של המפתח, במפתח שאינו נמצא בGitHub, ולכן קובץ שהוחלף בדרך לא יתאים לה.

```sh
gpg --verify SHA256SUMS.asc SHA256SUMS
sha256sum -c SHA256SUMS --ignore-missing
```

החתימה צריכה לצאת מהמפתח שהטביעה שלו מפורסמת בשני מקומות בלתי תלויים: באתר של Kav, כאן, ובפרופיל של המפתח בGitHub. כדי ששני המקומות יצביעו על מפתח זדוני צריך ששניהם ישתפו פעולה.

## שהבנייה נאמנה לקוד {#rebuild}

זו הבדיקה היחידה שעונה על השאלה שבאמת מעניינת: האם הAPK הוא מה שיוצא מהקוד. בונים מהתג בעצמכם ומשווים.

```sh
git clone https://github.com/ImNoammm/kav.git
cd kav
git checkout v5.5
tools/rebuild.sh
```

הסקריפט בונה את הAPK הלא חתום בדוקר עם אותם כלים שבהם נבנתה הגרסה, ומשווה אותו לזה שפורסם. החתימה של אנדרואיד מכסה כל בייט בAPK, ולכן משווים את התוכן ואת ההחתמה בנפרד: [apksigcopier](https://github.com/obfusk/apksigcopier) מעביר את החתימה מהקובץ שפורסם לקובץ שבניתם, ואם השניים זהים מלבד החתימה ההשוואה עוברת. [`diffoscope`](https://diffoscope.org) מראה מה בדיוק שונה כשהם לא זהים.

אם ההשוואה נופלת, זה מה שצריך לדווח, עם הפלט של `diffoscope`.

## בדיקה אחת לשלושתן {#one-command}

`tools/verify_release.sh` מריץ את שלושתן על קובץ שהורדתם:

```sh
tools/verify_release.sh kav-5.5.apk
```

## מה זה לא מוכיח {#limits}

- החתימה של אנדרואיד מוכיחה שהעדכון ימשיך להיות מאותו מפתח. היא לא מוכיחה מי בנה את הקובץ.
- החתימה של GitHub מוכיחה מי בנה אותו ומאיזה קוד. היא לא מוכיחה שהבנייה נאמנה לקוד.
- בנייה חוזרת מוכיחה שהבנייה נאמנה לקוד שראיתם. היא לא מוכיחה שהקוד עצמו עושה רק מה שהוא אומר.
