#!/usr/bin/env python3
"""Generate the five .cube looks and their index.

Each look is a small, explicit recipe: a filmic tone curve on luminance, a
split tone, then saturation. Skin hues are protected by blending chroma back
towards the ungraded value. `tools/test_luts.py` checks the results.

    python3 tools/gen_luts.py           # write assets/luts
    python3 tools/gen_luts.py --check   # fail if committed files differ
"""
import colorsys
import hashlib
import json
import sys
from pathlib import Path

SIZE = 33
OUT = Path(__file__).resolve().parent.parent / "assets" / "luts"
LUMA = (0.2126, 0.7152, 0.0722)


def clamp(v):
    return min(1.0, max(0.0, v))


def smooth(a, b, v):
    t = clamp((v - a) / (b - a))
    return t * t * (3 - 2 * t)


def luma(c):
    return sum(w * v for w, v in zip(LUMA, c))


def tone(v, contrast, toe, shoulder):
    """Monotonic filmic curve. `toe` lifts black, `shoulder` lowers white."""
    v = v + contrast * (v * v * (3 - 2 * v) - v)
    if v > 0.75:
        t = (v - 0.75) / 0.25
        v = 0.75 + 0.25 * (t - (1 - shoulder) * 4 * t * t)
    return toe + (1 - toe) * v


def skin_weight(c):
    """1 for typical skin hues at any brightness, fading to 0 outside them."""
    h, s, _ = colorsys.rgb_to_hsv(*c)
    degrees = h * 360
    signed = degrees if degrees < 180 else degrees - 360
    hue = smooth(-5, 10, signed) * (1 - smooth(40, 55, signed))
    return hue * smooth(0.08, 0.2, s) * (1 - smooth(0.75, 0.95, s))


def grade(c, look):
    y = luma(c)
    if look.get("mono"):
        grey = sum(w * v for w, v in zip(look["mono"], c))
        g = tone(grey, look["contrast"], look["toe"], look["shoulder"])
        return (g, g, g)
    new_y = tone(y, look["contrast"], look["toe"], look["shoulder"])
    # Apply the curve to luminance and carry chroma across, so hue holds.
    chroma = [v - y for v in c]
    mid = 4 * y * (1 - y)
    shadow, high = (1 - y) ** 2 * smooth(0.0, 0.2, y), y ** 2 * (1 - smooth(0.85, 1.0, y))
    protect = skin_weight(c) * look.get("protect", 0.7)
    out = []
    for i in range(3):
        tint = (look["shadows"][i] * shadow + look["mids"][i] * mid + look["highs"][i] * high)
        v = new_y + chroma[i] * look["saturation"] + tint
        neutral_path = new_y + chroma[i]
        out.append(clamp(v + (neutral_path - v) * protect))
    return tuple(out)


LOOKS = [
    ("natural_daylight", "Natural Daylight", dict(
        contrast=0.16, toe=0.0, shoulder=0.98, saturation=1.04,
        shadows=(0.0, 0.0, 0.004), mids=(0.0, 0.0, 0.0), highs=(0.004, 0.002, 0.0))),
    ("warm_editorial", "Warm Editorial", dict(
        contrast=0.20, toe=0.018, shoulder=0.965, saturation=0.94,
        shadows=(0.008, 0.0, -0.004), mids=(0.022, 0.006, -0.020), highs=(0.018, 0.008, -0.022))),
    ("golden_hour", "Golden Hour Film", dict(
        contrast=0.14, toe=0.025, shoulder=0.96, saturation=1.06,
        shadows=(0.004, -0.002, 0.004), mids=(0.030, 0.008, -0.026), highs=(0.018, 0.009, -0.024))),
    ("cool_nordic", "Cool Nordic", dict(
        contrast=0.12, toe=0.030, shoulder=0.97, saturation=0.84, protect=0.85,
        shadows=(-0.014, 0.002, 0.022), mids=(-0.012, 0.0, 0.016), highs=(-0.006, 0.002, 0.010))),
    ("crisp_mono", "Crisp Monochrome", dict(
        contrast=0.34, toe=0.006, shoulder=0.985, mono=(0.34, 0.56, 0.10))),
]


def cube_text(name, look):
    lines = [f'TITLE "AetherCam {name}"', f"LUT_3D_SIZE {SIZE}"]
    top = SIZE - 1
    for b in range(SIZE):
        for g in range(SIZE):
            for r in range(SIZE):
                out = grade((r / top, g / top, b / top), look)
                lines.append(" ".join(f"{clamp(c):.6f}" for c in out))
    return "\n".join(lines) + "\n"


def build():
    files, index = {}, []
    for look_id, name, look in LOOKS:
        text = cube_text(name, look)
        files[f"{look_id}.cube"] = text
        digest = hashlib.sha256(text.encode()).hexdigest()
        index.append({"id": look_id, "name": name, "file": f"{look_id}.cube", "sha256": digest})
    files["index.json"] = json.dumps({"looks": index}, indent=2) + "\n"
    return files


def main():
    files = build()
    if "--check" in sys.argv:
        stale = [n for n, t in files.items()
                 if not (OUT / n).is_file() or (OUT / n).read_bytes() != t.encode()]
        extra = [p.name for p in OUT.glob("*") if p.name not in files]
        if stale or extra:
            sys.exit(f"Stale LUT assets: {', '.join(stale + extra)}. Run tools/gen_luts.py")
        print("LUT assets are up to date")
        return
    OUT.mkdir(parents=True, exist_ok=True)
    for old in OUT.glob("*.cube"):
        old.unlink()
    for name, text in files.items():
        (OUT / name).write_bytes(text.encode())
    print(f"Wrote {len(files)} files to {OUT}")


if __name__ == "__main__":
    main()
