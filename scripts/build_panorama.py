# ABOUTME: Builds the Panorama room: the Multiplex's screen and seats in a refined dark hall with screens on its side walls.
# ABOUTME: Reuses build_theater.py's geometry helpers, materials and bake: the screen's light is baked into texture atlases.
"""
    blender --background --factory-startup --python scripts/build_panorama.py -- \
        [--variant lit|movie] [--atlas-scale 0.5] [--bake-samples 256] [--verify OUT_DIR]

Writes assets/cinema_panorama.glb (--variant lit: the coloured, bright hall shown in menus and on pauses) or
assets/cinema_panorama_movie.glb (--variant movie, the default: the dark hall shown while a film plays) and copies it
to the app's assets.

Same conventions as scripts/build_theater.py: the screen wall is at Y=0, the room extends +Y to 30 m,
X is sideways, Z up, the ceiling is at 10 m, and the seat rows are the Multiplex's, so that the
app's seat distances stay valid.

The app draws the model unlit, so the room's light is baked: the screen, the side screens, the step
lights and the exit signs light the walls, seats, carpet and ceiling in Cycles and the result is saved in
four atlases (Floor, Seats, Walls, Ceiling). What stays live:

  * "Panel_P" (the model's +x wall) and "Panel_M": each is one strip of PANELS pictures side by side,
    painted by the app with the film's edge colours (PanelWall.kt: PANORAMA must agree);
  * "Seat_Rim": the lit edge of each headrest, set by the app to the film's colour;
  * "Glow_*": washes the app paints on the walls, the ceiling and the stage (additive).
"""

import importlib
import math
import os
import shutil
import sys
import time

import bpy
from mathutils import Vector

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, SCRIPT_DIR)
bt = importlib.import_module("build_theater")
Geo = bt.Geo

ASSET_DIR = bt.ASSET_DIR
FLAT_DIR = os.path.join(ASSET_DIR, "panorama")
bt.ATLAS_DIR = os.path.join(ASSET_DIR, "panorama_v2")
# bt.GLB_OUTPUT and bt.APP_GLB are set by apply_variant()

HALF_W = 8.5
DEPTH = 30.0
CEIL = 10.0
ROW0_Y, PITCH, RISE, NROWS = bt.ROW0_Y, bt.PITCH, bt.RISE, bt.NROWS      # the Multiplex's rows
SEAT_PITCH_X, SEATS_PER_ROW = bt.SEAT_PITCH_X, bt.SEATS_PER_ROW
TREAD0 = bt.TREAD0
BLOCK_HALF = SEAT_PITCH_X * SEATS_PER_ROW / 2           # half the width of the block of seats

# PanelWall.PANORAMA
PANELS = 7
# The first screen starts after the curved screen wall has met the side walls (it reaches them 1.8 m out: see sag())
PANEL_FIRST_Y, PANEL_PITCH, PANEL_W = 5.0, 3.4, 2.3
PANEL_Z0, PANEL_Z1 = 2.2, 7.2
PANEL_X = HALF_W - 0.1           # the screens' surface; the pillars stand in front of it
PILLAR_D = 0.4                   # how far the pillars stand out of the wall

# The screen wall is the Multiplex's cylinder (radius 21 m, concave toward the audience; the app's curved screen is the same one):
# it follows the curve all the way to the side walls, which therefore start where it meets them
sag = bt.sag
WALL_Y = sag(HALF_W)                      # where the curved wall meets the side walls
PILLAR_Y = sag(HALF_W - PILLAR_D)         # ... and the pilasters (0.4 m in from the wall)
DOOR_DY = 1.65                            # the exit door of each side wall moves back by this, to the first stretch's middle
SCREEN_HALF_W, SCREEN_Z0, SCREEN_Z1 = 7.0, 1.0, 6.86

log = bt.log
REG = {}          # live materials (those the app finds by name) -> Blender material


def panel_span(k):
    centre = PANEL_FIRST_Y + PANEL_PITCH * k
    return centre - PANEL_W / 2, centre + PANEL_W / 2


# ── Materials ──────────────────────────────────────────────────────

def make_image(name, rgb):
    os.makedirs(FLAT_DIR, exist_ok=True)
    img = bpy.data.images.new(name, 4, 4, alpha=False)
    img.colorspace_settings.name = "Non-Color"      # the bytes stay as written
    img.pixels = ([c / 255.0 for c in rgb] + [1.0]) * 16
    img.filepath_raw = os.path.join(FLAT_DIR, f"{name}.png")
    img.file_format = "PNG"
    img.save()
    return img


def image_material(name, img):
    mat = bpy.data.materials.new(name)
    mat.use_nodes = True
    nt = mat.node_tree
    bsdf = nt.nodes["Principled BSDF"]
    bsdf.inputs["Roughness"].default_value = 1.0
    tex = nt.nodes.new("ShaderNodeTexImage")
    tex.image = img
    nt.links.new(tex.outputs["Color"], bsdf.inputs["Base Color"])
    return mat


def mat_grille(name, dark, light, scale):
    """A perforated speaker cloth: a fine two-tone checker in world metres."""
    mat, nt, bsdf = bt._new_mat(name)
    mp = bt._object_coords(nt, (scale, scale, scale))
    chk = nt.nodes.new("ShaderNodeTexChecker")
    chk.inputs["Color1"].default_value = (*dark, 1.0)
    chk.inputs["Color2"].default_value = (*light, 1.0)
    chk.inputs["Scale"].default_value = 1.0
    nt.links.new(mp.outputs["Vector"], chk.inputs["Vector"])
    nt.links.new(chk.outputs["Color"], bsdf.inputs["Base Color"])
    return mat


def satin(mat, roughness, specular):
    b = mat.node_tree.nodes["Principled BSDF"]
    b.inputs["Roughness"].default_value = roughness
    if "Specular IOR Level" in b.inputs:
        b.inputs["Specular IOR Level"].default_value = specular
    return mat


LEVEL = 0.45        # how much of the hall's light is kept: the same brightness as level 3 of the Multiplex
BRIGHT = 2.3        # the hall is dark, but its surfaces must still show their material

# Two versions of the hall, like the Multiplex's: the lit one is shown between films (menus, pauses), the "movie" one,
# dark and blue, while a film plays. "movie" reproduces cinema_panorama_movie.glb exactly.
VARIANT = "movie"
VARIANT_FILES = {"movie": "cinema_panorama_movie.glb", "lit": "cinema_panorama.glb"}
LIT_LEVEL, LIT_BRIGHT = 1.0, 5.0
LIT_POWER = 0.63        # what multiplies the power of every light of the lit hall


def pick(movie, lit):
    """A value that differs between the two versions."""
    return lit if VARIANT == "lit" else movie


def apply_variant(name):
    global VARIANT, LEVEL, BRIGHT
    VARIANT = name
    if name == "lit":
        LEVEL, BRIGHT = LIT_LEVEL, LIT_BRIGHT
    bt.GLB_OUTPUT = os.path.join(ASSET_DIR, VARIANT_FILES[name])
    bt.APP_GLB = os.path.normpath(os.path.join(SCRIPT_DIR, "..", "app", "src", "main", "assets", VARIANT_FILES[name]))


def B(rgb):
    return tuple(min(1.0, v * BRIGHT) for v in rgb)


def emit(name, colour, strength):
    return bt.mat_emit(name, colour, strength * LEVEL)


def build_materials():
    m = {}
    # The lit hall has colour of its own: a plum carpet, teal walls, wine-red seats; the lights add to it
    m["carpet"] = bt.mat_fabric("Carpet", "texture_floor_carpet.png", 1.1,
                                B(pick((0.004, 0.005, 0.012), (0.012, 0.004, 0.020))),
                                B(pick((0.026, 0.032, 0.062), (0.040, 0.014, 0.060))))
    m["runner"] = bt.mat_flat("Runner", B(pick((0.012, 0.014, 0.030), (0.030, 0.012, 0.040))))
    m["riser"] = bt.mat_noise("Riser", B((0.008, 0.006, 0.006)), B((0.024, 0.018, 0.016)), 3.0, stretch=(14.0, 14.0, 0.9))
    m["wall_fabric"] = bt.mat_fabric("WallFabric", "texture_wall_fabric.png", 0.55,
                                     B(pick((0.006, 0.007, 0.013), (0.006, 0.018, 0.026))),
                                     B(pick((0.034, 0.040, 0.066), (0.020, 0.062, 0.082))))
    m["pilaster"] = bt.mat_fabric("Pilaster", "texture_wall_fabric.png", 0.4,
                                  B(pick((0.010, 0.010, 0.014), (0.012, 0.016, 0.026))),
                                  B(pick((0.045, 0.047, 0.060), (0.040, 0.052, 0.080))))
    m["wood"] = bt.mat_noise("Ebony", B((0.010, 0.007, 0.005)), B((0.050, 0.030, 0.020)), 3.0, stretch=(14.0, 14.0, 0.9))
    m["wood_floor"] = satin(bt.mat_noise("StageWood", B((0.012, 0.008, 0.007)), B((0.04, 0.026, 0.018)), 3.0,
                                         stretch=(1.2, 14.0, 14.0)), 0.30, 0.45)
    m["steel"] = satin(bt.mat_flat("Steel", (0.34, 0.35, 0.38)), 0.35, 0.6)
    m["black"] = bt.mat_flat("BlackMasking", (0.004, 0.004, 0.005))
    m["front_wall"] = satin(bt.mat_flat("FrontWall", B((0.012, 0.012, 0.016))), 0.35, 0.5)
    m["seat_velvet"] = satin(bt.mat_noise("SeatLeather", B(pick((0.010, 0.012, 0.028), (0.026, 0.006, 0.012))),
                                          B(pick((0.034, 0.040, 0.078), (0.060, 0.012, 0.028))), 70.0), 0.45, 0.5)
    m["seat_shell"] = bt.mat_flat("SeatShell", B((0.030, 0.030, 0.042)))
    m["seat_arm"] = bt.mat_flat("SeatArm", B((0.018, 0.018, 0.024)))
    m["seat_hole"] = bt.mat_flat("SeatCupHole", (0.003, 0.003, 0.003))
    m["ceiling"] = bt.mat_noise("Ceiling", B((0.012, 0.012, 0.018)), B((0.024, 0.024, 0.034)), 40.0)
    m["beam"] = bt.mat_noise("CeilingBeam", B((0.012, 0.009, 0.007)), B((0.040, 0.028, 0.020)), 3.0, stretch=(1.0, 14.0, 14.0))
    m["can"] = bt.mat_flat("DownlightCan", (0.10, 0.10, 0.12))
    m["speaker"] = bt.mat_flat("Speaker", B((0.012, 0.012, 0.014)))
    m["speaker_grille"] = mat_grille("SpeakerGrille", B((0.010, 0.010, 0.012)), B((0.045, 0.046, 0.054)), 90.0)
    m["door_metal"] = satin(bt.mat_flat("DoorMetal", B((0.06, 0.065, 0.08))), 0.4, 0.5)
    # What gives off light in the room: dim, because the house lights are down
    m["led_step"] = emit("StepLed", pick((0.45, 0.70, 1.0), (0.10, 0.85, 1.0)), pick(1.6, 5.0))
    m["led_cove"] = emit("CoveLed", (0.45, 0.65, 1.0), 0.30)
    m["downlight"] = emit("Downlight", pick((0.85, 0.9, 1.0), (1.0, 0.85, 0.65)), pick(0.10, 6.0))
    m["exit_green"] = emit("ExitGreen", (0.05, 0.75, 0.25), 0.8)
    m["exit_white"] = emit("ExitWhite", (0.9, 0.95, 1.0), 0.5)
    m["booth_glass"] = emit("BoothGlass", pick((0.20, 0.32, 0.70), (0.55, 0.20, 0.90)), pick(0.18, 1.5))
    m["rim_led"] = emit("StageLip", pick((0.45, 0.70, 1.0), (1.0, 0.15, 0.70)), pick(0.5, 5.0))
    # Live material: set by the app (not baked)
    m["seat_rim"] = REG["Seat_Rim"]
    return m


# ── Small shapes ───────────────────────────────────────────────────

def bevel_box(g, mn, mx, r, mat, seg=2):
    g.inst(bt.rbox_proto(mn, mx, r, seg, mat), (0, 0, 0))


def disc(g, centre, radius, axis_sign, mat, seg=16, z_scale=1.0):
    """A flat disc facing the room from a side wall (normal along -axis_sign x)."""
    cx, cy, cz = centre
    pts = [(cx, cy + radius * math.cos(2 * math.pi * i / seg), cz + radius * z_scale * math.sin(2 * math.pi * i / seg))
           for i in range(seg)]
    g.poly(pts, mat, (-axis_sign, 0, 0))


def tread_y(k):
    return TREAD0 + PITCH * k


# ── Floor group ────────────────────────────────────────────────────

AISLE_X0 = BLOCK_HALF + 0.16                       # the aisle between the block of seats and the pillars
AISLE_X1 = HALF_W - PILLAR_D


def build_floor():
    g = Geo("Panorama_Floor")
    g.poly([(-HALF_W, 0, 0), (HALF_W, 0, 0), (HALF_W, tread_y(1), 0), (-HALF_W, tread_y(1), 0)], "carpet", (0, 0, 1))
    for k in range(1, NROWS + 1):
        y0 = tread_y(k)
        y1 = bt.DEPTH if k == NROWS else tread_y(k + 1)
        h0, h1 = (k - 1) * RISE, k * RISE
        g.poly([(-HALF_W, y0, h1), (HALF_W, y0, h1), (HALF_W, y1, h1), (-HALF_W, y1, h1)], "carpet", (0, 0, 1))
        g.poly([(-HALF_W, y0, h0), (HALF_W, y0, h0), (HALF_W, y0, h1), (-HALF_W, y0, h1)], "riser", (0, -1, 0))
        for s in (-1, 1):
            xa, xb = sorted((s * AISLE_X0, s * AISLE_X1))
            # A runner down each aisle, and a lit strip under every nose
            g.box((xa + 0.28, y0 + 0.02, h1), (xb - 0.28, y1 - 0.02, h1 + 0.008), "runner", faces="Z")
            g.box((xa + 0.05, y0 - 0.012, h1 - 0.055), (xb - 0.05, y0, h1 - 0.02), "led_step", faces="y")
    # Stage under the screen: lacquered, with a lit lip and a steel nosing
    # (a crescent, 1.25 m deep all along the curved wall)
    g.curved_box(-HALF_W, HALF_W, 0.0, 0.6, 0.0, 1.25, "wood_floor", faces="YZ")
    g.curved_box(-HALF_W, HALF_W, 0.45, 0.54, 1.25, 1.262, "rim_led", faces="Y")
    g.curved_box(-HALF_W, HALF_W, 0.54, 0.6, 1.25, 1.29, "steel", faces="YZ")
    # Rear wall's low partition behind the last row, capped with steel
    g.box((-6.7, bt.TOP_Y + 0.02, bt.TOP_H), (6.7, bt.TOP_Y + 0.14, bt.TOP_H + 0.9), "wood", faces="xXyYZ")
    g.box((-6.72, bt.TOP_Y, bt.TOP_H + 0.9), (6.72, bt.TOP_Y + 0.16, bt.TOP_H + 0.94), "steel")
    return g


# ── Walls group ────────────────────────────────────────────────────

def build_walls():
    g = Geo("Panorama_Walls")
    # The screen wall: a plain curved wall that the picture sits on, with no frame round it
    g.curved_wall(-HALF_W, HALF_W, 0.0, CEIL, 0.0, "front_wall")
    # Fins over the screen: slim ebony slats standing 3 to 13 cm out of the wall, evenly spaced between the pilasters, with the
    # wall's glow (Glow_Screen, 2 cm off the wall) shining between them
    n_fins = 44
    for i in range(n_fins):
        xc = -8.0 + (i + 0.5) * 16.0 / n_fins
        g.box((xc - 0.05, sag(xc) + 0.03, FIN_Z0), (xc + 0.05, sag(xc) + 0.13, FIN_Z1), "wood", faces="xXYzZ")
    # The back wall: fabric, wooden slats, the projection booth, two doors
    g.poly([(-HALF_W, DEPTH, 0), (HALF_W, DEPTH, 0), (HALF_W, DEPTH, CEIL), (-HALF_W, DEPTH, CEIL)], "wall_fabric", (0, -1, 0))
    n = 34
    for i in range(n):
        xc = -HALF_W + (i + 0.5) * (2 * HALF_W) / n
        g.box((xc - 0.07, DEPTH - 0.07, 0.0), (xc + 0.07, DEPTH, CEIL), "wood", faces="xXyz")
    for xc in (-2.6, 0.0, 2.6):
        bevel_box(g, (xc - 0.62, DEPTH - 0.20, 7.4), (xc + 0.62, DEPTH - 0.07, 8.8), 0.02, "steel", seg=1)
        g.poly([(xc - 0.52, DEPTH - 0.205, 7.5), (xc + 0.52, DEPTH - 0.205, 7.5), (xc + 0.52, DEPTH - 0.205, 8.7),
                (xc - 0.52, DEPTH - 0.205, 8.7)], "booth_glass", (0, -1, 0))
    for xc in (-7.2, 7.2):
        bevel_box(g, (xc - 0.68, DEPTH - 0.16, 0.0), (xc + 0.68, DEPTH - 0.07, 4.5), 0.02, "steel", seg=1)
        g.box((xc - 0.6, DEPTH - 0.175, 0.0), (xc + 0.6, DEPTH - 0.16, 4.42), "door_metal", faces="y")
        g.box((xc - 0.5, DEPTH - 0.195, 2.1), (xc + 0.5, DEPTH - 0.175, 2.18), "steel", faces="yzZxX")   # push bar
        g.box((xc - 0.40, DEPTH - 0.18, 4.68), (xc + 0.40, DEPTH - 0.165, 4.92), "exit_white", faces="y")
        g.box((xc - 0.34, DEPTH - 0.19, 4.72), (xc + 0.34, DEPTH - 0.18, 4.88), "exit_green", faces="y")
    for s in (-1, 1):
        side_wall(g, s)
    return g


def side_wall(g, s):
    room = -s
    roomf = "x" if s > 0 else "X"
    x_out, x_in = s * HALF_W, s * (HALF_W - PILLAR_D)
    lo, hi = min(x_out, x_in), max(x_out, x_in)
    g.poly([(x_out, WALL_Y, 0), (x_out, DEPTH, 0), (x_out, DEPTH, CEIL), (x_out, WALL_Y, CEIL)], "wall_fabric", (room, 0, 0))
    edges = [PILLAR_Y]
    for k in range(PANELS):
        a, b = panel_span(k)
        g.box((lo, edges[-1], 0.0), (hi, a, CEIL), "pilaster", faces=roomf + "yY")
        edges.append(b)
        g.box((lo, a, PANEL_Z1), (hi, b, CEIL), "pilaster", faces=roomf + "yYz")
        g.box((lo, a, 0.0), (hi, b, PANEL_Z0), "pilaster", faces=roomf + "yYZ")
        # A steel frame round each opening, standing a little proud of the pillars
        e, t = 0.014, 0.05
        xa, xb = sorted((x_in, x_in + room * e))
        g.box((xa, a - t, PANEL_Z1), (xb, b + t, PANEL_Z1 + t), "steel", faces=roomf + "yYz")
        g.box((xa, a - t, PANEL_Z0 - t), (xb, b + t, PANEL_Z0), "steel", faces=roomf + "yYZ")
        g.box((xa, a - t, PANEL_Z0), (xb, a, PANEL_Z1), "steel", faces=roomf + "yY")
        g.box((xa, b, PANEL_Z0), (xb, b + t, PANEL_Z1), "steel", faces=roomf + "yY")
        # Wooden ribs over each screen, and a wooden kick panel with a steel rail under it
        nrib = 12
        for r in range(nrib):
            yc = a + (r + 0.5) * (b - a) / nrib
            xa, xb = sorted((x_in, x_in + room * 0.055))
            g.box((xa, yc - 0.035, PANEL_Z1 + 0.12), (xb, yc + 0.035, CEIL - 0.12), "wood", faces=roomf + "yYzZ")
        xa, xb = sorted((x_in, x_in + room * 0.04))
        g.box((xa, a + 0.08, 0.30), (xb, b - 0.08, PANEL_Z0 - 0.35), "wood", faces=roomf + "yYzZ")
        xa, xb = sorted((x_in + room * 0.04, x_in + room * 0.075))
        g.box((xa, a + 0.04, PANEL_Z0 - 0.35), (xb, b - 0.04, PANEL_Z0 - 0.31), "steel", faces=roomf + "yYzZ")
    g.box((lo, edges[-1], 0.0), (hi, DEPTH, CEIL), "pilaster", faces=roomf + "yY")
    # Surround speakers high on every pillar: bevelled cabinet, perforated grille, woofer and tweeter
    stretches = [(PILLAR_Y if k == 0 else panel_span(k - 1)[1], panel_span(k)[0]) for k in range(PANELS)]
    stretches.append((panel_span(PANELS - 1)[1], DEPTH))
    for (ya, yb) in stretches:
        if yb - ya < 0.9:
            continue
        yc = (ya + yb) / 2
        xa, xb = sorted((x_in, x_in + room * 0.28))
        bevel_box(g, (xa, yc - 0.33, 6.85), (xb, yc + 0.33, 8.15), 0.025, "speaker", seg=2)
        face_x = x_in + room * 0.28
        xa, xb = sorted((face_x - room * 0.004, face_x + room * 0.01))
        g.box((xa, yc - 0.29, 6.92), (xb, yc + 0.29, 8.08), "speaker_grille", faces=roomf)
        # woofer (a ring and its dust cap) and a tweeter above it, a hair in front of the grille
        fx = face_x + room * 0.014
        disc(g, (fx, yc, 7.3), 0.21, s, "speaker", seg=20)
        disc(g, (fx + room * 0.003, yc, 7.3), 0.15, s, "speaker_grille", seg=20)
        disc(g, (fx + room * 0.006, yc, 7.3), 0.06, s, "speaker", seg=14)
        disc(g, (fx, yc, 7.8), 0.07, s, "speaker", seg=14)
    # Exit door at the front of each side wall, with its sign
    xa, xb = sorted((x_in, x_in + room * 0.03))
    g.box((xa, 0.30 + DOOR_DY, 0.0), (xb, 1.80 + DOOR_DY, 2.2), "steel", faces=roomf + "yYz")
    xa, xb = sorted((x_in + room * 0.03, x_in + room * 0.04))
    g.box((xa, 0.38 + DOOR_DY, 0.0), (xb, 1.72 + DOOR_DY, 2.12), "door_metal", faces=roomf)
    xa, xb = sorted((x_in + room * 0.04, x_in + room * 0.07))
    g.box((xa, 1.52 + DOOR_DY, 0.95), (xb, 1.64 + DOOR_DY, 1.20), "steel", faces=roomf + "yYzZ")        # a push handle
    xa, xb = sorted((x_in, x_in + room * 0.02))
    g.box((xa, 0.65 + DOOR_DY, 2.28), (xb, 1.45 + DOOR_DY, 2.52), "exit_white", faces=roomf)
    xa, xb = sorted((x_in + room * 0.02, x_in + room * 0.03))
    g.box((xa, 0.71 + DOOR_DY, 2.32), (xb, 1.39 + DOOR_DY, 2.48), "exit_green", faces=roomf)


# ── Ceiling group ──────────────────────────────────────────────────

def build_ceiling():
    g = Geo("Panorama_Ceiling")
    g.poly([(-HALF_W, 0, CEIL), (HALF_W, 0, CEIL), (HALF_W, DEPTH, CEIL), (-HALF_W, DEPTH, CEIL)], "ceiling", (0, 0, -1))
    # Beams across the room every three metres, and recessed lights between them
    for i in range(1, 10):
        y = 3.0 * i
        bevel_box(g, (-HALF_W, y - 0.16, CEIL - 0.40), (HALF_W, y + 0.16, CEIL), 0.012, "beam", seg=1)
        for x in (-5.4, -1.8, 1.8, 5.4):
            yc = y + 1.5
            bevel_box(g, (x - 0.17, yc - 0.17, CEIL - 0.13), (x + 0.17, yc + 0.17, CEIL), 0.01, "can", seg=1)
            g.poly([(x + 0.10 * math.cos(2 * math.pi * j / 12), yc + 0.10 * math.sin(2 * math.pi * j / 12), CEIL - 0.134)
                    for j in range(12)], "downlight", (0, 0, -1))
    # A plain cove along each side where the ceiling meets the wall, part of the ceiling: no light in it (the
    # lit lines and bands that were tried there shimmered, or looked stuck on)
    for s in (-1, 1):
        xa, xb = sorted((s * HALF_W, s * (HALF_W - 0.5)))
        g.box((xa, 0.0, CEIL - 0.22), (xb, DEPTH, CEIL), "beam", faces="xXz")
    return g


# ── Live parts: not baked ──────────────────────────────────────────

class Soup:
    """Polygons of the live materials (the screens, the washes), built into one object."""

    def __init__(self, name):
        self.name = name
        self.v, self.f, self.uv = [], [], []

    def quad(self, pts, uvs):
        base = len(self.v)
        self.v.extend(tuple(p) for p in pts)
        self.f.append(tuple(range(base, base + len(pts))))
        self.uv.append(uvs)

    def build(self):
        mesh = bpy.data.meshes.new(self.name)
        mesh.from_pydata(self.v, [], self.f)
        mesh.materials.append(REG[self.name])
        layer = mesh.uv_layers.new(name="UVMap")
        for poly in mesh.polygons:
            for k, loop in enumerate(poly.loop_indices):
                layer.data[loop].uv = self.uv[poly.index][k]
        mesh.update()
        obj = bpy.data.objects.new(self.name, mesh)
        bpy.context.scene.collection.objects.link(obj)
        log(f"  {self.name}: {len(mesh.vertices)} verts, {len(mesh.polygons)} polys")
        return obj


def build_panels(side):
    """The strip of screens on one wall: side +1 is the model's +x wall ("Panel_P"), -1 the other ("Panel_M")."""
    name = "Panel_P" if side > 0 else "Panel_M"
    g = Soup(name)
    for k in range(PANELS):
        a, b = panel_span(k)
        u0, u1 = k / PANELS, (k + 1) / PANELS
        x = side * PANEL_X
        # u runs from the screen wall to the back; v is 1 at the top (row 0 of the picture)
        g.quad([(x, a, PANEL_Z0), (x, b, PANEL_Z0), (x, b, PANEL_Z1), (x, a, PANEL_Z1)],
               [(u0, 0.0), (u1, 0.0), (u1, 1.0), (u0, 1.0)])
    return g.build()


# The colour that washes the walls and ceiling, and the stage's reflection (LightWave.PANORAMA and
# ScreenGlow.PANORAMA.floor must agree). Same names as the Multiplex's: the app finds them and paints them.
# The waves start where the front of the side walls ends (the strip lit by the picture's side edge, below), just before the first window
WAVE_Y0, WAVE_Y1 = PANEL_FIRST_Y - PANEL_W / 2 - 0.02, DEPTH
WAVE_WALL_X = HALF_W - PILLAR_D - 0.05      # in front of the pillars
FLOOR_GLOW_X0, FLOOR_GLOW_X1, FLOOR_GLOW_Y0, FLOOR_GLOW_Y1, FLOOR_GLOW_Z = -7.4, 7.4, 0.05, 1.25, 0.605
# The wall behind the screen, painted by the app with the film's colours spilling out round the picture (ScreenGlow.PANORAMA
# must agree). It lies 2 cm off the wall, behind the fins over the screen (which stand 3 to 13 cm out): it shines between them;
# between the pilasters (they stand 0.4 m out of the wall at +-8.1 m); it is drawn
# additively, so where it is black it adds nothing.
GLOW_X0, GLOW_X1, GLOW_Z0, GLOW_Z1, GLOW_Y = -8.09, 8.09, 0.1, 9.95, 0.02
FIN_Z0, FIN_Z1 = 7.3, CEIL - 0.2      # the fins over the screen run from a little above the picture to just under the ceiling
# The front of each side wall, between the screen and the first window (the pilaster stands 0.4 m out of the wall, the
# speaker 0.28 m out of the pilaster, the door handle 0.07 m): a panel a hand's breadth in front of the pilaster, which the
# light of the picture's side edge falls on (ScreenGlow.PANORAMA.sides)
SIDE_GLOW_Y0, SIDE_GLOW_Y1, SIDE_GLOW_Z0, SIDE_GLOW_Z1 = PILLAR_Y + 0.03, PANEL_FIRST_Y - PANEL_W / 2 - 0.02, 0.0, 9.7

def curved_live(name, x0, x1, rows):
    """A live panel that follows the curved screen wall (see bt._curved_strip), with the material the app finds by name."""
    obj = bt._curved_strip(name, x0, x1, rows, name)
    obj.data.materials.clear()
    obj.data.materials.append(REG[name])
    return obj

def build_light_panels():
    """Glow_WallL, Glow_WallR (u: front to back, v: up), Glow_Ceiling (u: front to back) and Glow_Floor."""
    objs = []
    top = CEIL - 0.5            # under the beams' cove, not through the ceiling's fixtures
    for name, s in (("Glow_WallL", -1), ("Glow_WallR", 1)):
        g = Soup(name)
        x = s * WAVE_WALL_X
        g.quad([(x, WAVE_Y0, 0.0), (x, WAVE_Y1, 0.0), (x, WAVE_Y1, top), (x, WAVE_Y0, top)], [(0, 0), (1, 0), (1, 1), (0, 1)])
        objs.append(g.build())
    g = Soup("Glow_Ceiling")
    xw, z = HALF_W - 0.05, CEIL - 0.46        # just under the beams
    g.quad([(-xw, WAVE_Y0, z), (xw, WAVE_Y0, z), (xw, WAVE_Y1, z), (-xw, WAVE_Y1, z)], [(0, 0), (0, 1), (1, 1), (1, 0)])
    objs.append(g.build())
    # The stage's reflection and the wall behind the screen follow the curved wall: u across, v 0 at the near edge, 1 at the
    # far edge (row 0 of the picture) for the stage, and 0 at the bottom, 1 at the top for the wall
    z = FLOOR_GLOW_Z
    objs.append(curved_live("Glow_Floor", FLOOR_GLOW_X0, FLOOR_GLOW_X1,
                            [(FLOOR_GLOW_Y0, z, 0.0), (FLOOR_GLOW_Y1, z, 1.0)]))
    objs.append(curved_live("Glow_Screen", GLOW_X0, GLOW_X1, [(GLOW_Y, GLOW_Z0, 0.0), (GLOW_Y, GLOW_Z1, 1.0)]))
    # The front of each side wall: u from the screen wall toward the audience, v up (as the side screens' strips)
    for name, s in (("Glow_SideP", 1), ("Glow_SideM", -1)):
        g = Soup(name)
        x = s * (HALF_W - PILLAR_D - 0.1)
        g.quad([(x, SIDE_GLOW_Y0, SIDE_GLOW_Z0), (x, SIDE_GLOW_Y1, SIDE_GLOW_Z0),
                (x, SIDE_GLOW_Y1, SIDE_GLOW_Z1), (x, SIDE_GLOW_Y0, SIDE_GLOW_Z1)], [(0, 0), (1, 0), (1, 1), (0, 1)])
        objs.append(g.build())
    return objs


def build_seat_rims(mats):
    """The lit edge of every headrest: one sheet along the back of its top, a few centimetres off it."""
    g = Geo("Seat_Rim")
    rim = bt.rbox_proto((-0.19, 0.092, 0.655), (0.19, 0.108, 0.705), 0.006, 1, "seat_rim", rot_x_deg=-7.0, offset=(0.0, 0.42, 0.30))
    mid = (SEATS_PER_ROW - 1) / 2
    for k in range(NROWS):
        y, z = ROW0_Y + PITCH * k, k * RISE
        for i in range(SEATS_PER_ROW):
            g.inst(rim, (SEAT_PITCH_X * (i - mid), y, z))
    obj = g.build(mats)
    obj.data.uv_layers.new(name="UVMap")        # all at 0,0: the rim is one flat colour, but the engine wants a UV set
    return obj


# ── Lights for the bake ────────────────────────────────────────────

SCREEN_LIGHT_SEGMENTS = 7


def add_screen_light(add, energy, colour):
    """The picture's light spilling into the room: a few lights side by side along the curved screen, each 0.3 m in front of the
    wall where it stands (one flat light behind the curve would be shaded by the wall at the picture's edges)."""
    width = 2 * SCREEN_HALF_W / SCREEN_LIGHT_SEGMENTS
    for i in range(SCREEN_LIGHT_SEGMENTS):
        x = -SCREEN_HALF_W + width * (i + 0.5)
        add(f"Screen{i}", "AREA", (x, sag(x) + 0.3, (SCREEN_Z0 + SCREEN_Z1) / 2), (0, 1, 0), energy / SCREEN_LIGHT_SEGMENTS,
            colour, shape="RECTANGLE", size=width, size_y=SCREEN_Z1 - SCREEN_Z0)


def build_lit_lights():
    """The house lights: warm downlights, and coloured washes that rake the walls (magenta on the left, cyan on the right,
    amber at the back, violet at the front)."""
    def add(name, kind, loc, direction, energy, colour, **kw):
        return bt._add_light(name, kind, loc, direction, energy * LIT_POWER, colour, **kw)

    warm = (1.0, 0.84, 0.64)
    magenta, cyan, amber, violet = (1.0, 0.16, 0.62), (0.08, 0.78, 1.0), (1.0, 0.66, 0.34), (0.62, 0.22, 1.0)
    # Downlights between the beams, in two lines
    for i in range(9):
        y = 3.0 * (i + 1) + 1.5
        for x in (-3.6, 3.6):
            add(f"Down_{i}_{int(x)}", "AREA", (x, y, CEIL - 0.2), (0, 0, -1), 70.0, warm, shape="RECTANGLE", size=0.5, size_y=0.5)
    # Raking washes up the side walls, a metre above the aisle's steps (the floor rises towards the back)
    for s, colour in ((-1, magenta), (1, cyan)):
        for i in range(8):
            y = 2.5 + 3.4 * i
            floor = max(0.0, (y - TREAD0) / PITCH) * RISE
            add(f"Wash_{'P' if s > 0 else 'M'}_{i}", "AREA", (s * (HALF_W - 0.9), y, floor + 1.0),
                (s * 0.55, 0, 1.0), 230.0, colour, shape="RECTANGLE", size=2.4, size_y=0.4)
    # Up-lights under the ceiling so that it carries the colours too
    for i in range(5):
        y = 3.0 + 5.4 * i
        for x, colour in ((-5.2, magenta), (0.0, (1.0, 0.7, 0.5)), (5.2, cyan)):
            add(f"Up_{i}_{int(x)}", "AREA", (x, y, CEIL - 1.1), (0, 0, 1.0), 55.0, colour, shape="RECTANGLE", size=1.6, size_y=0.5)
    # The back wall and the front wall
    for x in (-5.0, 0.0, 5.0):
        add(f"Wash_Back_{int(x)}", "AREA", (x, DEPTH - 2.2, 9.2), (0, 1.0, -0.45), 150.0, amber, shape="RECTANGLE", size=3.0, size_y=0.4)
    for x in (-5.5, 5.5):
        add(f"Wash_Front_{int(x)}", "AREA", (x, 2.4, 9.3), (0, -1.0, -0.40), 200.0, violet, shape="RECTANGLE", size=3.0, size_y=0.4)
    # A faint fill so that nothing bakes black, and the glow of the (menu on the) screen
    add("HouseFill", "AREA", (0, 15.0, CEIL - 0.5), (0, 0, -1), 160.0, (0.9, 0.92, 1.0), shape="RECTANGLE", size=14.0, size_y=26.0)
    add_screen_light(add, 120.0, (0.85, 0.9, 1.0))


def build_lights():
    if VARIANT == "lit":
        build_lit_lights()
        return
    add = bt._add_light
    cool = (0.80, 0.88, 1.0)
    # The picture's own light spilling into the room
    add_screen_light(add, 210.0 * LEVEL, cool)
    # The side screens
    for s in (-1, 1):
        for k in range(PANELS):
            a, b = panel_span(k)
            add(f"Panel_{'P' if s > 0 else 'M'}{k}", "AREA", (s * (PANEL_X - 0.05), (a + b) / 2, (PANEL_Z0 + PANEL_Z1) / 2),
                (-s, 0, 0), 16.0 * LEVEL, (0.5, 0.68, 1.0), shape="RECTANGLE", size=PANEL_W, size_y=PANEL_Z1 - PANEL_Z0)
    # A trace of house fill so that nothing bakes pure black
    add("HouseFill", "AREA", (0, 15.0, CEIL - 0.5), (0, 0, -1), 14.0 * LEVEL, (0.7, 0.8, 1.0), shape="RECTANGLE",
        size=14.0, size_y=26.0)


# ── Scene, export and checks ───────────────────────────────────────

def make_scene():
    bt.reset_scene()
    REG.clear()
    REG["Seat_Rim"] = image_material("Seat_Rim", make_image("Flat_Seat_Rim", (14, 24, 64)))
    white = bpy.data.images.new("White", 4, 4, alpha=False)
    white.colorspace_settings.name = "Non-Color"
    white.pixels = [1.0] * 64
    white.filepath_raw = os.path.join(FLAT_DIR, "White.png")
    white.file_format = "PNG"
    os.makedirs(FLAT_DIR, exist_ok=True)
    white.save()
    for name in ("Panel_P", "Panel_M", "Glow_WallL", "Glow_WallR", "Glow_Ceiling", "Glow_Floor", "Glow_Screen", "Glow_SideP", "Glow_SideM"):
        REG[name] = image_material(name, white)
    mats = build_materials()
    log("Building geometry...")
    objs = {
        "Floor": build_floor().build(mats),
        "Seats": bt.build_seats().build(mats),
        "Walls": build_walls().build(mats),
        "Ceiling": build_ceiling().build(mats),
    }
    live = [build_seat_rims(mats), build_panels(+1), build_panels(-1)] + build_light_panels()
    if VARIANT == "lit":
        # The live parts are drawn by the app, not baked: they must not block the light on its way to the walls
        # (Glow_WallL/R stand a hand's breadth in front of them). The dark version still has them in the way.
        for obj in live:
            obj.visible_shadow = obj.visible_diffuse = obj.visible_glossy = obj.visible_transmission = False
    # The wall glow is drawn by the app in both versions and must not shade the wall behind it from the lights
    for obj in live:
        if obj.name in ("Glow_Screen", "Glow_SideP", "Glow_SideM"):
            obj.visible_shadow = obj.visible_diffuse = obj.visible_glossy = obj.visible_transmission = False
    build_lights()
    return objs, live


VIEWS = {
    # name: (x, y, z, yaw): yaw 0 looks at the screen, +55 toward the +x wall, 180 at the back wall
    "ahead": (0.0, 14.63, 9 * RISE + 1.08, 0),
    "turned": (0.0, 14.63, 9 * RISE + 1.08, 55),
    "rear": (0.0, 9.0, 4 * RISE + 1.1, 180),
    "aisle": (6.9, 12.0, 7 * RISE + 1.6, 28),
    "front": (0.0, 3.2, 1.7, 160),
    "back_seat": (0.0, 24.0, 17 * RISE + 1.08, 0),
}


def verify(out_dir):
    """Re-import the GLB and draw it flat, as the app does, from a few places in the room."""
    bt.reset_scene()
    bpy.ops.import_scene.gltf(filepath=bt.GLB_OUTPUT)
    scene = bpy.context.scene
    log("objects in the GLB: " + ", ".join(sorted(o.name for o in bpy.data.objects if o.type == "MESH")))
    bt.add_preview_screen()        # the picture, curved like the app's screen
    for o in bpy.data.objects:
        if o.type == "MESH" and o.name.startswith("Panel_"):
            pm = bpy.data.materials.new("Tint_" + o.name)
            pm.diffuse_color = (0.04, 0.3, 0.6, 1.0)
            o.data.materials.clear()
            o.data.materials.append(pm)
        if o.type == "MESH" and o.name == "Glow_Screen":
            # drawn by the app; here it stands in with a warm colour, to see the fins against the light that shines between them
            gm = bpy.data.materials.new("TintGlow")
            gm.diffuse_color = (0.55, 0.30, 0.16, 1.0)
            o.data.materials.clear()
            o.data.materials.append(gm)
        elif o.type == "MESH" and o.name.startswith("Glow_"):
            o.hide_render = True        # drawn by the app, and white until it paints them
    cam = bpy.data.cameras.new("Cam")
    cam.lens = 18
    cam_obj = bpy.data.objects.new("Cam", cam)
    scene.collection.objects.link(cam_obj)
    scene.camera = cam_obj
    scene.render.engine = "BLENDER_WORKBENCH"
    scene.display.shading.light = "FLAT"
    scene.display.shading.color_type = "TEXTURE"
    scene.render.resolution_x, scene.render.resolution_y = 1600, 900
    os.makedirs(out_dir, exist_ok=True)
    for name, (x, y, z, yaw) in VIEWS.items():
        cam_obj.location = (x, y, z)
        cam_obj.rotation_euler = (math.radians(90), 0, math.radians(180 + yaw))
        scene.render.filepath = os.path.join(out_dir, f"panorama_{name}.png")
        bpy.ops.render.render(write_still=True)
        log(f"Rendered {scene.render.filepath}")


def main():
    a = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
    opt = {"atlas_scale": 0.5, "bake_samples": 256, "verify": None, "variant": "movie"}
    i = 0
    while i < len(a):
        if a[i] == "--variant":
            opt["variant"] = a[i + 1]; i += 2
        elif a[i] == "--atlas-scale":
            opt["atlas_scale"] = float(a[i + 1]); i += 2
        elif a[i] == "--bake-samples":
            opt["bake_samples"] = int(a[i + 1]); i += 2
        elif a[i] == "--verify":
            opt["verify"] = a[i + 1]; i += 2
        else:
            i += 1
    t0 = time.time()
    apply_variant(opt["variant"])
    log(f"Variant: {VARIANT} -> {bt.GLB_OUTPUT}")
    bt.use_gpu()
    objs, live = make_scene()
    log("Unwrapping lightmap UVs...")
    for obj in objs.values():
        bt.unwrap(obj)
    log("Baking atlases...")
    paths = {}
    for atlas, obj in objs.items():
        size = max(256, int(bt.ATLASES[atlas] * opt["atlas_scale"]))
        paths[atlas] = bt.bake_atlas(atlas, obj, size, opt["bake_samples"])
    bt.export_glb(objs, paths, live)
    if opt["verify"]:
        verify(opt["verify"])
    log(f"Done in {time.time() - t0:.1f}s")


if __name__ == "__main__":
    main()
