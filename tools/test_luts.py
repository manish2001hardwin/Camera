#!/usr/bin/env python3
"""Numeric guard rails for the looks, including skin patches.

This checks that skin keeps a believable hue and brightness. It does not judge
whether a look is beautiful; that needs eyes on real photographs.
"""
import colorsys
import sys

from gen_luts import LOOKS, grade, luma

# Approximate sRGB skin patches from very light to very deep.
SKIN = [(244, 208, 186), (232, 185, 148), (209, 154, 114), (176, 122, 86),
        (141, 92, 64), (105, 67, 47), (72, 46, 34), (52, 34, 27)]


def hue(c):
    return colorsys.rgb_to_hsv(*c)[0] * 360


def check(look_id, look):
    errors = []
    greys = [grade((i / 64,) * 3, look) for i in range(65)]
    values = [luma(g) for g in greys]
    if any(b < a - 1e-6 for a, b in zip(values, values[1:])):
        errors.append("grey ramp is not monotonic")
    if values[0] > 0.04 or values[-1] < 0.94:
        errors.append(f"black/white moved too far: {values[0]:.3f} {values[-1]:.3f}")
    if look.get("mono"):
        out = [luma(grade(tuple(v / 255 for v in p), look)) for p in SKIN]
        if any(b >= a for a, b in zip(out, out[1:])):
            errors.append("skin tones lose their order")
        return errors
    if max(max(g) - min(g) for g in greys) > 0.075:
        errors.append("grey cast is too strong")
    for patch in SKIN:
        src = tuple(v / 255 for v in patch)
        out = grade(src, look)
        shift = (hue(out) - hue(src) + 180) % 360 - 180
        if abs(shift) > 7:
            errors.append(f"skin {patch}: hue moved {shift:+.1f} degrees")
        if abs(luma(out) - luma(src)) > 0.07:
            errors.append(f"skin {patch}: brightness moved {luma(out) - luma(src):+.3f}")
        if not out[0] > out[1] > out[2]:
            errors.append(f"skin {patch}: channel order broke {out}")
    return errors


def main():
    failed = False
    for look_id, _, look in LOOKS:
        errors = check(look_id, look)
        print(f"{'FAIL' if errors else 'ok  '} {look_id}")
        for e in errors:
            print("     " + e)
        failed |= bool(errors)
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
