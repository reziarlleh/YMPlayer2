"""Export the copper treatment from the approved monochrome YM outline."""
from pathlib import Path
import re
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parents[1]
BRAND = ROOT / "docs/design/brand"
RES = ROOT / "app/src/main/res"
DESIGN = ROOT / "designsystem/src/main"
ANDROID = "http://schemas.android.com/apk/res/android"
AAPT = "http://schemas.android.com/aapt"
SVG = "http://www.w3.org/2000/svg"
BACKGROUND = "#191715"

OUTLINE = ElementTree.parse(BRAND / "ym-logo-mono.svg").find(f"{{{SVG}}}path").attrib["d"]
CUT_FACE = re.findall(r"M[^Z]+Z", OUTLINE)[2]
FACE_STOPS = [(0, "#F6B387"), (0.52, "#D77A50"), (1, "#B25332")]
CUT_STOPS = [(0, "#FFD0A7"), (0.46, "#F4A171"), (1, "#CA663E")]
FACE_LINE = (14, 18, 93, 83)
CUT_LINE = (80, 18, 49, 56)


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text.rstrip() + "\n", encoding="utf-8")


def svg(body, size):
    return f'<svg xmlns="{SVG}" width="{size}" height="{size}" viewBox="0 0 {size} {size}">{body}</svg>'


def svg_gradient(name, line, stops):
    x1, y1, x2, y2 = line
    items = "".join(f'<stop offset="{offset}" stop-color="{color}"/>' for offset, color in stops)
    return (f'<linearGradient id="{name}" gradientUnits="userSpaceOnUse" '
            f'x1="{x1}" y1="{y1}" x2="{x2}" y2="{y2}">{items}</linearGradient>')


GRADIENTS = ("<defs>" + svg_gradient("ym-face", FACE_LINE, FACE_STOPS)
             + svg_gradient("ym-cut", CUT_LINE, CUT_STOPS) + "</defs>")


def svg_glyph():
    return (f'<path fill="url(#ym-face)" fill-rule="evenodd" d="{OUTLINE}"/>'
            f'<path fill="url(#ym-cut)" d="{CUT_FACE}"/>')


def vector(body, size=108):
    return (f'<vector xmlns:android="{ANDROID}" xmlns:aapt="{AAPT}" '
            f'android:width="{size}dp" android:height="{size}dp" '
            f'android:viewportWidth="{size}" android:viewportHeight="{size}">\n'
            f'{body}\n</vector>')


def android_gradient(path, line, stops, indent):
    x1, y1, x2, y2 = line
    inner = indent + "    "
    items = "\n".join(
        f'{inner}        <item android:offset="{offset}" android:color="{color}" />'
        for offset, color in stops
    )
    return (f'{indent}<path android:fillType="evenOdd" android:pathData="{path}">\n'
            f'{inner}<aapt:attr name="android:fillColor">\n'
            f'{inner}    <gradient android:startX="{x1}" android:startY="{y1}" '
            f'android:endX="{x2}" android:endY="{y2}" android:type="linear">\n'
            f'{items}\n{inner}    </gradient>\n{inner}</aapt:attr>\n{indent}</path>')


def vector_glyph(indent):
    return "\n".join((android_gradient(OUTLINE, FACE_LINE, FACE_STOPS, indent),
                      android_gradient(CUT_FACE, CUT_LINE, CUT_STOPS, indent)))


write(BRAND / "ym-logo.svg", svg(GRADIENTS + svg_glyph(), 100))
write(BRAND / "launcher-preview.svg", svg(
    GRADIENTS + f'<rect width="108" height="108" rx="24" fill="{BACKGROUND}"/>'
    f'<g transform="translate(20 18) scale(.72)">{svg_glyph()}</g>', 108))
write(RES / "drawable/ic_launcher_foreground.xml", vector(
    '    <group android:translateX="20" android:translateY="18" android:scaleX="0.72" android:scaleY="0.72">\n'
    + vector_glyph("        ") + "\n    </group>"
))
# Android notifications use the alpha mask of this resource.
write(RES / "drawable/ic_launcher.xml", vector(
    f'    <path android:fillType="evenOdd" android:fillColor="#FFFFFF" android:pathData="{OUTLINE}" />', 100
))

# The moving reflection is clipped to the polished metal between the two cuts.
shine = android_gradient("M-25,0H25V100H-25Z", (-25, 0, 25, 0),
                         [(0, "#00FFFFFF"), (0.5, "#B3FFF0C9"), (1, "#00FFFFFF")], "            ")
write(RES / "drawable-v31/ym_launch_icon.xml", vector(
    '    <group android:translateX="26" android:translateY="26" android:scaleX="0.55" android:scaleY="0.55">\n'
    + vector_glyph("        ") + "\n"
    + f'        <clip-path android:pathData="{CUT_FACE}" />\n'
    + '        <group android:name="reflection" android:translateX="20">\n'
    + shine + "\n        </group>\n    </group>"
))

# Keep the outlined Player2 lettering on the common baseline.
for name in ("ym-wordmark-white", "ym-wordmark-black", "tv-banner", "tv-banner-light"):
    file = BRAND / f"{name}.svg"
    text = re.sub(r'<defs>.*?</defs>', "", file.read_text(encoding="utf-8"), count=1)
    mark = r'<g id="ym-copper".*?</g>|<path transform="translate\(-6\.78988 -18\.0\)"[^>]*/>'
    text, count = re.subn(mark, f'<g id="ym-copper" transform="translate(-6.78988 -18.0)">{svg_glyph()}</g>', text)
    assert count == 1, file
    end = text.index(">") + 1
    write(file, text[:end] + GRADIENTS + text[end:])

for suffix in ("white", "black"):
    file = DESIGN / f"res/drawable/ym_wide_{suffix}.xml"
    text = file.read_text(encoding="utf-8")
    if "xmlns:aapt" not in text:
        text = text.replace(f'xmlns:android="{ANDROID}"', f'xmlns:android="{ANDROID}" xmlns:aapt="{AAPT}"')
    group = r'(<group android:translateX="-6\.78988" android:translateY="-18">).*?(        </group>)'
    text, count = re.subn(group, lambda match: match[1] + "\n" + vector_glyph("            ") + "\n" + match[2],
                          text, count=1, flags=re.S)
    assert count == 1, file
    write(file, text)

kt = DESIGN / "kotlin/dev/petrov/ymplayer2/designsystem/skin/YmBrandLogo.kt"
template = kt.read_text(encoding="utf-8")
constants = (f'private const val YM_PATH = "{OUTLINE}"\n'
             f'private const val CUT_FACE = "{CUT_FACE}"')
template = re.sub(r'private const val YM_PATH = "[^"]*"(?:\n+private const val CUT_FACE = "[^"]*")?', constants, template)
for name, stops in (("faceStops", FACE_STOPS), ("cutStops", CUT_STOPS)):
    colors = ", ".join(f'{offset:g}f to Color(0xFF{color[1:]})' for offset, color in stops)
    template = re.sub(rf'private val {name} = arrayOf\([^\n]*\)',
                      f'private val {name} = arrayOf({colors})', template)
write(kt, template)
print("Generated the copper artwork from the approved YM silhouette.")
