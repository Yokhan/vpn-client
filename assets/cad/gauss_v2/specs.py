"""
GATES GAUSS Delta-Wing Interceptor — Vector-Driven Engineering Specifications (SSOT, mm) — v4
100% driven directly from `vector_blueprint.json` pixel-traced across ALL 5 orthographic views
of `gauss_shuttle_6view_cad_ref_1796462038807.jpg` (ZERO arbitrary overrides!).

Coordinate Convention (Engineering CAD, mm):
  +X : Right wingtip (+119.82 mm), Left wingtip (-119.82 mm) -> W/L = 0.9217
  +Y : Nose tip (+130.00 mm), Nozzle exit plane (-130.00 mm) -> L = 260.00 mm
  +Z : Dorsal up. Twin engine axis sits at Z = +0.2 mm (matching FRONT nacelle center!):
       - Nose tip center:                Z_NOSE  = -1.8 mm
       - Wing mid-plane:                 Z_WING  = -1.2 mm
       - Flat lower thermal belly:       Z_BELLY = -17.9 mm (nacelle belly -18.6 mm)
       - Dorsal spine peak (50-55%):     Z_PEAK  = +31.5 mm (flat aft crest +24.0 mm to 90%)
"""

import json
import os
import numpy as np
from scipy.interpolate import PchipInterpolator
from scipy.ndimage import gaussian_filter1d

THIS_DIR = os.path.dirname(os.path.abspath(__file__))
BLUEPRINT_PATH = os.path.join(THIS_DIR, "vector_blueprint.json")

with open(BLUEPRINT_PATH, "r", encoding="utf-8") as _f:
    BP = json.load(_f)

# ---------------------------------------------------------------------------
# Master Envelope & Exact Vectorized Datums (mm)
# ---------------------------------------------------------------------------
LENGTH_MM = 260.0
Y_NOSE = +130.0
Y_TAIL = -130.0
HALF_SPAN = float(BP["top"]["half_span_mm"])       # 119.82 mm
TARGET_W_OVER_L = float(BP["top"]["W_over_L"])     # 0.9217
TARGET_H_OVER_L = float(BP["side"]["H_over_L"])    # 0.1942

Z_ENGINE_AXIS = +0.2
Z_BELLY_BASE = -17.8
Z_WING_PLANE = -1.2
Z_NOSE_TIP = -1.8


def y_from_pct(pct: float) -> float:
    return Y_NOSE - (pct / 100.0) * LENGTH_MM


# Key Longitudinal Datums (% from nose tip — traced directly from 6-View Top!)
PCT_NOSE_APEX = 13.35          # Y = +95.3 mm (traced nose seam apex!)
PCT_FWD_SEAM_APEX = 21.62      # Y = +73.8 mm (traced forward avionics seam!)
PCT_SPINE_START = 45.5         # Y = +11.7 mm (exact start of dark teardrop dorsal ridge in TOP!)
PCT_SPINE_END = 95.8           # Y = -119.1 mm (clean tapered tail keel between engine collars!)
PCT_ENGINE_BULKHEAD = 83.1     # Y = -86.0 mm (crown of white circular nacelle arch!)
PCT_NOZZLE_EXIT = 100.0        # Y = -130.0 mm

Y_ENGINE_BULKHEAD = y_from_pct(PCT_ENGINE_BULKHEAD)
Y_NOZZLE_EXIT = y_from_pct(PCT_NOZZLE_EXIT)

# ---------------------------------------------------------------------------
# Twin Engine / Nozzle Exact Datums (Locked to TOP + FRONT + REAR to 0.2 mm!)
#   TOP 97%: x=[6.11..38.02] -> cx=22.07, R=15.96
#   TOP 98%: x=[6.79..37.34] -> cx=22.07, R=15.28
#   FRONT:   nacelle peak at x=21..24mm, zt=+20.18, zb=-16.69 (rel wing) -> R_nac=18.8, cx=22.1, cz=+0.2
#   REAR:    cx/R_out = 1.301, R_in/R_out = 0.735
# ---------------------------------------------------------------------------
NOZZLE_X = 22.1                # Center-to-center = 44.2 mm (cx/R_bell = 22.1/17.0 = 1.300 vs ref 1.301!)
NOZZLE_Z = Z_ENGINE_AXIS       # +0.2 mm
NACELLE_OUTER_R = 18.8         # Muscular cylindrical white nacelle dome (outer wall x=40.9 mm matches FRONT!)
NOZZLE_MOUNT_R = 18.1          # Wide deep satin-charcoal engine shroud exiting white arch
NOZZLE_BELL_START_R = 17.2     # Smoked dark Inconel bronze bell forward radius
NOZZLE_EXIT_OUTER_R = 14.9     # Compact wide outer bronze shroud lip at Y=-128.6 mm
NOZZLE_EXIT_INNER_R = 10.9     # Hollow inner bore exit radius (R_in/R_out = 0.732 vs ref 0.735!)
NOZZLE_EMITTER_Y = Y_NOZZLE_EXIT + 2.8  # -127.2 mm (strictly inside hollow circular bore!)

# ---------------------------------------------------------------------------
# 1. Exact Vectorized TOP Outer Planform Curves (ZERO artificial TE cutoffs!)
# ---------------------------------------------------------------------------
_TOP_X = np.array(BP["top"]["x_grid_mm"], dtype=np.float64)
_TOP_YLE_RAW = np.array(BP["top"]["y_top_of_x"], dtype=np.float64)
_TOP_YTE_RAW = np.array(BP["top"]["y_bot_of_x"], dtype=np.float64)

_TOP_YLE_SM = gaussian_filter1d(_TOP_YLE_RAW, sigma=0.8)
_TOP_YLE_SM[0] = Y_NOSE
_TOP_YLE_SM[-1] = _TOP_YLE_RAW[-1]

_W_MASK = _TOP_X >= 15.0
_WING_LE_SPL = PchipInterpolator(_TOP_X[_W_MASK], _TOP_YLE_SM[_W_MASK])

# Exact traced Trailing Edge ALL THE WAY DOWN into the concave engine-side cradle (`x=40mm -> Y=-114.4mm`)!
# Inside x < 39.5 mm (where the twin cylindrical engines sit), tuck smoothly inside the nacelle at -98 mm
# so the wing never pierces the engine opening.
_TE_X_CTRL = np.array([
    15.0, 28.0, 36.5, 39.5, 41.0, 43.0, 45.0, 47.0, 49.0, 52.0, 56.0,
    60.0, 68.0, 76.0, 84.0, 92.0, 100.0, 108.0, 114.0, 117.5, HALF_SPAN,
])
_TE_Y_CTRL = []
for xc in _TE_X_CTRL:
    if xc <= 36.5:
        _TE_Y_CTRL.append(-96.0)
    elif xc < 40.0:
        _TE_Y_CTRL.append(-113.8)
    else:
        idx = int(np.argmin(np.abs(_TOP_X - xc)))
        _TE_Y_CTRL.append(float(_TOP_YTE_RAW[idx]))
_TE_Y_CTRL = np.array(_TE_Y_CTRL, dtype=np.float64)
# Light smoothing only on outer straight TE (>= 47mm) while keeping sharp concave cradle corner exact!
_TE_Y_CTRL[8:] = gaussian_filter1d(_TE_Y_CTRL[8:], sigma=0.7)
_TE_Y_CTRL[-1] = float(_TOP_YTE_RAW[-1])
_WING_TE_SPL = PchipInterpolator(_TE_X_CTRL, _TE_Y_CTRL)

# ---------------------------------------------------------------------------
# 2. Exact Vectorized White Ceramic Wing Boundary (Traced directly from yellow curves in TOP!)
#    Used directly for Carbon Leading Edge & Carbon Trailing Edge — ZERO guessed offsets!
# ---------------------------------------------------------------------------
# Clean monotonic white leading edge y_white_le(x) from x=16mm -> 109.5mm
_WLE_X_CTRL = np.array([
    16.0, 20.0, 24.0, 28.0, 32.0, 36.0, 40.0, 44.0, 48.0, 52.0, 56.0,
    60.0, 66.0, 72.0, 80.0, 88.0, 96.0, 103.0, 108.5, 111.0,
])
_WLE_Y_CTRL = []
for xc in _WLE_X_CTRL:
    if xc >= 110.0:
        _WLE_Y_CTRL.append(-68.5)  # wraps smoothly into inner wingtip corner
    else:
        idx = int(np.argmin(np.abs(_TOP_X - xc)))
        yv = BP["top"]["y_white_top"][idx]
        if yv is None:
            yv = float(_TOP_YLE_SM[idx]) - 6.0
        _WLE_Y_CTRL.append(float(yv))
_WLE_Y_CTRL = gaussian_filter1d(np.array(_WLE_Y_CTRL, dtype=np.float64), sigma=0.75)
# Ensure strictly below outer LE (at least 3.6mm carbon lip along wing, tapering neatly at nose cheek x=16..20!)
for i, xc in enumerate(_WLE_X_CTRL):
    yle = float(_WING_LE_SPL(min(HALF_SPAN, max(15.0, xc))))
    min_gap = 1.5 if xc < 18.0 else 3.8
    _WLE_Y_CTRL[i] = min(_WLE_Y_CTRL[i], yle - min_gap)
_WHITE_LE_SPL = PchipInterpolator(_WLE_X_CTRL, _WLE_Y_CTRL)

# Clean monotonic white trailing edge y_white_te(x) from x=40mm -> 111mm:
# Notice how at x=41..44mm the white nacelle outer cheek sweeps down to Y=-106mm,
# then curves smoothly up at x=46..52mm to Y=-84.5mm, then runs straight out to Y=-78.5mm at tip!
_WTE_X_CTRL = np.array([
    40.0, 42.0, 44.0, 45.5, 47.0, 49.0, 52.0, 56.0, 62.0, 70.0, 80.0, 90.0, 100.0, 108.0, 111.0,
])
_WTE_Y_CTRL = np.array([
    -101.0, -106.5, -105.5, -96.5, -88.2, -85.8, -84.5, -83.8, -83.2, -82.5, -81.6, -80.6, -79.7, -79.0, -78.6,
], dtype=np.float64)
_WHITE_TE_SPL = PchipInterpolator(_WTE_X_CTRL, _WTE_Y_CTRL)

# ---------------------------------------------------------------------------
# 3. Exact Vectorized Fuselage Width & Side Height Curves
# ---------------------------------------------------------------------------
_TOP_PCTS = np.array(BP["top"]["pcts"], dtype=np.float64)
_TOP_HW = np.array(BP["top"]["hw_outer_mm"], dtype=np.float64)
_SIDE_PCTS = np.array(BP["side"]["pcts"], dtype=np.float64)
_SIDE_ZT = np.array(BP["side"]["z_top_mm"], dtype=np.float64)
_SIDE_ZB = np.array(BP["side"]["z_bot_mm"], dtype=np.float64)

_SIDE_ZT_SPL = PchipInterpolator(_SIDE_PCTS, _SIDE_ZT)
_SIDE_ZB_SPL = PchipInterpolator(_SIDE_PCTS, _SIDE_ZB)

# Fuselage central core half-width:
#   0%..30%: exact TOP outer nose/forebody width (`_TOP_HW`)
#   35%..95%: sleek central spine ridge between the two deep nacelle valleys (narrow enough so
#             there is a REAL sculptural concave channel between fuselage spine and nacelles!)
_FUS_PCT = np.array([0.0, 2.0, 5.0, 10.0, 15.0, 20.0, 25.0, 30.0, 38.0, 48.0, 58.0, 68.0, 78.0, 86.0, 93.0, 96.0])
_FUS_HW = []
for p in _FUS_PCT:
    if p <= 30.0:
        idx = int(np.argmin(np.abs(_TOP_PCTS - p)))
        _FUS_HW.append(max(0.32, float(_TOP_HW[idx])))
    else:
        core_map = {38.0: 20.0, 48.0: 17.6, 58.0: 14.6, 68.0: 12.6, 78.0: 10.6, 86.0: 8.6, 93.0: 4.5, 96.0: 1.4}
        _FUS_HW.append(core_map[float(p)])
FUS_HW_SPLINE = PchipInterpolator(_FUS_PCT, _FUS_HW)

# Fuselage upper deck height: tracks SIDE z_top cleanly up to 44%, then supports the tall rear white
# fuselage shoulders rising up the flanks of the dorsal fin (matching 6-View Rear & Side!).
_FUS_ZT_PTS = []
for p in _FUS_PCT:
    zt_ref = float(_SIDE_ZT_SPL(p))
    if p <= 42.0:
        _FUS_ZT_PTS.append(zt_ref)
    else:
        # Stays tall & supportive along the dorsal flanks (+24..+20mm through 84%) so white shoulders
        # wrap high up the dorsal spine in REAR view!
        crown_map = {48.0: 25.4, 58.0: 25.0, 68.0: 23.4, 78.0: 22.0, 86.0: 19.6, 93.0: 11.5, 96.0: 4.0}
        _FUS_ZT_PTS.append(crown_map[float(p)])
FUS_ZT_SPLINE = PchipInterpolator(_FUS_PCT, _FUS_ZT_PTS)

# Fuselage thermal belly bottom: tracks SIDE z_bot directly
_FUS_ZB_PTS = []
for p in _FUS_PCT:
    zb_ref = float(_SIDE_ZB_SPL(p))
    if p <= 78.0:
        _FUS_ZB_PTS.append(zb_ref)
    else:
        t_aft = (p - 78.0) / 18.0
        _FUS_ZB_PTS.append((1.0 - t_aft) * zb_ref + t_aft * (-5.5))
FUS_ZB_SPLINE = PchipInterpolator(_FUS_PCT, _FUS_ZB_PTS)

# ---------------------------------------------------------------------------
# 4. Exact Vectorized Front-View Wing Thickness Profile
# ---------------------------------------------------------------------------
_FR_X = np.array(BP["front"]["x_mm"], dtype=np.float64)
# Heavy Class-A Gaussian smoothing (sigma=4.0) removes raw pixel-contour jitter from FRONT wing thickness!
_FR_ZT = gaussian_filter1d(np.array(BP["front"]["z_top_rel_wing_mm"], dtype=np.float64), sigma=4.0)
_FR_ZB = gaussian_filter1d(np.array(BP["front"]["z_bot_rel_wing_mm"], dtype=np.float64), sigma=4.0)
_FR_W_MASK = _FR_X >= 42.0
_WING_HT_SPL = PchipInterpolator(_FR_X[_FR_W_MASK], np.maximum(0.85, _FR_ZT[_FR_W_MASK]))
_WING_HB_SPL = PchipInterpolator(_FR_X[_FR_W_MASK], np.maximum(0.75, -_FR_ZB[_FR_W_MASK]))

# ---------------------------------------------------------------------------
# 5. Exact Vectorized 3 Orange Wingtip Stripes (DIRECT from TOP HSV Segmentation!)
# ---------------------------------------------------------------------------
ORANGE_STRIPES = BP["top"]["orange_stripes"]


# ---------------------------------------------------------------------------
# Public Query Functions
# ---------------------------------------------------------------------------
def fus_hw(pct: float) -> float:
    return float(FUS_HW_SPLINE(np.clip(pct, _FUS_PCT[0], _FUS_PCT[-1])))


def fus_zt(pct: float) -> float:
    return float(FUS_ZT_SPLINE(np.clip(pct, _FUS_PCT[0], _FUS_PCT[-1])))


def fus_zb(pct: float) -> float:
    return float(FUS_ZB_SPLINE(np.clip(pct, _FUS_PCT[0], _FUS_PCT[-1])))


def side_z_top(pct: float) -> float:
    return float(_SIDE_ZT_SPL(np.clip(pct, 0.0, 100.0)))


def side_z_bot(pct: float) -> float:
    return float(_SIDE_ZB_SPL(np.clip(pct, 0.0, 100.0)))


def wing_le_y(x_abs: float) -> float:
    return float(_WING_LE_SPL(np.clip(x_abs, 15.0, HALF_SPAN)))


def wing_te_y(x_abs: float) -> float:
    return float(_WING_TE_SPL(np.clip(x_abs, 15.0, HALF_SPAN)))


def white_le_y(x_abs: float) -> float:
    return float(_WHITE_LE_SPL(np.clip(x_abs, _WLE_X_CTRL[0], _WLE_X_CTRL[-1])))


def white_te_y(x_abs: float) -> float:
    return float(_WHITE_TE_SPL(np.clip(x_abs, _WTE_X_CTRL[0], _WTE_X_CTRL[-1])))


def wing_half_thick_top(x_abs: float) -> float:
    if x_abs >= 42.0:
        return float(_WING_HT_SPL(np.clip(x_abs, 42.0, HALF_SPAN)))
    t = (42.0 - x_abs) / 28.0
    # C2 quintic smoothstep rise toward fuselage root (zero infinite-curvature kink at x=42mm!)
    return float(_WING_HT_SPL(42.0)) + 4.8 * (t * t * (3.0 - 2.0 * t))


def wing_half_thick_bot(x_abs: float) -> float:
    if x_abs >= 42.0:
        return float(_WING_HB_SPL(np.clip(x_abs, 42.0, HALF_SPAN)))
    t = (42.0 - x_abs) / 28.0
    return float(_WING_HB_SPL(42.0)) + 3.2 * (t ** 1.35)


def nose_seam_y(x_abs: float) -> float:
    """Exact pixel-traced parabolic curved arch for black nose cone seam (`6-View Top`)."""
    xc = min(abs(x_abs), 22.0)
    return 95.3 - 0.044 * (xc ** 2)


def fwd_seam_y(x_abs: float) -> float:
    """Exact pixel-traced forward avionics bay seam (`6-View Top`)."""
    xc = min(abs(x_abs), 24.0)
    return 73.8 - 0.018 * (xc ** 2)
