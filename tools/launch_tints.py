#!/usr/bin/env python3
"""Writes the launch screen's styles from its colors, the list in res/values/launch_tints.xml (LaunchLook.kt).

    python3 tools/launch_tints.py

Android draws the launch screen in a style of the app's own, so each color it may have is a style. For a look the rider
picked it is Launch.T<color>. For the System look it is Launch.S<color>, the same color while the phone is on the side
(day or night) the color is for, and Kav's own launch screen (launch.xml) on the other. To add a theme's background, add
its color to the list and run this. A color once released stays: Android keeps the style by its name."""
import pathlib, re

RES = pathlib.Path(__file__).resolve().parent.parent / "android/app/src/main/res"
HEAD = '<?xml version="1.0" encoding="utf-8"?>\n<!-- Written by tools/launch_tints.py. -->\n<resources>\n'


def light(c):
    r, g, b = (int(c[i:i + 2], 16) / 255 for i in (0, 2, 4))
    y = sum(w * (v / 12.92 if v <= .04045 else ((v + .055) / 1.055) ** 2.4) for w, v in ((.2126, r), (.7152, g), (.0722, b)))
    return y > .1842  # L* 50, as LaunchLook.ink


def write(folder, lines):
    (RES / folder).mkdir(exist_ok=True)
    (RES / folder / "launch_styles.xml").write_text(HEAD + "".join(f"    {l}\n" for l in lines) + "</resources>\n")


tints = re.findall(r"<item>#([0-9A-F]{6})</item>", (RES / "values/launch_tints.xml").read_text())
assert tints and len(tints) == len(set(tints)), "each color once"


def system(c, night):
    parent = f"Theme.Kav.Launch.T{c}" if light(c) != night else "Theme.Kav"
    return f'<style name="Theme.Kav.Launch.S{c}" parent="{parent}" />'


arrays = []
for name, kind in (("kav_launch_picked", "T"), ("kav_launch_system", "S")):
    arrays += [f'<array name="{name}">'] + [f"    <item>@style/Theme.Kav.Launch.{kind}{c}</item>" for c in tints] + ["</array>"]
write("values", arrays)
write("values-v31", [
    f'<style name="Theme.Kav.Launch.T{c}" parent="Theme.Kav.Launch.{"Light" if light(c) else "Dark"}">'
    f'<item name="android:windowSplashScreenBackground">#{c}</item></style>' for c in tints
] + [system(c, False) for c in tints])
write("values-night-v31", [system(c, True) for c in tints])
