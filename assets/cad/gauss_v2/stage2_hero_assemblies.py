"""
GATES GAUSS Shuttle — Stage 2 (v5): Smooth Stepped Dark-Titanium/Smoked-Pewter CNC Twin Thrusters
Locked 1:1 to 1:1 macro crops of `REF 1 (6-View TOP)`, `REF 2 (6-View HERO)`,
`REF 3 (6-View REAR)`, and `REF 4 (Owner Icon)` — ZERO corrugated orange-copper accordion ribs!
  1. `EngineMountCollar` (`Mat_DarkGunmetalMount`, Y = -82.5 .. -108.4 mm):
       Smooth, sleek, slightly-convex matte satin dark-graphite barrel (`R = 18.1 -> 17.55 mm`)
       with ONE ultra-fine hairline precision seam near the front (NO thick bright stripes!).
  2. `EngineInconelBell` (`Mat_InconelBronze`, Y = -108.2 .. -127.4 mm):
       EXACT 2-STEP SMOOTH MACHINED CONVERGING OUTER NOZZLE from `REF 1 / REF 2 / REF 4`:
         - Forward smooth conical band (`Y = -108.2 .. -118.4 mm`, `R = 17.45 -> 16.55 mm`)
         - Clean crisp machined step (`0.35 mm` radial recess + precision chamfer)
         - Aft smooth conical outer lip band (`Y = -118.4 .. -127.4 mm`, `R = 16.20 -> 14.90 mm`)
           terminating in a thick, smooth, rounded bevelled outer rim — 100% SMOOTH, ZERO ACCORDION GROOVES!
       Material: restrained dark smoked pewter-titanium with subtle warm heat-tempered sheen (NOT bright copper!).
  3. `EngineInnerExhaust` (`Mat_DarkTitaniumBand`, Y = -114.0 .. -130.0 mm):
       Smooth thick concentric dark-titanium inner exhaust ring (`R_out = 12.85 mm`, `R_in = 10.90 mm`)
       protruding cleanly `2.6 mm` aft of outer bevel (`REF 2 & REF 3` concentric stepped nozzle!).
  4. `EngineInnerCavity` (`Mat_NozzleInnerCavity`):
       Deep matte-black hollow combustion throat + 3 recessed concentric turbine rings + 6 stator struts + hub.
"""

import json
import math
import os
import sys
from build123d import (
    Align, Axis, Box, Compound, Face, Location, Solid, Vector, Wire,
    revolve,
)

THIS_DIR = os.path.dirname(os.path.abspath(__file__))
if THIS_DIR not in sys.path:
    sys.path.insert(0, THIS_DIR)

import specs
import stage1_primary_form as s1

CKPT_DIR = os.path.join(THIS_DIR, "checkpoints")
os.makedirs(CKPT_DIR, exist_ok=True)


def _revolve_profile_y(prof_yr, side: float) -> Solid:
    """Revolves closed (y_mm, r_mm) profile around engine axis with verified OUTWARD OCCT normals."""
    pts = [Vector(y, r, 0.0) for (y, r) in prof_yr]
    area2 = sum(pts[i].X * pts[(i + 1) % len(pts)].Y - pts[(i + 1) % len(pts)].X * pts[i].Y for i in range(len(pts)))
    if area2 > 0.0:
        pts.reverse()
    w = Wire.make_polygon(pts + [pts[0]])
    rev = revolve(Face(w), axis=Axis.X, revolution_arc=360.0)
    rev = rev.rotate(Axis.Z, 90.0).moved(Location((side * specs.NOZZLE_X, 0.0, specs.NOZZLE_Z)))
    assert rev.is_valid and rev.volume > 0, "Engine revolve solid invalid!"
    return rev


def build_engine_mount_collar(side: float) -> Solid:
    """
    Part 1: Sleek smooth matte dark-graphite forward shroud (`Y = -82.5 .. -108.4 mm`, `R = 18.10 -> 17.55 mm`),
    matching the smooth uninterrupted matte-black upper cylinder in `REF 1`, `REF 2`, and `REF 4`!
    """
    y0 = -82.5
    y1 = -108.4
    r0 = specs.NOZZLE_MOUNT_R   # 18.10 mm
    r1 = 17.55
    rin = 13.8

    # Smooth subtle barrel taper with ONE razor-fine precision hairline seam near mount
    prof = [
        (y1,         rin),
        (y1,         r1 - 0.25),
        (y1 + 0.35,  r1),
        (y1 + 12.0,  r1 + 0.32),
        (y0 - 6.8,   r0 - 0.05),
        (y0 - 6.65,  r0 - 0.16),  # single hairline CNC seam
        (y0 - 6.40,  r0 - 0.16),
        (y0 - 6.25,  r0 - 0.02),
        (y0 - 0.50,  r0),
        (y0,         r0 - 0.35),
        (y0,         rin),
    ]
    return _revolve_profile_y(prof, side)


def build_engine_inconel_bell(side: float) -> Solid:
    """
    Part 2: EXACT 2-STEP SMOOTH MACHINED CONVERGING OUTER NOZZLE (`Y = -108.2 .. -127.4 mm`)!
    ZERO corrugated accordion ribs — just 2 clean, sleek, smooth-turned aerospace titanium bands
    separated by a crisp architectural CNC step and ending in a thick rounded bevelled lip (`REF 1/2/3/4`)!
    """
    y_start = -108.2
    y_step = -118.2
    y_rim = -127.4
    r_start = 17.40
    r_mid_a = 16.58
    r_mid_b = 16.22             # crisp 0.36mm precision machined radial step!
    r_rim_out = specs.NOZZLE_EXIT_OUTER_R   # 14.90 mm
    r_rim_in = 13.05

    prof = [
        (y_start,        r_rim_in),
        (y_start,        r_start - 0.20),
        (y_start - 0.35, r_start),
        # Band 1: 100% smooth conical smoked-titanium cylinder
        (y_step + 0.45,  r_mid_a),
        (y_step + 0.15,  r_mid_a - 0.12),
        (y_step,         r_mid_b + 0.08),
        (y_step - 0.35,  r_mid_b),
        # Band 2: 100% smooth stepped outer converging nozzle ring
        (y_rim + 4.4,    r_rim_out + 0.65),
        (y_rim + 4.2,    r_rim_out + 0.52),  # subtle hairline expansion line (0.13mm)
        (y_rim + 4.0,    r_rim_out + 0.52),
        (y_rim + 3.8,    r_rim_out + 0.58),
        # Smooth thick rounded toroidal outer bezel rim
        (y_rim + 1.35,   r_rim_out + 0.05),
        (y_rim + 0.72,   r_rim_out),
        (y_rim + 0.28,   r_rim_out - 0.28),
        (y_rim,          r_rim_out - 0.72),
        (y_rim,          r_rim_in + 0.40),
        (y_rim + 0.38,   r_rim_in),
        (y_start,        r_rim_in),
    ]
    return _revolve_profile_y(prof, side)


def build_engine_inner_exhaust(side: float) -> Solid:
    """
    Part 3: Thick smooth concentric dark-titanium inner exhaust ring (`Y = -114.0 .. -130.0 mm`)
    matching the crisp recessed inner nozzle ring seen in `REF 2 (HERO)` & `REF 3 (REAR)`!
    """
    y_root = -114.0
    y_exit = specs.Y_NOZZLE_EXIT            # -130.00 mm (protrudes crisp 2.6mm aft of outer bevel!)
    r_outer_back = 12.90
    r_mid = 12.60
    r_exit_out = 12.50
    r_exit_in = specs.NOZZLE_EXIT_INNER_R   # 10.90 mm
    r_in_back = 9.00

    prof = [
        (y_root,        r_in_back),
        (y_root,        r_outer_back),
        (y_exit + 4.0,  r_mid),
        (y_exit + 1.1,  r_exit_out),
        (y_exit + 0.38, r_exit_out - 0.14),
        (y_exit,        r_exit_out - 0.52),
        (y_exit,        r_exit_in + 0.45),
        (y_exit + 0.45, r_exit_in),
        (y_exit + 7.5,  r_exit_in - 0.45),
        (y_root,        r_in_back),
    ]
    return _revolve_profile_y(prof, side)


def build_engine_inner_cavity(side: float) -> Solid:
    """Part 4: Deep hollow combustion throat liner + 3 smooth recessed concentric rings + 6 stator struts + hub."""
    y_back = -84.0
    y_throat = -112.0
    y_liner_end = specs.Y_NOZZLE_EXIT + 2.4   # -127.6 mm
    rin = specs.NOZZLE_EXIT_INNER_R           # 10.90 mm

    liner_prof = [
        (y_back, 0.4),
        (y_back, 13.2),
        (y_throat, 8.85),
        (y_liner_end, rin - 0.25),
        (y_liner_end, rin - 0.85),
        (y_liner_end + 3.0, rin - 1.50),
        (y_liner_end + 4.4, rin - 1.50),
        (y_liner_end + 5.0, rin - 2.15),
        (y_liner_end + 6.6, rin - 2.15),
        (y_liner_end + 9.4, rin - 2.75),
        (y_liner_end + 10.0, rin - 3.45),
        (y_liner_end + 11.8, rin - 3.45),
        (y_throat + 1.8, 5.80),
        (y_throat + 4.5, 4.10),
        (y_throat + 4.5, 2.70),
        (y_throat - 2.2, 1.60),
        (y_throat - 3.8, 0.4),
    ]
    liner = _revolve_profile_y(liner_prof, side)

    struts = []
    y_strut = y_throat + 1.5
    for k in range(6):
        ang = 2.0 * math.pi * k / 6.0
        st = Box(0.95, 3.6, 7.2, align=(Align.CENTER, Align.CENTER, Align.MIN))
        st = st.rotate(Axis.Y, math.degrees(ang))
        st = st.moved(Location((side * specs.NOZZLE_X, y_strut, specs.NOZZLE_Z)))
        struts.append(st)
    cavity = liner + Compound(children=struts)
    assert cavity.is_valid and cavity.volume > 0
    return cavity


def build_stage2_engines():
    parts = {
        "EngineMountCollar_L": build_engine_mount_collar(-1.0),
        "EngineMountCollar_R": build_engine_mount_collar(+1.0),
        "EngineInconelBell_L": build_engine_inconel_bell(-1.0),
        "EngineInconelBell_R": build_engine_inconel_bell(+1.0),
        "EngineInnerExhaust_L": build_engine_inner_exhaust(-1.0),
        "EngineInnerExhaust_R": build_engine_inner_exhaust(+1.0),
        "EngineInnerCavity_L": build_engine_inner_cavity(-1.0),
        "EngineInnerCavity_R": build_engine_inner_cavity(+1.0),
    }

    for name, shp in parts.items():
        assert shp.is_valid and shp.volume > 0.0, f"Stage2 v5 invalid solid: {name}"

    bb_l = parts["EngineInnerExhaust_L"].bounding_box()
    bb_r = parts["EngineInnerExhaust_R"].bounding_box()
    assert abs(bb_l.min.Y - specs.Y_NOZZLE_EXIT) < 0.05
    assert abs(bb_r.min.Y - specs.Y_NOZZLE_EXIT) < 0.05
    assert abs(bb_l.min.X + bb_r.max.X) < 0.05

    anchors = {
        "NozzleEmitter_L": {
            "pos_mm": [-specs.NOZZLE_X, specs.NOZZLE_EMITTER_Y, specs.NOZZLE_Z],
            "pos_m": [-specs.NOZZLE_X * 0.001, specs.NOZZLE_EMITTER_Y * 0.001, specs.NOZZLE_Z * 0.001],
            "exhaust_dir": [0.0, -1.0, 0.0],
            "inner_bore_radius_mm": specs.NOZZLE_EXIT_INNER_R,
            "outer_lip_radius_mm": specs.NOZZLE_EXIT_OUTER_R,
        },
        "NozzleEmitter_R": {
            "pos_mm": [+specs.NOZZLE_X, specs.NOZZLE_EMITTER_Y, specs.NOZZLE_Z],
            "pos_m": [+specs.NOZZLE_X * 0.001, specs.NOZZLE_EMITTER_Y * 0.001, specs.NOZZLE_Z * 0.001],
            "exhaust_dir": [0.0, -1.0, 0.0],
            "inner_bore_radius_mm": specs.NOZZLE_EXIT_INNER_R,
            "outer_lip_radius_mm": specs.NOZZLE_EXIT_OUTER_R,
        },
    }
    return parts, anchors


def main():
    s1_parts = s1.build_stage1()
    eng_parts, anchors = build_stage2_engines()
    stage2_assembly = {
        "Stage1_PrimaryAirframe": s1_parts["Stage1_PrimaryAirframe"],
        "Stage1_DorsalSpine": s1_parts["Stage1_DorsalSpine"],
    }
    stage2_assembly.update(eng_parts)
    with open(os.path.join(CKPT_DIR, "stage2_anchors.json"), "w", encoding="utf-8", newline="\n") as f:
        json.dump(anchors, f, indent=2)
    glb_path = os.path.join(CKPT_DIR, "stage2_hero_assemblies.glb")
    tris = s1.export_clay_glb(stage2_assembly, glb_path)
    print(f"STAGE2_SAVED_GLB={glb_path} tris={tris}", flush=True)


if __name__ == "__main__":
    main()
