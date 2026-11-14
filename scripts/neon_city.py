"""A rain-soaked neon city seen from a high-rise window, for the Night City Capsule.

Built to be rendered once as a panorama (build_capsule.py wraps it on a dome behind the
glass). The look is dense and layered: low shops with glowing fronts and signs in
Japanese and Latin script, an avenue with long-exposure traffic trails on wet asphalt,
an elevated motorway and a monorail with a lit train, tall towers with vertical neon
blades and glowing billboards, cherry trees in bloom, rain, and haze that carries the
colours into the distance.

Everything is original geometry; nothing here copies an existing artwork.

Standalone preview (no room, a perspective camera from the bed):
    blender --background --factory-startup --python scripts/neon_city.py -- \
        [--out preview.png] [--samples 48] [--res 1280x720]
"""
import math
import os
import random
import sys
import time

import bpy
import bmesh
from mathutils import Matrix, Vector

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import concept_future_room as room  # noqa: E402

# The window faces +X. x is the distance out from the glass, y runs along it, z is up.
EYE = Vector((0.0, 5.1, 1.25))
STREET_Z = -26.0

CYAN = (0.05, 0.75, 1.0)
MAGENTA = (1.0, 0.06, 0.55)
VIOLET = (0.5, 0.16, 1.0)
AMBER = (1.0, 0.5, 0.1)
PINK = (1.0, 0.3, 0.62)
BLUE = (0.12, 0.3, 1.0)
GREEN = (0.1, 1.0, 0.5)
RED = (1.0, 0.05, 0.04)
WARM = (1.0, 0.72, 0.4)
NEONS = [CYAN, MAGENTA, VIOLET, AMBER, PINK, BLUE]

# Original wording, so nothing reproduces a real sign
VERTICAL_SIGNS = ["夜の街", "電脳", "月光", "星屑", "夢幻", "雨音", "未知", "光の海", "深夜営業", "酒場"]
HORIZONTAL_SIGNS = ["ラーメン", "ホテル", "ネオン", "居酒屋", "カラオケ", "二十四時", "ゲーム", "喫茶", "薬局", "夜市"]
LATIN_SIGNS = ["NOODLE", "HOTEL", "ARCADE", "BAR", "24H", "SYNTH", "PHARMA", "CAFE", "VIDEO", "KARAOKE"]

_font = None


def log(msg):
    print(f"[city] {msg}", flush=True)


def font():
    """A bold Japanese font, if the machine has one; None falls back to Latin-only signs."""
    global _font
    if _font is None:
        for name in ("YuGothB.ttc", "YuGothM.ttc", "msgothic.ttc"):
            path = "C:/Windows/Fonts/" + name
            if os.path.exists(path):
                _font = bpy.data.fonts.load(path)
                break
        if _font is None:
            _font = False
    return _font or None


# ── Materials ──────────────────────────────────────────────────────

def facade_mat(name, tint_a, tint_b, lit, seed):
    """Dark facade with a grid of windows, some lit, each in one of two tints."""
    mat, nt, bsdf = room.new_mat(name)
    bsdf.inputs["Base Color"].default_value = (0.012, 0.014, 0.026, 1)
    bsdf.inputs["Roughness"].default_value = 0.4
    geo = nt.nodes.new("ShaderNodeNewGeometry")
    sep = nt.nodes.new("ShaderNodeSeparateXYZ")
    along = nt.nodes.new("ShaderNodeMath")
    along.operation = "ADD"
    uv = nt.nodes.new("ShaderNodeCombineXYZ")
    nt.links.new(geo.outputs["Position"], sep.inputs[0])
    nt.links.new(sep.outputs["X"], along.inputs[0])
    nt.links.new(sep.outputs["Y"], along.inputs[1])
    nt.links.new(along.outputs[0], uv.inputs["X"])
    nt.links.new(sep.outputs["Z"], uv.inputs["Y"])
    mp = nt.nodes.new("ShaderNodeMapping")
    mp.inputs["Location"].default_value = (seed * 3.1, seed * 1.7, seed * 0.9)
    nt.links.new(uv.outputs[0], mp.inputs["Vector"])
    brick = nt.nodes.new("ShaderNodeTexBrick")
    brick.offset = 0.0
    brick.inputs["Scale"].default_value = 1.0
    brick.inputs["Mortar Size"].default_value = 0.9
    brick.inputs["Mortar Smooth"].default_value = 0.0
    brick.inputs["Brick Width"].default_value = 2.2
    brick.inputs["Row Height"].default_value = 3.6
    brick.inputs["Color1"].default_value = (1, 1, 1, 1)
    brick.inputs["Color2"].default_value = (1, 1, 1, 1)
    brick.inputs["Mortar"].default_value = (0, 0, 0, 1)
    nt.links.new(mp.outputs[0], brick.inputs["Vector"])
    snap = nt.nodes.new("ShaderNodeVectorMath")
    snap.operation = "SNAP"
    snap.inputs[1].default_value = (2.2, 3.6, 1.0)
    nt.links.new(mp.outputs[0], snap.inputs[0])
    lit_noise = nt.nodes.new("ShaderNodeTexWhiteNoise")
    lit_noise.noise_dimensions = "3D"
    nt.links.new(snap.outputs[0], lit_noise.inputs["Vector"])
    on = nt.nodes.new("ShaderNodeMath")
    on.operation = "LESS_THAN"
    on.inputs[1].default_value = lit
    nt.links.new(lit_noise.outputs["Value"], on.inputs[0])
    shift = nt.nodes.new("ShaderNodeVectorMath")
    shift.operation = "ADD"
    shift.inputs[1].default_value = (7.3, 1.1, 3.7)
    nt.links.new(snap.outputs[0], shift.inputs[0])
    tint_noise = nt.nodes.new("ShaderNodeTexWhiteNoise")
    tint_noise.noise_dimensions = "3D"
    nt.links.new(shift.outputs[0], tint_noise.inputs["Vector"])
    pick = nt.nodes.new("ShaderNodeMath")
    pick.operation = "GREATER_THAN"
    pick.inputs[1].default_value = 0.6
    nt.links.new(tint_noise.outputs["Value"], pick.inputs[0])
    colour = nt.nodes.new("ShaderNodeMix")
    colour.data_type = "RGBA"
    colour.inputs[6].default_value = (*tint_a, 1)
    colour.inputs[7].default_value = (*tint_b, 1)
    nt.links.new(pick.outputs[0], colour.inputs[0])
    inv = nt.nodes.new("ShaderNodeMath")
    inv.operation = "SUBTRACT"
    inv.inputs[0].default_value = 1.0
    nt.links.new(brick.outputs["Fac"], inv.inputs[1])
    glass = nt.nodes.new("ShaderNodeMath")
    glass.operation = "MULTIPLY"
    nt.links.new(inv.outputs[0], glass.inputs[0])
    nt.links.new(on.outputs[0], glass.inputs[1])
    gain = nt.nodes.new("ShaderNodeMath")
    gain.operation = "MULTIPLY"
    gain.name = "Gain"                     # build_capsule scales this for the dimmer movie variant
    gain.inputs[1].default_value = 3.0
    nt.links.new(glass.outputs[0], gain.inputs[0])
    nt.links.new(colour.outputs[2], bsdf.inputs["Emission Color"])
    nt.links.new(gain.outputs[0], bsdf.inputs["Emission Strength"])
    return mat


def screen_mat():
    """A big billboard showing electronic snow."""
    mat = bpy.data.materials.new("CityScreen")
    mat.use_nodes = True
    nt = mat.node_tree
    nt.nodes.clear()
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    em = nt.nodes.new("ShaderNodeEmission")
    tc = nt.nodes.new("ShaderNodeTexCoord")
    noise = nt.nodes.new("ShaderNodeTexNoise")
    noise.inputs["Scale"].default_value = 90.0
    noise.inputs["Detail"].default_value = 6.0
    ramp = nt.nodes.new("ShaderNodeValToRGB")
    ramp.color_ramp.elements[0].color = (0.02, 0.05, 0.14, 1)
    ramp.color_ramp.elements[1].color = (0.35, 0.5, 0.8, 1)
    gain = nt.nodes.new("ShaderNodeMath")
    gain.operation = "MULTIPLY"
    gain.name = "Gain"
    gain.inputs[1].default_value = 1.0
    nt.links.new(tc.outputs["Object"], noise.inputs["Vector"])
    nt.links.new(noise.outputs["Fac"], ramp.inputs["Fac"])
    nt.links.new(ramp.outputs["Color"], em.inputs["Color"])
    em.inputs["Strength"].default_value = 2.2
    nt.links.new(em.outputs[0], out.inputs["Surface"])
    return mat


def wet_street_mat():
    """Dark asphalt, wet: sharp reflections with puddle-sized variation."""
    mat, nt, bsdf = room.new_mat("WetStreet")
    bsdf.inputs["Base Color"].default_value = (0.012, 0.012, 0.016, 1)
    bsdf.inputs["Metallic"].default_value = 0.0
    tc = nt.nodes.new("ShaderNodeTexCoord")
    noise = nt.nodes.new("ShaderNodeTexNoise")
    noise.inputs["Scale"].default_value = 0.09
    noise.inputs["Detail"].default_value = 3.0
    ramp = nt.nodes.new("ShaderNodeValToRGB")
    ramp.color_ramp.elements[0].position = 0.42
    ramp.color_ramp.elements[0].color = (0.04, 0.04, 0.04, 1)
    ramp.color_ramp.elements[1].position = 0.6
    ramp.color_ramp.elements[1].color = (0.3, 0.3, 0.3, 1)
    nt.links.new(tc.outputs["Object"], noise.inputs["Vector"])
    nt.links.new(noise.outputs["Fac"], ramp.inputs["Fac"])
    nt.links.new(ramp.outputs["Color"], bsdf.inputs["Roughness"])
    return mat


# ── Small helpers ──────────────────────────────────────────────────

class Mats:
    def __init__(self):
        self.facades = [
            facade_mat("CityWarm", (1.0, 0.6, 0.22), (1.0, 0.9, 0.62), 0.5, 1),
            facade_mat("CityCool", (0.2, 0.62, 1.0), (0.62, 0.92, 1.0), 0.42, 2),
            facade_mat("CityMagenta", (1.0, 0.12, 0.62), (0.75, 0.4, 1.0), 0.36, 3),
            facade_mat("CityMixed", (1.0, 0.55, 0.2), (0.15, 0.8, 1.0), 0.46, 4),
            facade_mat("CityDim", (1.0, 0.85, 0.6), (0.7, 0.85, 1.0), 0.2, 5),
        ]
        self.neon = {c: room.mat_emit(f"CityNeon{i}", c, 5.0) for i, c in enumerate(NEONS + [GREEN, RED, WARM])}
        self.text = {c: room.mat_emit(f"CityText{i}", c, 7.0) for i, c in enumerate(NEONS + [GREEN, RED, WARM])}
        self.board = room.mat_surface("CityBoard", (0.015, 0.016, 0.022), 0.5, 0.4)
        self.dark = room.mat_surface("CityDark", (0.012, 0.013, 0.018), 0.45, 0.6)
        self.metal = room.mat_surface("CityMetal", (0.07, 0.075, 0.09), 0.35, 0.9)
        self.concrete = room.mat_surface("CityConcrete", (0.04, 0.042, 0.05), 0.8)
        self.beacon = room.mat_emit("CityBeacon", RED, 30.0)
        self.lamp = room.mat_emit("CityLamp", (1.0, 0.62, 0.25), 14.0)
        self.shop = room.mat_emit("CityShop", (1.0, 0.62, 0.3), 3.2)
        self.shop_cool = room.mat_emit("CityShopCool", (0.4, 0.8, 1.0), 2.6)
        self.head = room.mat_emit("CityHead", (1.0, 0.95, 0.85), 9.0)
        self.tail = room.mat_emit("CityTail", RED, 7.0)
        self.train_window = room.mat_emit("CityTrainWindow", (1.0, 0.78, 0.45), 1.6)
        self.screen = screen_mat()
        self.trunk = room.mat_surface("CityTrunk", (0.05, 0.03, 0.025), 0.9)
        self.blossom = room.mat_emit("CityBlossom", (1.0, 0.28, 0.66), 1.6)
        self.blossom_deep = room.mat_emit("CityBlossomDeep", (0.85, 0.1, 0.5), 1.1)
        self.street = wet_street_mat()


# Thousands of boxes would take minutes as separate Blender objects: they are gathered into
# one mesh per material and turned into objects together by flush().
_BATCH = {}


def _bm(mat):
    if mat.name not in _BATCH:
        _BATCH[mat.name] = (mat, bmesh.new())
    return _BATCH[mat.name][1]


def box(name, lo, hi, mat):
    lo, hi = Vector(lo), Vector(hi)
    centre = (lo + hi) / 2
    size = (abs(hi.x - lo.x), abs(hi.y - lo.y), abs(hi.z - lo.z))
    bmesh.ops.create_cube(_bm(mat), size=1.0, matrix=Matrix.Translation(centre) @ Matrix.Diagonal((*size, 1.0)))


def cyl(centre, radius, length, mat, rot=None, verts=12):
    m = Matrix.Translation(Vector(centre)) @ (rot.to_4x4() if rot is not None else Matrix.Identity(4))
    bmesh.ops.create_cone(_bm(mat), cap_ends=True, segments=verts, radius1=radius, radius2=radius,
                          depth=length, matrix=m)


def flush():
    """Turn everything gathered so far into mesh objects, one per material."""
    objs = []
    for mat, bm in _BATCH.values():
        mesh = bpy.data.meshes.new(mat.name)
        bm.to_mesh(mesh)
        bm.free()
        mesh.materials.append(mat)
        obj = bpy.data.objects.new("City_" + mat.name, mesh)
        bpy.context.scene.collection.objects.link(obj)
        objs.append(obj)
    _BATCH.clear()
    return objs


def facing(normal, up=Vector((0, 0, 1))):
    """Euler rotation that turns a flat object (readable from +Z) to face along `normal`."""
    normal = Vector(normal).normalized()
    right = (-normal).cross(up).normalized()
    true_up = normal.cross(right).normalized()
    return Matrix((right, true_up, normal)).transposed().to_euler()


def text(body, loc, size, mat, normal=(-1, 0, 0), extrude=0.06, space_line=1.0):
    curve = bpy.data.curves.new("Sign", "FONT")
    if font():
        curve.font = font()
    curve.body = body
    curve.size = size
    curve.extrude = extrude
    curve.align_x = "CENTER"
    curve.align_y = "CENTER"
    curve.space_line = space_line
    obj = bpy.data.objects.new("SignText", curve)
    obj.location = loc
    obj.rotation_euler = facing(normal)
    obj.data.materials.append(mat)
    bpy.context.scene.collection.objects.link(obj)
    return obj


def merged(name, parts, mat):
    """One mesh object from many small boxes/spheres, for things that come in the thousands."""
    bm = bmesh.new()
    for kind, centre, size, rot in parts:
        m = Matrix.Translation(centre) @ rot.to_4x4()
        if kind == "box":
            bmesh.ops.create_cube(bm, size=1.0, matrix=m @ Matrix.Diagonal((*size, 1.0)))
        else:
            bmesh.ops.create_icosphere(bm, subdivisions=1, radius=size[0], matrix=m)
    mesh = bpy.data.meshes.new(name)
    bm.to_mesh(mesh)
    bm.free()
    mesh.materials.append(mat)
    obj = bpy.data.objects.new(name, mesh)
    bpy.context.scene.collection.objects.link(obj)
    return obj


# ── Buildings ──────────────────────────────────────────────────────

def neon_for(rng):
    return rng.choice(NEONS)


def sign_scale(x):
    """Signs grow with distance so that far ones still read."""
    return 1.0 + x / 110.0


def add_vertical_sign(rng, m, x, y, z_lo, z_hi):
    """A tall neon blade on the face turned to the viewer: board, frame and lettering."""
    colour = neon_for(rng)
    chars = rng.choice(VERTICAL_SIGNS) if font() else rng.choice(["HOTEL", "NEON", "BAR", "24H"])
    k = sign_scale(x)
    w = 3.0 * k
    h = min(z_hi - z_lo, (len(chars) * 3.4 + 3) * k)
    base = z_hi - h - rng.uniform(0, max(0.1, (z_hi - z_lo - h)))
    xs = x - 0.35
    box("SignBoard", (xs - 0.1, y - w / 2, base), (xs + 0.1, y + w / 2, base + h), m.board)
    for lo, hi in [((xs - 0.4, y - w / 2 - 0.12, base - 0.12), (xs, y - w / 2 + 0.12, base + h + 0.12)),
                   ((xs - 0.4, y + w / 2 - 0.12, base - 0.12), (xs, y + w / 2 + 0.12, base + h + 0.12)),
                   ((xs - 0.4, y - w / 2, base - 0.12), (xs, y + w / 2, base + 0.12)),
                   ((xs - 0.4, y - w / 2, base + h - 0.12), (xs, y + w / 2, base + h + 0.12))]:
        box("SignFrame", lo, hi, m.neon[colour])
    body = "\n".join(chars) if font() else chars
    size = (w * 0.62) if font() else (w * 0.3)
    if not font():
        body = chars
    text(body, (xs - 0.45, y, base + h / 2), size, m.text[rng.choice([colour, WARM, CYAN])],
         extrude=0.08, space_line=0.92)


def add_horizontal_sign(rng, m, x, y, z, width):
    colour = neon_for(rng)
    body = rng.choice(HORIZONTAL_SIGNS) if font() else rng.choice(LATIN_SIGNS)
    k = sign_scale(x)
    h = 2.6 * k
    width = max(width, len(body) * (2.2 if font() else 1.7) * k)
    xs = x - 0.3
    box("SignBoard", (xs - 0.1, y - width / 2, z), (xs + 0.1, y + width / 2, z + h), m.board)
    for lo, hi in [((xs - 0.35, y - width / 2, z - 0.1), (xs, y + width / 2, z + 0.1)),
                   ((xs - 0.35, y - width / 2, z + h - 0.1), (xs, y + width / 2, z + h + 0.1))]:
        box("SignFrame", lo, hi, m.neon[colour])
    text(body, (xs - 0.4, y, z + h / 2), h * 0.62, m.text[rng.choice([colour, WARM, PINK])], extrude=0.08)


def add_roof(rng, m, x, y, w, d, z):
    """Machinery and an aerial on a roof: the clutter that makes a skyline read as a city."""
    for _ in range(rng.randint(2, 6)):
        bw, bd, bh = rng.uniform(1.5, 5), rng.uniform(1.5, 4), rng.uniform(1, 3.5)
        bx = x + rng.uniform(0.5, max(0.6, w - bw - 0.5))
        by = y + rng.uniform(-d / 2 + 0.5, max(-d / 2 + 0.6, d / 2 - bd - 0.5))
        box("Roof", (bx, by, z), (bx + bw, by + bd, z + bh), m.dark)
    if rng.random() < 0.5:     # water tank on legs
        tx, ty = x + w * 0.5, y + rng.uniform(-d / 4, d / 4)
        cyl((tx, ty, z + 4.4), 1.6, 2.6, m.metal)
        for dx, dy in ((-1.1, -1.1), (1.1, -1.1), (-1.1, 1.1), (1.1, 1.1)):
            box("TankLeg", (tx + dx - 0.1, ty + dy - 0.1, z), (tx + dx + 0.1, ty + dy + 0.1, z + 3.2), m.dark)
    if rng.random() < 0.7:     # aerial with a warning light
        mx, my = x + w * rng.uniform(0.2, 0.8), y + rng.uniform(-d / 3, d / 3)
        mh = rng.uniform(8, 36)
        box("Mast", (mx - 0.25, my - 0.25, z), (mx + 0.25, my + 0.25, z + mh), m.dark)
        box("Beacon", (mx - 0.55, my - 0.55, z + mh), (mx + 0.55, my + 0.55, z + mh + 1.0), m.beacon)
        for k in range(1, 4):
            box("Spar", (mx - 2.0, my - 0.12, z + mh * k / 4), (mx + 2.0, my + 0.12, z + mh * k / 4 + 0.2), m.dark)


def add_tower(rng, m, x, y, w, d, z_top, detail, lively=False):
    """One building: facade, setback, roof clutter, neon strips and signs on the street side."""
    mat = rng.choice(m.facades[1:4] if lively else m.facades)
    box("Tower", (x, y - d / 2, STREET_Z), (x + w, y + d / 2, z_top), mat)
    top = z_top
    if z_top - STREET_Z > 50 and rng.random() < 0.6:
        cw, cd, ch = w * rng.uniform(0.5, 0.8), d * rng.uniform(0.5, 0.8), rng.uniform(6, 34)
        cx = x + (w - cw) * rng.uniform(0.2, 0.8)
        box("Crown", (cx, y - cd / 2, top), (cx + cw, y + cd / 2, top + ch), rng.choice(m.facades))
        top += ch
    box("Cap", (x - 0.2, y - d / 2 - 0.2, top), (x + w + 0.2, y + d / 2 + 0.2, top + 0.6), m.concrete)
    add_roof(rng, m, x, y, w, d, top + 0.6)
    if not detail:
        return
    height = top - STREET_Z
    # Vertical neon along the street-side corners
    for side in (-1, 1):
        if rng.random() < (0.9 if lively else 0.45):
            c = neon_for(rng)
            z0 = STREET_Z + rng.uniform(0.1, 0.5) * height
            z1 = min(top, z0 + rng.uniform(0.3, 0.8) * height)
            ey = y + side * (d / 2 + 0.2)
            box("EdgeNeon", (x - 0.5, ey - 0.25, z0), (x, ey + 0.25, z1), m.neon[c])
    # Signs on the face turned to the viewer
    if lively or rng.random() < 0.85:
        add_vertical_sign(rng, m, x, y + rng.uniform(-d * 0.3, d * 0.3), STREET_Z + 6, top - 2)
    if rng.random() < (0.95 if lively else 0.55):
        add_horizontal_sign(rng, m, x, y + rng.uniform(-d * 0.25, d * 0.25),
                            STREET_Z + rng.uniform(3, min(26, height * 0.5)), d * 0.7)
    # An occasional billboard screen with a glowing frame
    if height > 40 and rng.random() < 0.18:
        sw, sh = min(d * 0.8, 16), rng.uniform(7, 11)
        sz = STREET_Z + rng.uniform(14, max(15, height - sh - 6))
        box("Screen", (x - 0.5, y - sw / 2, sz), (x - 0.3, y + sw / 2, sz + sh), m.screen)
        c = neon_for(rng)
        for lo, hi in [((x - 0.7, y - sw / 2 - 0.25, sz - 0.25), (x - 0.3, y + sw / 2 + 0.25, sz)),
                       ((x - 0.7, y - sw / 2 - 0.25, sz + sh), (x - 0.3, y + sw / 2 + 0.25, sz + sh + 0.25)),
                       ((x - 0.7, y - sw / 2 - 0.25, sz), (x - 0.3, y - sw / 2, sz + sh)),
                       ((x - 0.7, y + sw / 2, sz), (x - 0.3, y + sw / 2 + 0.25, sz + sh))]:
            box("ScreenFrame", lo, hi, m.neon[c])


def add_shop(rng, m, x, y, w, d):
    """Low building with a glowing shopfront and a big sign, like a ramen bar or a kiosk."""
    floors = rng.randint(2, 4)
    top = STREET_Z + floors * 3.6 + 1
    mat = rng.choice(m.facades)
    box("Shop", (x, y - d / 2, STREET_Z), (x + w, y + d / 2, top), mat)
    box("Awning", (x - 1.4, y - d / 2 + 0.5, STREET_Z + 3.7), (x, y + d / 2 - 0.5, STREET_Z + 3.95), m.dark)
    front_mat = m.shop if rng.random() < 0.65 else m.shop_cool
    box("Front", (x - 0.12, y - d / 2 + 1.2, STREET_Z + 0.3), (x - 0.02, y + d / 2 - 1.2, STREET_Z + 3.5), front_mat)
    for k in range(1, 4):   # shopfront mullions
        yy = y - d / 2 + 1.2 + (d - 2.4) * k / 4
        box("Mullion", (x - 0.2, yy - 0.07, STREET_Z + 0.3), (x - 0.02, yy + 0.07, STREET_Z + 3.5), m.dark)
    add_horizontal_sign(rng, m, x, y, STREET_Z + 4.1, d * 0.85)
    if rng.random() < 0.6:
        add_vertical_sign(rng, m, x, y + d * rng.choice((-0.5, 0.5)), STREET_Z + 3, top + 4)
    box("Cap", (x - 0.2, y - d / 2 - 0.2, top), (x + w + 0.2, y + d / 2 + 0.2, top + 0.5), m.concrete)
    add_roof(rng, m, x, y, w, d, top + 0.5)


def add_sakura(rng, m, x, y, z, height):
    """A cherry tree in bloom: slim dark trunk and boughs, a glowing cloud of blossom."""
    t = height * 0.03
    cyl((x, y, z + height * 0.3), t, height * 0.6, m.trunk, verts=10)
    spread = height * 0.5
    base = Vector((x, y, z + height * 0.45))
    for _ in range(8):
        a = rng.uniform(0, math.tau)
        reach = rng.uniform(0.4, 1.0) * spread
        tip = Vector((x + math.cos(a) * reach, y + math.sin(a) * reach, z + height * rng.uniform(0.65, 0.95)))
        direction = tip - base
        rot = direction.to_track_quat("Z", "Y").to_matrix()
        cyl((base + tip) / 2, t * 0.4, direction.length, m.trunk, rot=rot, verts=6)
    blossoms, deep = [], []
    for _ in range(int(150 + height * 40)):
        a, r = rng.uniform(0, math.tau), spread * rng.random() ** 0.55
        p = Vector((x + math.cos(a) * r, y + math.sin(a) * r,
                    z + height * (0.62 + 0.42 * (1 - r / spread) * rng.random() + rng.uniform(-0.05, 0.1))))
        size = rng.uniform(0.25, 0.55) * (height / 10)
        (deep if rng.random() < 0.3 else blossoms).append(("sphere", p, (size,), Matrix.Identity(3)))
    merged("Blossom", blossoms, m.blossom)
    merged("BlossomDeep", deep, m.blossom_deep)


def add_lamp_row(rng, m, x, y0, y1, step, height=9.0):
    y = y0
    parts = []
    while y < y1:
        box("LampPole", (x - 0.12, y - 0.12, STREET_Z), (x + 0.12, y + 0.12, STREET_Z + height), m.dark)
        box("LampHead", (x - 0.5, y - 0.35, STREET_Z + height), (x + 0.5, y + 0.35, STREET_Z + height + 0.3), m.lamp)
        y += step * rng.uniform(0.85, 1.15)


def add_traffic_trails(rng, m, x0, x1, count, z):
    """Long-exposure light trails: reds going one way, whites the other."""
    parts_red, parts_white = [], []
    for _ in range(count):
        length = rng.uniform(12, 80)
        y = rng.uniform(-420, 420)
        x = rng.uniform(x0, x1)
        dest = parts_red if x > (x0 + x1) / 2 else parts_white
        dest.append(("box", Vector((x, y, z + rng.uniform(0.2, 0.6))), (0.2, length, 0.1), Matrix.Identity(3)))
    merged("TrailsRed", parts_red, m.tail)
    merged("TrailsWhite", parts_white, m.head)


def add_motorway(rng, m, x0, x1, z, y_span):
    """Elevated road on pillars, with edge lights and sparse traffic."""
    box("Deck", (x0, -y_span, z), (x1, y_span, z + 1.4), m.concrete)
    for xe in (x0, x1 - 0.5):
        box("Parapet", (xe, -y_span, z + 1.4), (xe + 0.5, y_span, z + 2.5), m.dark)
        c = AMBER if xe == x0 else CYAN
        box("EdgeLight", (xe - 0.12, -y_span, z + 2.0), (xe, y_span, z + 2.15), m.neon[c])
    xm = (x0 + x1) / 2
    y = -y_span
    while y < y_span:
        box("Pillar", (xm - 1.4, y - 1.4, STREET_Z), (xm + 1.4, y + 1.4, z), m.concrete)
        box("Crossbeam", (x0 + 1, y - 1.4, z - 2.2), (x1 - 1, y + 1.4, z), m.concrete)
        y += 28
    parts_r, parts_w = [], []
    for _ in range(120):
        y = rng.uniform(-y_span, y_span)
        lane_x = rng.uniform(x0 + 1.5, x1 - 1.5)
        dest = parts_r if lane_x > xm else parts_w
        dest.append(("box", Vector((lane_x, y, z + 1.7)), (0.5, rng.uniform(3, 7), 0.4), Matrix.Identity(3)))
    merged("MotorwayRed", parts_r, m.tail)
    merged("MotorwayWhite", parts_w, m.head)


def add_monorail(rng, m, x0, x1, z, y_span):
    """Elevated rail with a lit train and pylons."""
    box("Guideway", (x0, -y_span, z), (x1, y_span, z + 1.0), m.concrete)
    box("GuidewayLight", (x0 - 0.1, -y_span, z + 0.5), (x0, y_span, z + 0.62), m.neon[CYAN])
    y = -y_span
    while y < y_span:
        box("Pylon", (x0 + 0.8, y - 0.9, STREET_Z), (x1 - 0.8, y + 0.9, z), m.concrete)
        y += 22
    for start in (-48.0, 112.0):       # two trains
        for car in range(4):
            y0 = start + car * 13.4
            xb = x0 + 0.6
            box("TrainCar", (xb, y0, z + 1.0), (xb + 3.4, y0 + 13.0, z + 5.2), m.metal)
            for k in range(9):          # one pane per window, with a pillar between
                wy = y0 + 0.7 + k * 1.3
                box("TrainWindow", (xb - 0.06, wy, z + 2.4), (xb, wy + 0.95, z + 4.2), m.train_window)
            box("TrainStripe", (xb - 0.06, y0, z + 1.5), (xb, y0 + 13.0, z + 1.75), m.neon[MAGENTA])
        box("TrainNose", (x0 + 0.6, start - 1.4, z + 1.4), (x0 + 4.0, start, z + 4.6), m.metal)
        box("TrainLamp", (x0 + 0.55, start - 1.45, z + 3.0), (x0 + 4.05, start - 1.4, z + 3.5), m.head)


def add_skybridge(rng, m, x, y0, y1, z):
    box("Bridge", (x, y0, z), (x + 9, y1, z + 4.4), m.metal)
    box("BridgeWindows", (x - 0.1, y0 + 1, z + 1.2), (x, y1 - 1, z + 3.4), m.shop)
    box("BridgeLight", (x - 0.1, y0, z + 4.4), (x, y1, z + 4.6), m.neon[VIOLET])


# ── The whole city ─────────────────────────────────────────────────

def build_city(rng):
    """Returns the volumetric haze object (the caller drops it before baking light)."""
    t0 = time.time()
    m = Mats()
    span = 520

    # Ground: wet asphalt far below
    box("Street", (30, -1200, STREET_Z - 1), (1400, 1200, STREET_Z), m.street)

    # Far skyline, then mid towers, then the near rows: back to front
    y = -span * 1.6
    while y < span * 1.6:
        w, d = rng.uniform(26, 60), rng.uniform(26, 60)
        add_tower(rng, m, rng.uniform(250, 520), y, w, d, rng.uniform(90, 330), detail=False)
        y += w * rng.uniform(0.55, 1.1)
    y = -span * 1.1
    while y < span * 1.1:
        w, d = rng.uniform(18, 40), rng.uniform(20, 42)
        add_tower(rng, m, rng.uniform(118, 215), y, w, d, rng.uniform(40, 155), detail=True)
        y += w * rng.uniform(0.7, 1.4)
    # Shops across the avenue
    y = -300
    while y < 300:
        w, d = rng.uniform(10, 16), rng.uniform(11, 18)
        add_shop(rng, m, rng.uniform(92, 98), y, w, d)
        y += d + rng.uniform(1, 5)
    # Near buildings, leaving the straight-ahead view open down the avenue
    y = -260
    while y < 260:
        w, d = rng.uniform(14, 22), rng.uniform(15, 26)
        if abs(y - 5) > 20 + d / 2:
            add_tower(rng, m, rng.uniform(16, 34), y, w, d, STREET_Z + rng.uniform(34, 78), detail=True, lively=True)
        y += d + rng.uniform(3, 12)
    # One tall near tower to frame the view on each side
    add_tower(rng, m, 24, -52, 22, 24, 48, detail=True, lively=True)
    add_tower(rng, m, 30, 74, 20, 22, 36, detail=True, lively=True)

    # Infrastructure and street life
    add_monorail(rng, m, 44, 50, -3.0, span)
    add_motorway(rng, m, 66, 80, -12.0, span)
    add_lamp_row(rng, m, 55, -380, 380, 20)
    add_lamp_row(rng, m, 86, -380, 380, 20)
    add_traffic_trails(rng, m, 58, 86, 140, STREET_Z)
    add_skybridge(rng, m, 130, -30, 24, 22)
    for sx, sy, sh in ((57, -10, 13), (60, 24, 11), (89, -4, 12), (89, 34, 10), (57, 62, 12), (57, -60, 11)):
        add_sakura(rng, m, sx, sy, STREET_Z, sh)

    # Haze: carries the neon into the air. Only outside the glass
    fog = bpy.data.materials.new("Haze")
    fog.use_nodes = True
    nt = fog.node_tree
    nt.nodes.clear()
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    vol = nt.nodes.new("ShaderNodeVolumePrincipled")
    vol.inputs["Color"].default_value = (0.45, 0.4, 0.95, 1)
    vol.inputs["Density"].default_value = 0.0013
    vol.inputs["Anisotropy"].default_value = 0.4
    nt.links.new(vol.outputs[0], out.inputs["Volume"])
    flush()
    haze = room.box("Haze", (3.7, -1500, STREET_Z), (1600, 1500, 520), fog)
    log(f"City built ({time.time() - t0:.1f}s)")
    return haze


def build_rain(rng, count=1000):
    """Falling rain as short faint streaks around the viewer, one mesh."""
    parts = []
    for _ in range(count):
        r = rng.uniform(8, 70)
        a = rng.uniform(-math.pi / 2 + 0.05, math.pi / 2 - 0.05)
        p = Vector((EYE.x + math.cos(a) * r, EYE.y - math.sin(a) * r, EYE.z + rng.uniform(-25, 35)))
        tilt = Matrix.Rotation(math.radians(rng.uniform(5, 12)), 3, "X")
        parts.append(("box", p, (0.01, 0.01, rng.uniform(0.5, 1.0)), tilt))
    return merged("Rain", parts, room.mat_emit("CityRain", (0.7, 0.85, 1.0), 0.9))


def set_sky(brightness=1.0):
    """Deep blue-violet night sky, lighter and warmer at the horizon."""
    world = bpy.context.scene.world
    world.use_nodes = True
    nt = world.node_tree
    nt.nodes.clear()
    out = nt.nodes.new("ShaderNodeOutputWorld")
    bg = nt.nodes.new("ShaderNodeBackground")
    tc = nt.nodes.new("ShaderNodeTexCoord")
    sep = nt.nodes.new("ShaderNodeSeparateXYZ")
    ramp = nt.nodes.new("ShaderNodeValToRGB")
    ramp.color_ramp.elements[0].position = 0.0
    ramp.color_ramp.elements[0].color = (0.05, 0.016, 0.1, 1)
    ramp.color_ramp.elements[1].position = 0.55
    ramp.color_ramp.elements[1].color = (0.003, 0.006, 0.03, 1)
    nt.links.new(tc.outputs["Generated"], sep.inputs[0])
    mr = nt.nodes.new("ShaderNodeMapRange")
    mr.inputs["From Min"].default_value = 0.0
    mr.inputs["From Max"].default_value = 0.8
    nt.links.new(sep.outputs["Z"], mr.inputs["Value"])
    nt.links.new(mr.outputs[0], ramp.inputs["Fac"])
    nt.links.new(ramp.outputs["Color"], bg.inputs["Color"])
    bg.inputs["Strength"].default_value = brightness
    nt.links.new(bg.outputs[0], out.inputs[0])


# ── Standalone preview ─────────────────────────────────────────────

def main():
    a = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
    o = {"out": os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "assets", "capsule", "ville_apercu.png"),
         "samples": 48, "res": (1280, 720), "lens": 17}
    i = 0
    while i < len(a):
        if a[i] == "--out":
            o["out"] = a[i + 1]; i += 2
        elif a[i] == "--samples":
            o["samples"] = int(a[i + 1]); i += 2
        elif a[i] == "--res":
            w, h = a[i + 1].lower().split("x"); o["res"] = (int(w), int(h)); i += 2
        elif a[i] == "--lens":
            o["lens"] = float(a[i + 1]); i += 2
        else:
            i += 1
    sc = room.reset()
    set_sky()
    rng = random.Random(23)
    build_city(rng)
    build_rain(rng)
    cam_data = bpy.data.cameras.new("Cam")
    cam_data.lens = o["lens"]
    cam_data.clip_end = 4000
    cam = bpy.data.objects.new("Cam", cam_data)
    cam.location = EYE
    cam.rotation_euler = (Vector((1, 0.05, 0.02)) ).to_track_quat("-Z", "Y").to_euler()
    sc.collection.objects.link(cam)
    sc.camera = cam
    sc.cycles.samples = o["samples"]
    sc.cycles.use_denoising = True
    sc.cycles.volume_bounces = 1
    names = [i.identifier for i in type(sc.view_settings).bl_rna.properties["view_transform"].enum_items]
    sc.view_settings.view_transform = "Filmic" if "Filmic" in names else "AgX"
    sc.view_settings.exposure = 0.7
    sc.render.resolution_x, sc.render.resolution_y = o["res"]
    sc.render.image_settings.file_format = "PNG"
    sc.render.filepath = os.path.normpath(o["out"])
    t = time.time()
    bpy.ops.render.render(write_still=True)
    log(f"Rendered {sc.render.filepath} ({time.time() - t:.1f}s)")


if __name__ == "__main__":
    main()
