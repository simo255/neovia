"""addons/ stays separate from the launcher: the core build never includes it, launcher/ never refers to it,
and every add-on folder follows the rules in addons/README.md."""
import re
import sys
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from test_themes import MAX_SCREENSHOT, jpeg_size  # noqa: E402

ROOT = Path(__file__).resolve().parent.parent
ADDONS = ROOT / "addons"
LAUNCHER = ROOT / "launcher"
TEXT = {".gradle", ".kts", ".java", ".kt", ".xml", ".properties", ".sh", ".ps1", ".pro", ".md"}
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"


def parse_hex_color(value):
    """Parse #RGB, #RRGGBB, #AARRGGBB, or 0xAARRGGBB into (r, g, b, a)."""
    s = value.strip()
    if s.startswith("0x") or s.startswith("0X"):
        s = s[2:]
    elif s.startswith("#"):
        s = s[1:]
    if len(s) == 6:
        return int(s[0:2], 16), int(s[2:4], 16), int(s[4:6], 16), 255
    if len(s) == 8:
        return int(s[2:4], 16), int(s[4:6], 16), int(s[6:8], 16), int(s[0:2], 16)
    raise ValueError(f"Unsupported color literal: {value}")


def composite_over(fg, bg):
    """Alpha-composite fg (r, g, b, a) over opaque bg (r, g, b, _)."""
    a = fg[3] / 255.0
    return (
        round(fg[0] * a + bg[0] * (1.0 - a)),
        round(fg[1] * a + bg[1] * (1.0 - a)),
        round(fg[2] * a + bg[2] * (1.0 - a)),
        255,
    )


def relative_luminance(rgb):
    def channel(c):
        v = c / 255.0
        return v / 12.92 if v <= 0.03928 else ((v + 0.055) / 1.055) ** 2.4

    return 0.2126 * channel(rgb[0]) + 0.7152 * channel(rgb[1]) + 0.0722 * channel(rgb[2])


def contrast_ratio(fg_hex, bg_hex):
    """WCAG 2.2 contrast ratio of fg over opaque bg."""
    bg = parse_hex_color(bg_hex)
    fg = composite_over(parse_hex_color(fg_hex), bg)
    l1, l2 = relative_luminance(fg), relative_luminance(bg)
    if l1 < l2:
        l1, l2 = l2, l1
    return (l1 + 0.05) / (l2 + 0.05)


# Add-ons merged before screenshots were required. This list only shrinks: once one gets a
# screenshot.jpg, take it off here.
SCREENSHOT_WANTED = {"capacity-stats", "frigate-glance", "photo-prints", "photo-screensaver"}


def addon_dirs():
    return sorted(p for p in ADDONS.iterdir() if p.is_dir()) if ADDONS.is_dir() else []


class AddonIsolationTest(unittest.TestCase):
    def test_core_build_does_not_include_addons(self):
        for name in ("settings.gradle", "settings.gradle.kts"):
            settings = LAUNCHER / name
            if settings.is_file():
                text = settings.read_text(encoding="utf-8")
                self.assertNotIn("addons", text, f"launcher/{name} must not include add-ons")
                self.assertEqual(re.findall(r"include\s*\(?\s*['\"]([^'\"]+)", text), [":app"],
                                 "the core build is the launcher app alone")

    def test_launcher_never_references_addons(self):
        for path in LAUNCHER.rglob("*"):
            if not path.is_file() or path.suffix not in TEXT or "build" in path.relative_to(LAUNCHER).parts:
                continue
            text = path.read_text(encoding="utf-8", errors="ignore")
            self.assertNotRegex(text, r"(\.\./)+addons/|\baddons/", f"{path.relative_to(ROOT)} refers to addons/")

    def test_no_prebuilt_apks(self):
        apks = [str(p.relative_to(ROOT)) for p in ADDONS.rglob("*.apk")] if ADDONS.is_dir() else []
        self.assertEqual(apks, [], "no prebuilt APKs in addons/")


class AddonFolderTest(unittest.TestCase):
    def test_every_addon_follows_the_rules(self):
        index = (ADDONS / "README.md").read_text(encoding="utf-8") if ADDONS.is_dir() else ""
        for folder in addon_dirs():
            with self.subTest(addon=folder.name):
                self.assertTrue(any((folder / n).is_file() for n in ("settings.gradle", "settings.gradle.kts")),
                                "an add-on is its own Gradle project")
                readme = folder / "README.md"
                self.assertTrue(readme.is_file(), "an add-on needs its own README")
                self.assertRegex(readme.read_text(encoding="utf-8"), r"(?im)^#+\s*permissions",
                                 "the README lists its permissions under a Permissions heading")
                self.assertIn(f"]({folder.name}/)", index, "addons/README.md needs a row linking this add-on")

    def test_every_addon_has_a_screenshot(self):
        index = (ADDONS / "README.md").read_text(encoding="utf-8") if ADDONS.is_dir() else ""
        for folder in addon_dirs():
            with self.subTest(addon=folder.name):
                shot = folder / "screenshot.jpg"
                if folder.name in SCREENSHOT_WANTED:
                    self.assertFalse(shot.is_file(), "it has a screenshot now: take it off SCREENSHOT_WANTED")
                    continue
                self.assertTrue(shot.is_file(),
                                "no screenshot.jpg: add one of the add-on on a real TV, see addons/README.md")
                data = shot.read_bytes()
                self.assertLessEqual(len(data), MAX_SCREENSHOT, "screenshot.jpg is over 300 KB")
                size = jpeg_size(data)
                self.assertIsNotNone(size, "screenshot.jpg is not a JPEG")
                width, height = size
                self.assertEqual(width * 9, height * 16, f"screenshot.jpg is {width}x{height}, not 16:9")
                self.assertLessEqual(width, 1920, "screenshot.jpg is wider than 1920; 1280x720 is enough")
                row = next((l for l in index.split("\n") if f"]({folder.name}/)" in l), "")
                self.assertIn(f"{folder.name}/screenshot.jpg", row, "the addons/README.md row does not show the screenshot")

    def test_wanted_list_names_real_addons(self):
        names = {p.name for p in addon_dirs()}
        self.assertEqual(SCREENSHOT_WANTED - names, set(), "SCREENSHOT_WANTED names a folder that is gone")


class AddonAccessibilityTest(unittest.TestCase):
    """Static WCAG 2.2 AA contrast, focus indicator, and TalkBack checks for companion add-ons."""

    def test_focus_drawables_meet_nontext_contrast(self):
        canvas = "#0D1117"
        for drawable in sorted(ADDONS.glob("*/app/src/main/res/drawable/*.xml")):
            tree = ET.parse(drawable)
            root = tree.getroot()
            if root.tag != "selector":
                continue
            for item in root.findall("item"):
                if item.attrib.get(f"{ANDROID_NS}state_focused") != "true":
                    continue
                shape = item.find("shape")
                if shape is None:
                    continue
                solid = shape.find("solid")
                stroke = shape.find("stroke")
                solid_color = solid.attrib.get(f"{ANDROID_NS}color") if solid is not None else None
                stroke_color = stroke.attrib.get(f"{ANDROID_NS}color") if stroke is not None else None
                with self.subTest(drawable=str(drawable.relative_to(ROOT))):
                    indicator = stroke_color or solid_color
                    self.assertIsNotNone(indicator, "focused selector state needs a visible stroke or solid color")
                    ratio = contrast_ratio(indicator, canvas)
                    self.assertGreaterEqual(
                        ratio, 3.0,
                        f"{drawable.relative_to(ROOT)} focused indicator {indicator} has {ratio:.2f}:1 (< 3.0:1)",
                    )
                    if stroke_color and solid_color:
                        eff_fill = "#{:02X}{:02X}{:02X}".format(
                            *composite_over(parse_hex_color(solid_color), parse_hex_color(canvas))[:3]
                        )
                        stroke_vs_fill = contrast_ratio(stroke_color, eff_fill)
                        self.assertGreaterEqual(
                            stroke_vs_fill, 3.0,
                            f"{drawable.relative_to(ROOT)} stroke {stroke_color} vs fill {eff_fill} is {stroke_vs_fill:.2f}:1 (< 3.0:1)",
                        )
                    if drawable.name == "row_background.xml" and solid_color:
                        eff_fill = "#{:02X}{:02X}{:02X}".format(
                            *composite_over(parse_hex_color(solid_color), parse_hex_color(canvas))[:3]
                        )
                        desc_ratio = contrast_ratio("#B1BAC4", eff_fill)
                        self.assertGreaterEqual(
                            desc_ratio, 4.5,
                            f"{drawable.relative_to(ROOT)} focused fill {eff_fill} drops #B1BAC4 text to {desc_ratio:.2f}:1 (< 4.5:1)",
                        )

    def test_layout_imageviews_have_accessibility_semantics(self):
        for layout in sorted(ADDONS.glob("*/app/src/main/res/layout/*.xml")):
            tree = ET.parse(layout)
            for img in tree.getroot().iter("ImageView"):
                with self.subTest(layout=str(layout.relative_to(ROOT)), id=img.attrib.get(f"{ANDROID_NS}id")):
                    desc = (img.attrib.get(f"{ANDROID_NS}contentDescription") or "").strip()
                    important = (img.attrib.get(f"{ANDROID_NS}importantForAccessibility") or "").strip()
                    self.assertTrue(
                        bool(desc) or important == "no",
                        f"{layout.relative_to(ROOT)} has an ImageView without contentDescription or importantForAccessibility='no'",
                    )

    def test_java_imageviews_have_accessibility_semantics(self):
        java_files = [
            ADDONS / "prayer-times/app/src/main/java/com/majnioui/tv/prayer/MainActivity.java",
            ADDONS / "frigate-glance/app/src/main/java/io/github/nickld/frigateglance/OverlayCard.java",
            ADDONS / "frigate-glance/app/src/main/java/io/github/nickld/frigateglance/FullscreenActivity.java",
        ]
        for path in java_files:
            with self.subTest(file=str(path.relative_to(ROOT))):
                text = path.read_text(encoding="utf-8")
                self.assertIn("new ImageView", text)
                self.assertTrue(
                    "setContentDescription(" in text or "setImportantForAccessibility(" in text,
                    f"{path.relative_to(ROOT)} creates an ImageView without contentDescription or importantForAccessibility",
                )

    def test_dark_glass_rows_avoid_low_contrast_tokens(self):
        for addon in ("brightness", "frigate-glance", "headphones"):
            for path in sorted((ADDONS / addon / "app/src/main").rglob("*")):
                if not path.is_file() or path.suffix not in {".java", ".xml"}:
                    continue
                text = path.read_text(encoding="utf-8")
                with self.subTest(file=str(path.relative_to(ROOT))):
                    self.assertNotRegex(
                        text, r"(?i)(0xFF|#)8B949E",
                        f"{path.relative_to(ROOT)} still uses low-contrast #8B949E instead of #B1BAC4",
                    )
        brightness_main = (
            ADDONS / "brightness/app/src/main/java/io/github/maxhayim/brightness/MainActivity.java"
        ).read_text(encoding="utf-8")
        self.assertNotIn("0.5f", brightness_main, "brightness MainActivity must not apply setAlpha(0.5f) to focusable rows")

    def test_weather_aqi_and_backdrops_meet_contrast(self):
        forecast = (
            ADDONS / "weather/app/src/main/java/io/github/sumyabazar1/weather/Forecast.java"
        ).read_text(encoding="utf-8")
        m = re.search(r"AQI_COLOUR\s*=\s*\{([^}]+)\}", forecast)
        self.assertIsNotNone(m, "Forecast.java must define AQI_COLOUR")
        colors = re.findall(r"0x[0-9A-Fa-f]{8}", m.group(1))
        self.assertEqual(len(colors), 6, "AQI_COLOUR must have 6 bands")
        for idx, pill_color in enumerate(colors):
            text_color = "0xFF1A1A1A" if idx == 1 else "0xFFFFFFFF"
            ratio = contrast_ratio(text_color, pill_color)
            self.assertGreaterEqual(
                ratio, 4.5,
                f"Weather AQI band {idx} ({pill_color} with {text_color}) has {ratio:.2f}:1 (< 4.5:1)",
            )

        backdrop_stops = re.findall(r"new int\[\]\{(0x[0-9A-Fa-f]{8}),\s*(0x[0-9A-Fa-f]{8})\}", forecast)
        self.assertGreaterEqual(len(backdrop_stops), 3)
        for layout_name in ("activity_weather.xml", "item_day.xml"):
            layout_path = ADDONS / "weather/app/src/main/res/layout" / layout_name
            tree = ET.parse(layout_path)
            for tv in tree.getroot().iter("TextView"):
                tc = tv.attrib.get(f"{ANDROID_NS}textColor", "")
                if not tc.startswith("#"):
                    continue
                for top, _ in backdrop_stops:
                    ratio = contrast_ratio(tc, top)
                    self.assertGreaterEqual(
                        ratio, 4.5,
                        f"{layout_name} text {tc} over backdrop {top} has {ratio:.2f}:1 (< 4.5:1)",
                    )

    def test_prayer_times_accent_meets_contrast(self):
        config = ET.parse(ADDONS / "prayer-times/app/src/main/res/values/config.xml")
        accent = next(
            (el.text.strip() for el in config.getroot().findall("color") if el.attrib.get("name") == "accent"),
            None,
        )
        self.assertIsNotNone(accent, "prayer-times config.xml must define color/accent")
        for fg in ("#FFFFFFFF", "#F2FFFFFF"):
            ratio = contrast_ratio(fg, accent)
            self.assertGreaterEqual(
                ratio, 4.5,
                f"Prayer Times highlight {fg} on {accent} has {ratio:.2f}:1 (< 4.5:1)",
            )

    def test_pill_focus_strokes_meet_nontext_contrast(self):
        for rel in (
            "sleep-timer/app/src/main/java/io/github/luyzfernando08/sleeptimer/Ui.java",
            "tv-static/app/src/main/java/io/github/luyzfernando08/tvstatic/SettingsActivity.java",
        ):
            path = ADDONS / rel
            text = path.read_text(encoding="utf-8")
            with self.subTest(file=rel):
                self.assertIn("setStroke(", text, f"{rel} focused pill must draw a visible focus stroke")
                m = re.search(r"state_focused\}\s*,\s*pill\([^)]*(0x[0-9A-Fa-f]{8})\s*,\s*(0x[0-9A-Fa-f]{8})", text)
                self.assertIsNotNone(m, f"{rel} focused pill must specify fill and stroke colors")
                fill_color, stroke_color = m.group(1), m.group(2)
                self.assertGreaterEqual(contrast_ratio(stroke_color, "#0B0D12"), 3.0)
                self.assertGreaterEqual(contrast_ratio("#FFFFFFFF", fill_color), 4.5)

    def test_talkback_semantics_present(self):
        row_java = (
            ADDONS / "brightness/app/src/main/java/io/github/maxhayim/brightness/Row.java"
        ).read_text(encoding="utf-8")
        for token in (
            "setAccessibilityDelegate",
            "SeekBar",
            "RangeInfo",
            "ACTION_SCROLL_FORWARD",
            "ACTION_SCROLL_BACKWARD",
            "announceForAccessibility",
        ):
            self.assertIn(token, row_java, f"Brightness Row.java missing {token}")

        overlay_java = (
            ADDONS / "frigate-glance/app/src/main/java/io/github/nickld/frigateglance/OverlayCard.java"
        ).read_text(encoding="utf-8")
        self.assertIn("setAccessibilityLiveRegion", overlay_java)
        self.assertIn("announceForAccessibility", overlay_java)

        picker_java = (
            ADDONS / "frigate-glance/app/src/main/java/io/github/nickld/frigateglance/KeyPickerDialog.java"
        ).read_text(encoding="utf-8")
        self.assertIn("setAccessibilityLiveRegion", picker_java)
        self.assertIn("announceForAccessibility", picker_java)

        warning_java = (
            ADDONS / "sleep-timer/app/src/main/java/io/github/luyzfernando08/sleeptimer/WarningActivity.java"
        ).read_text(encoding="utf-8")
        self.assertIn("announceForAccessibility", warning_java)
        self.assertIn("shouldAnnounce", warning_java)


if __name__ == "__main__":
    unittest.main()
