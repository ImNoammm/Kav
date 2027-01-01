---
title: Checking a download
description: Check that a Kav APK is the one I published and the one GitHub built from the code, or build it yourself and compare.
---

# Checking a download

GitHub builds Kav's APK from the code, and I sign it on my own computer. You can check both, and you can build Kav
yourself and compare. This works for 6.0 and newer.

## Check the APK

You need [GitHub CLI](https://cli.github.com) (signed in), GnuPG and Python 3.

```sh
git clone https://github.com/ImNoammm/kav.git
cd kav
tools/verify_release.sh ~/Downloads/kav-6.0.apk
```

It checks three things:

1. **I published this file.** Each release has the APK's hash in `SHA256SUMS`, signed with my PGP key, which isn't on
   GitHub.
2. **GitHub built it from the code.** The release also has the build as GitHub made it, `kav-6.0.unsigned`, and GitHub
   confirms which code it came from.
3. **Your file is that build.** Everything inside the two is compared. Only my signature is added, on Kav and on Kav
   payments, the small app inside it.

## My key

```
0699 BC45 D1CA FF01 A02D  39C6 229D 464E 76EE 3306
```

It's also in [the README](https://github.com/ImNoammm/kav#download) on GitHub. If the two aren't the same, don't install the file, and
[tell me](https://github.com/ImNoammm/kav/issues).

## Build it yourself

You need Linux, Git and Python 3. The first command downloads the build tools into `~/Android`.

```sh
tools/android_toolchain.sh
tools/rebuild.sh ~/Downloads/kav-6.0.apk
```

It builds the release's code on your computer and compares every file with the APK you downloaded. One file will be
missing from yours: `assets/kav-server-key`, the key Kav signs its requests to my server with. It isn't in the code, so
only my releases have it.

Now and then `assets/dexopt/baseline.prof` comes out different too, because of
[a bug in Android's build tools](https://f-droid.org/en/docs/Reproducible_Builds/). It isn't code, only a list of what
Android should prepare in advance. Run the script again and it should match.

Three libraries in the APK (`lib/`) come ready-built in the code, so building Kav needs no compiler for them. The source of
each and the script that builds it are beside each other: `android/map` (the map engine), `android/glass` and `android/hook`.
The map engine's script gives the same files byte for byte, so after it `git status` shows no change. It needs
[rustup](https://rustup.rs), a C compiler and the Android NDK r28c:

```sh
ANDROID_NDK_HOME=~/android-ndk-r28c android/map/build.sh
git status
```

This shows that the APK came from the code. What the code does, you can read for yourself.
