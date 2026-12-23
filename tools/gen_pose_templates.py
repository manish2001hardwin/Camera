#!/usr/bin/env python3
"""Generate 40 pose templates from limb angles with fixed body proportions.

Every pose uses the same bone lengths, so no template can have one arm longer
than the other. Angles are degrees in the image plane: 0 points down, 90 to the
right of the frame, -90 to the left, 180 up. "left" is the subject's left, which
appears on the RIGHT of the frame. Foreshortened limbs use a length factor.

These are geometric compositions written by an engineer. A photographer has not
reviewed them.

    python3 tools/gen_pose_templates.py           # write assets/pose_templates.json
    python3 tools/gen_pose_templates.py --check   # fail if the file differs
"""
import json
import math
import sys
from pathlib import Path

OUT = Path(__file__).resolve().parent.parent / "assets" / "pose_templates.json"
NAMES = ["nose", "left_shoulder", "right_shoulder", "left_elbow", "right_elbow",
         "left_wrist", "right_wrist", "left_hip", "right_hip", "left_knee",
         "right_knee", "left_ankle", "right_ankle"]
ASPECT = 3 / 4  # frame width / height

# Lengths in units of standing body height.
TORSO, NECK = 0.29, 0.13
SHOULDER_HALF, HIP_HALF = 0.115, 0.075
UPPER_ARM, FOREARM, THIGH, SHIN = 0.165, 0.150, 0.240, 0.235


def step(point, angle, length):
    a = math.radians(angle)
    return (point[0] + math.sin(a) * length, point[1] + math.cos(a) * length)


def figure(lean=0.0, head=0.0, turn=1.0,
           larm=(8, 4), rarm=(-8, -4), lleg=(3, 2), rleg=(-3, -2),
           lfore=(1.0, 1.0), rfore=(1.0, 1.0), lthigh=(1.0, 1.0), rthigh=(1.0, 1.0)):
    """Build a skeleton around a hip centre at the origin."""
    hips = (0.0, 0.0)
    chest = step(hips, 180 - lean, TORSO)
    across = (math.cos(math.radians(lean)), math.sin(math.radians(lean)))

    def side(centre, half, sign):
        return (centre[0] + sign * half * across[0], centre[1] + sign * half * across[1])

    p = {"nose": step(chest, 180 - lean - head, NECK),
         "left_shoulder": side(chest, SHOULDER_HALF * turn, 1),
         "right_shoulder": side(chest, SHOULDER_HALF * turn, -1),
         "left_hip": side(hips, HIP_HALF * turn, 1),
         "right_hip": side(hips, HIP_HALF * turn, -1)}
    for name, arm, fore in (("left", larm, lfore), ("right", rarm, rfore)):
        p[f"{name}_elbow"] = step(p[f"{name}_shoulder"], arm[0], UPPER_ARM * fore[0])
        p[f"{name}_wrist"] = step(p[f"{name}_elbow"], arm[1], FOREARM * fore[1])
    for name, leg, short in (("left", lleg, lthigh), ("right", rleg, rthigh)):
        p[f"{name}_knee"] = step(p[f"{name}_hip"], leg[0], THIGH * short[0])
        p[f"{name}_ankle"] = step(p[f"{name}_knee"], leg[1], SHIN * short[1])
    return p


def place(points, centre_x=0.5, top=0.12, bottom=0.92):
    """Scale uniformly into the frame: head near the top third, feet near the bottom."""
    ys = [p[1] for p in points.values()]
    xs = [p[0] for p in points.values()]
    head_top = min(points["nose"][1] - 0.07, min(ys))
    height = max(ys) - head_top
    scale = (bottom - top) / height
    width = (max(xs) - min(xs)) * scale / ASPECT
    if width > 0.86:
        scale *= 0.86 / width
    low = max(ys)
    # The coach asks for the torso on a third (or centred when the figure is
    # wide), so every outline must already satisfy that.
    torso = sum(points[n][0] for n in ("left_shoulder", "right_shoulder", "left_hip", "right_hip")) / 4
    wide = (max(xs) - min(xs)) * scale / ASPECT > 0.45
    if centre_x == 0.5 and wide:
        target = 0.5
    else:
        target = 1 / 3 if centre_x <= 0.5 else 2 / 3
    left = target + (min(xs) - torso) * scale / ASPECT
    right = target + (max(xs) - torso) * scale / ASPECT
    target += max(0.0, 0.03 - left) - max(0.0, right - 0.97)
    return {n: [round(target + (p[0] - torso) * scale / ASPECT, 4),
                round(bottom - (low - p[1]) * scale, 4)] for n, p in points.items()}


# Seated and leaning legs: thighs come towards the camera, so they foreshorten.
SIT = dict(lleg=(62, 4), rleg=(-62, -4), lthigh=(0.55, 1.0), rthigh=(0.55, 1.0))
SIT_SIDE = dict(lleg=(80, 8), rleg=(68, -6), lthigh=(0.8, 1.0), rthigh=(0.8, 1.0))

# (id, name, coaching cue, scenes, seated, centre_x, figure arguments)
POSES = [
    # Cafe
    ("cafe_cup_two_hands", "Cup in both hands", "Hold the cup at chest height", ["cafe"], True, 0.5,
     dict(larm=(14, -130), rarm=(-14, 130), head=6, **SIT)),
    ("cafe_chin_rest", "Chin on hand", "Rest your chin lightly on one hand", ["cafe"], True, 0.6,
     dict(lean=7, head=10, larm=(10, -165), rarm=(-28, 75), lfore=(0.8, 1.0), **SIT)),
    ("cafe_side_table", "Side by the table", "Sit side on and look back", ["cafe"], True, 0.4,
     dict(lean=4, turn=0.65, head=-8, larm=(35, 88), rarm=(-6, 40), **SIT_SIDE)),
    ("cafe_lean_in", "Lean in", "Forearms forward, shoulders relaxed", ["cafe"], True, 0.5,
     dict(lean=3, head=-6, larm=(28, -78), rarm=(-28, 78), lfore=(0.8, 0.8), rfore=(0.8, 0.8), **SIT)),
    ("cafe_hair_tuck", "Hair tuck", "Touch your hair near the ear", ["cafe"], True, 0.4,
     dict(head=12, larm=(72, -155), rarm=(-18, 55), **SIT)),
    ("cafe_lap_hands", "Hands in lap", "Sit tall with hands together", ["cafe", "indoor"], True, 0.5,
     dict(larm=(12, -52), rarm=(-12, 52), head=4, **SIT)),
    ("cafe_arm_back", "Arm over chair", "Rest one arm along the chair back", ["cafe"], True, 0.6,
     dict(lean=-6, larm=(10, -40), rarm=(-78, -88), head=-7, **SIT)),
    ("cafe_counter_lean", "Counter lean", "Lean one elbow on the counter", ["cafe"], False, 0.4,
     dict(lean=-9, head=5, larm=(48, -62), rarm=(-9, -3), lleg=(-6, -10), rleg=(-8, -4))),
    # Beach
    ("beach_walk", "Barefoot walk", "Take one slow step", ["beach"], False, 0.6,
     dict(larm=(20, 14), rarm=(-18, -8), lleg=(14, 8), rleg=(-12, -26), head=8)),
    ("beach_arms_open", "Arms open", "Open both arms to the sea", ["beach"], False, 0.5,
     dict(larm=(105, 112), rarm=(-105, -112), lleg=(7, 5), rleg=(-7, -5))),
    ("beach_hat_hold", "Hat hold", "One hand on your hat", ["beach"], False, 0.4,
     dict(lean=3, head=8, larm=(108, -160), rarm=(-10, -6), lleg=(2, 0), rleg=(-10, 6))),
    ("beach_hair_both", "Both hands up", "Lift both hands to your hair", ["beach"], False, 0.5,
     dict(larm=(120, -150), rarm=(-120, 150), lleg=(4, -6), rleg=(-4, -2))),
    ("beach_look_back", "Look over shoulder", "Turn away, then look back", ["beach", "street"], False, 0.4,
     dict(turn=0.6, lean=-4, head=20, larm=(10, 2), rarm=(-6, -2), lleg=(8, 3), rleg=(-4, -12))),
    ("beach_sit_sand", "Sit on the sand", "Knees to one side", ["beach"], True, 0.5,
     dict(lean=-12, head=10, larm=(34, 20), rarm=(-12, 46), lleg=(84, -70), rleg=(70, -78),
          lthigh=(0.9, 0.9), rthigh=(0.9, 0.9))),
    ("beach_hip_pop", "Hip pop", "Weight on one leg, hand on hip", ["beach"], False, 0.6,
     dict(lean=-5, larm=(48, -46), rarm=(-14, -8), lleg=(-7, -3), rleg=(-13, 14), head=7)),
    ("beach_reach_sky", "Reach up", "Reach one arm high", ["beach"], False, 0.5,
     dict(larm=(160, 170), rarm=(-35, -48), lean=-4, lleg=(2, 1), rleg=(-9, -3))),
    # Street
    ("street_relaxed", "Relaxed stand", "Arms loose, weight on one side", ["street", "monument"], False, 0.4,
     dict(larm=(9, 3), rarm=(-10, -5), lleg=(2, 0), rleg=(-8, -3), head=4)),
    ("street_hand_hip", "Hand on hip", "Elbow out, chin level", ["street"], False, 0.6,
     dict(larm=(46, -44), rarm=(-9, -4), head=-5)),
    ("street_crossed_step", "Crossed step", "Cross one ankle in front", ["street"], False, 0.4,
     dict(larm=(14, 6), rarm=(-12, -8), lleg=(-12, -12), rleg=(8, 10), head=6)),
    ("street_wall_lean", "Wall lean", "Shoulder to the wall, one foot crossed", ["street"], False, 0.6,
     dict(lean=12, head=-8, larm=(16, -24), rarm=(-6, 30), lleg=(-4, -6), rleg=(10, 16))),
    ("street_arms_crossed", "Arms crossed", "Cross your arms loosely", ["street"], False, 0.5,
     dict(larm=(18, -84), rarm=(-18, 84), lleg=(9, 6), rleg=(-9, -6))),
    ("street_mid_stride", "Mid stride", "Walk past and let the arms swing", ["street"], False, 0.4,
     dict(lean=4, larm=(28, 38), rarm=(-26, -4), lleg=(24, 6), rleg=(-20, -38))),
    ("street_pockets", "Hands in pockets", "Thumbs out of the pockets", ["street"], False, 0.6,
     dict(larm=(24, -18), rarm=(-24, 18), lleg=(6, 4), rleg=(-6, -4), head=-6)),
    ("street_collar", "Collar touch", "One hand to your collar", ["street"], False, 0.5,
     dict(head=9, larm=(20, -148), rarm=(-10, -4), lleg=(1, 0), rleg=(-9, 2))),
    # Monument
    ("monument_small_wave", "Wave", "One hand up, stand to the side", ["monument"], False, 0.3,
     dict(larm=(104, 164), rarm=(-10, -5), lleg=(5, 3), rleg=(-5, -3))),
    ("monument_present", "Present the landmark", "Open one hand towards it", ["monument"], False, 0.3,
     dict(larm=(72, 84), rarm=(-12, -8), head=-9, lleg=(5, 2), rleg=(-6, -3))),
    ("monument_both_up", "Celebrate", "Both arms up in a V", ["monument"], False, 0.5,
     dict(larm=(142, 150), rarm=(-142, -150), lleg=(10, 8), rleg=(-10, -8))),
    ("monument_hands_back", "Hands behind", "Hands behind your back", ["monument"], False, 0.7,
     dict(larm=(34, -34), rarm=(-34, 34), lfore=(1.0, 0.7), rfore=(1.0, 0.7), lleg=(9, 7), rleg=(-9, -7))),
    ("monument_shade_eyes", "Look into the distance", "Shade your eyes and look up", ["monument"], False, 0.3,
     dict(head=14, larm=(98, -128), rarm=(-42, 42), lleg=(4, 1), rleg=(-10, -2))),
    ("monument_step_up", "One foot up", "Put one foot on a step", ["monument"], False, 0.7,
     dict(lean=3, larm=(30, -22), rarm=(-10, -6), lleg=(48, -8), rleg=(-4, -2), lthigh=(0.85, 1.0))),
    ("monument_side_point", "Point across", "Point across the frame", ["monument"], False, 0.7,
     dict(rarm=(-96, -100), larm=(10, 5), head=-12, lleg=(6, 4), rleg=(-7, -4))),
    ("monument_seated_step", "Seated on the steps", "Elbows on knees", ["monument", "street"], True, 0.5,
     dict(lean=2, larm=(34, -40), rarm=(-34, 40), lleg=(70, 2), rleg=(-70, -2),
          lthigh=(0.7, 1.0), rthigh=(0.7, 1.0))),
    # Indoor
    ("indoor_door_frame", "Doorway", "Rest one forearm up the frame", ["indoor"], False, 0.4,
     dict(lean=8, larm=(112, -178), rarm=(-12, -6), lleg=(-8, -8), rleg=(6, 12), head=-6)),
    ("indoor_window_side", "Window side", "Stand side on to the light", ["indoor"], False, 0.6,
     dict(turn=0.55, head=16, larm=(8, -40), rarm=(-4, 26), lleg=(4, 2), rleg=(-5, -10))),
    ("indoor_sofa_relax", "Sofa relax", "Lean back with one arm along the sofa", ["indoor"], True, 0.4,
     dict(lean=-11, larm=(84, 92), rarm=(-20, 40), head=8, **SIT)),
    ("indoor_cross_leg_floor", "Floor, legs crossed", "Sit cross-legged, hands on ankles", ["indoor"], True, 0.5,
     dict(larm=(24, -38), rarm=(-24, 38), lleg=(76, -74), rleg=(-76, 74))),
    ("indoor_hands_clasped", "Hands clasped", "Clasp your hands in front", ["indoor"], False, 0.5,
     dict(larm=(10, -34), rarm=(-10, 34), head=5, lleg=(2, 1), rleg=(-7, -1))),
    ("indoor_shoulder_touch", "Shoulder touch", "One hand to the other shoulder", ["indoor"], False, 0.6,
     dict(head=-10, rarm=(20, 140), larm=(10, -70), lleg=(3, 0), rleg=(-8, 0))),
    ("indoor_chair_forward", "Chair, lean forward", "Elbows on knees, look up", ["indoor"], True, 0.5,
     dict(lean=6, head=-4, larm=(46, -62), rarm=(-46, 62), lfore=(0.85, 1.0), rfore=(0.85, 1.0), **SIT)),
    ("indoor_half_turn", "Half turn", "Turn one shoulder to the camera", ["indoor", "cafe"], False, 0.4,
     dict(turn=0.7, lean=-3, head=11, larm=(36, -52), rarm=(-7, -2), lleg=(6, 2), rleg=(-3, -9))),
]


def build():
    poses = []
    for pose_id, name, cue, scenes, seated, centre_x, shape in POSES:
        landmarks = place(figure(**shape), centre_x, top=0.18 if seated else 0.12)
        poses.append({"id": pose_id, "name": name, "cue": cue, "scenes": scenes,
                      "seated": seated, "reviewed": False,
                      "landmarks": {n: landmarks[n] for n in NAMES}})
    return json.dumps({"version": 2, "poses": poses}, separators=(",", ":")) + "\n"


def validate(text):
    poses = json.loads(text)["poses"]
    assert len(poses) == 40, f"expected 40 poses, got {len(poses)}"
    assert len({p["id"] for p in poses}) == 40, "duplicate ids"
    for scene in ("cafe", "beach", "street", "monument", "indoor"):
        assert sum(scene in p["scenes"] for p in poses) >= 8, f"too few {scene} poses"
    for p in poses:
        for n, (x, y) in p["landmarks"].items():
            assert 0.02 <= x <= 0.98 and 0.02 <= y <= 0.98, f"{p['id']} {n} off frame: {x},{y}"
    for i, a in enumerate(poses):
        for b in poses[i + 1:]:
            far = max(math.dist(a["landmarks"][n], b["landmarks"][n]) for n in NAMES)
            assert far > 0.05, f"{a['id']} and {b['id']} are nearly identical"


def main():
    text = build()
    validate(text)
    if "--check" in sys.argv:
        if not OUT.is_file() or OUT.read_bytes() != text.encode():
            sys.exit("pose_templates.json is stale. Run tools/gen_pose_templates.py")
        print("Pose templates are up to date (40, validated)")
        return
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_bytes(text.encode())
    print(f"Wrote {OUT}")


if __name__ == "__main__":
    main()
