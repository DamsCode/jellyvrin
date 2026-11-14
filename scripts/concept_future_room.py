"""Concept sketches for a futuristic bedroom environment: a high-rise room at night,
a rain-soaked neon city behind the glass and flying cars passing by.

These are look studies, not the final asset: nothing is baked or exported.

    blender --background --factory-startup --python scripts/concept_future_room.py -- \
        [--variant bay|capsule|corner|all] [--samples 96] [--res 1280x720] [--out DIR]
"""
import math
import os
import random
import sys
import time

import bpy
from mathutils import Vector

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
OUT_DIR = os.path.normpath(os.path.join(SCRIPT_DIR, "..", "assets", "concepts"))

# Room: x across, y depth (viewer looks toward -y), z up. Floor of the room at z = 0,
# the street far below: the room sits high up in a tower.
RW, RD, RH = 7.0, 6.5, 3.1
STREET_Z = -140.0

CYAN = (0.05, 0.75, 1.0)
MAGENTA = (1.0, 0.08, 0.55)
AMBER = (1.0, 0.45, 0.08)
VIOLET = (0.45, 0.15, 1.0)
TEAL = (0.0, 0.9, 0.6)
NEONS = [CYAN, MAGENTA, AMBER, VIOLET, TEAL]


def log(msg):
    print(f"[concept] {msg}", flush=True)


# ── Materials ──────────────────────────────────────────────────────

def new_mat(name):
    mat = bpy.data.materials.new(name)
    mat.use_nodes = True
    nt = mat.node_tree
    return mat, nt, nt.nodes["Principled BSDF"]


def mat_surface(name, color, rough=0.5, metal=0.0):
    mat, _nt, b = new_mat(name)
    b.inputs["Base Color"].default_value = (*color, 1)
    b.inputs["Roughness"].default_value = rough
    b.inputs["Metallic"].default_value = metal
    return mat


def mat_emit(name, color, strength):
    mat, _nt, b = new_mat(name)
    b.inputs["Base Color"].default_value = (0, 0, 0, 1)
    b.inputs["Emission Color"].default_value = (*color, 1)
    b.inputs["Emission Strength"].default_value = strength
    return mat


def mat_glass(name):
    """Thin window glass: mostly see-through, a faint reflection of the room."""
    mat = bpy.data.materials.new(name)
    mat.use_nodes = True
    nt = mat.node_tree
    nt.nodes.clear()
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    mix = nt.nodes.new("ShaderNodeMixShader")
    tr = nt.nodes.new("ShaderNodeBsdfTransparent")
    tr.inputs["Color"].default_value = (0.82, 0.9, 0.95, 1)
    gl = nt.nodes.new("ShaderNodeBsdfGlossy")
    gl.inputs["Roughness"].default_value = 0.02
    mix.inputs["Fac"].default_value = 0.035
    nt.links.new(tr.outputs[0], mix.inputs[1])
    nt.links.new(gl.outputs[0], mix.inputs[2])
    nt.links.new(mix.outputs[0], out.inputs["Surface"])
    return mat


def mat_tower(name, tint, lit_fraction, seed):
    """Dark facade with a grid of windows, some of them lit."""
    mat, nt, b = new_mat(name)
    b.inputs["Base Color"].default_value = (0.012, 0.014, 0.02, 1)
    b.inputs["Roughness"].default_value = 0.35
    # World position unrolled onto the facade: u runs along the wall, v up it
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
    brick = nt.nodes.new("ShaderNodeTexBrick")
    brick.offset = 0.0
    brick.inputs["Scale"].default_value = 1.0
    brick.inputs["Mortar Size"].default_value = 0.32
    brick.inputs["Mortar Smooth"].default_value = 0.0
    brick.inputs["Brick Width"].default_value = 1.7
    brick.inputs["Row Height"].default_value = 3.3
    brick.inputs["Color1"].default_value = (1, 1, 1, 1)
    brick.inputs["Color2"].default_value = (1, 1, 1, 1)
    brick.inputs["Mortar"].default_value = (0, 0, 0, 1)
    # Which windows are lit: blocky noise, one value per window
    snap = nt.nodes.new("ShaderNodeVectorMath")
    snap.operation = "SNAP"
    snap.inputs[1].default_value = (1.7, 3.3, 1.0)
    noise = nt.nodes.new("ShaderNodeTexWhiteNoise")
    noise.noise_dimensions = "3D"
    gt = nt.nodes.new("ShaderNodeMath")
    gt.operation = "LESS_THAN"
    gt.inputs[1].default_value = lit_fraction
    mul = nt.nodes.new("ShaderNodeMath")
    mul.operation = "MULTIPLY"
    bright = nt.nodes.new("ShaderNodeMath")
    bright.operation = "MULTIPLY"
    nt.links.new(uv.outputs[0], mp.inputs["Vector"])
    nt.links.new(mp.outputs["Vector"], brick.inputs["Vector"])
    nt.links.new(mp.outputs["Vector"], snap.inputs[0])
    nt.links.new(snap.outputs[0], noise.inputs["Vector"])
    nt.links.new(noise.outputs["Value"], gt.inputs[0])
    inv = nt.nodes.new("ShaderNodeMath")
    inv.operation = "SUBTRACT"
    inv.inputs[0].default_value = 1.0
    nt.links.new(brick.outputs["Fac"], inv.inputs[1])
    nt.links.new(inv.outputs[0], mul.inputs[0])
    nt.links.new(gt.outputs[0], mul.inputs[1])
    nt.links.new(mul.outputs[0], bright.inputs[0])
    nt.links.new(noise.outputs["Value"], bright.inputs[1])
    scale = nt.nodes.new("ShaderNodeMath")
    scale.operation = "MULTIPLY"
    scale.inputs[1].default_value = 5.0
    nt.links.new(bright.outputs[0], scale.inputs[0])
    b.inputs["Emission Color"].default_value = (*tint, 1)
    nt.links.new(scale.outputs[0], b.inputs["Emission Strength"])
    return mat


# ── Geometry helpers ───────────────────────────────────────────────

def box(name, lo, hi, mat, coll=None):
    lo, hi = Vector(lo), Vector(hi)
    bpy.ops.mesh.primitive_cube_add(size=1, location=(lo + hi) / 2)
    obj = bpy.context.active_object
    obj.name = name
    obj.scale = (abs(hi.x - lo.x), abs(hi.y - lo.y), abs(hi.z - lo.z))
    obj.data.materials.append(mat)
    return obj


def area_light(name, loc, direction, energy, color, sx, sy):
    data = bpy.data.lights.new(name, "AREA")
    data.energy, data.color, data.shape = energy, color, "RECTANGLE"
    data.size, data.size_y = sx, sy
    obj = bpy.data.objects.new(name, data)
    obj.location = loc
    obj.rotation_euler = Vector(direction).to_track_quat("-Z", "Y").to_euler()
    bpy.context.scene.collection.objects.link(obj)
    return obj


# ── City ───────────────────────────────────────────────────────────

def build_city(rng, directions, traffic=True):
    """Towers, neon and traffic in the given view directions ('front', 'left', 'right')."""
    tower_mats = [
        mat_tower("TowerWarm", (1.0, 0.72, 0.42), 0.5, 1),
        mat_tower("TowerCold", (0.55, 0.8, 1.0), 0.42, 2),
        mat_tower("TowerDim", (1.0, 0.85, 0.6), 0.22, 3),
        mat_tower("TowerTeal", (0.4, 1.0, 0.85), 0.35, 4),
    ]
    dark = mat_surface("TowerCap", (0.01, 0.011, 0.015), 0.4)
    neon = {c: mat_emit(f"Neon{i}", c, 1.8) for i, c in enumerate(NEONS)}
    beacon = mat_emit("Beacon", (1.0, 0.05, 0.03), 40.0)

    def to_world(direction, across, away):
        """`across` runs along the glass, `away` is the distance out from it."""
        if direction == "front":
            return across, -away
        if direction == "left":
            return -RW / 2 - away, across
        return RW / 2 + away, across

    for direction in directions:
        centre = 0.0 if direction == "front" else RD / 2
        # Three rings of towers: close and huge, middle, far skyline
        for ring, (d0, d1, n, hmin, hmax, wmin, wmax) in enumerate([
                (55, 110, 12, 95, 250, 16, 30),
                (120, 260, 40, 90, 300, 18, 38),
                (260, 750, 130, 90, 420, 22, 55)]):
            for _ in range(n):
                away = rng.uniform(d0, d1)
                spread = away * 1.5 + 30
                across = centre + rng.uniform(-spread, spread)
                # Keep a clear canyon straight ahead so the eye can travel into the city
                if ring < 2 and abs(across - centre) < 14 + away * 0.1:
                    continue
                w, d = rng.uniform(wmin, wmax), rng.uniform(wmin, wmax)
                h = rng.uniform(hmin, hmax)
                x, y = to_world(direction, across, away + d / 2)
                top = STREET_Z + h
                box("Tower", (x - w / 2, y - d / 2, STREET_Z), (x + w / 2, y + d / 2, top),
                    rng.choice(tower_mats))
                # Setback crown and a mast with a warning light
                if rng.random() < 0.6:
                    cw, cd, ch = w * rng.uniform(0.4, 0.7), d * rng.uniform(0.4, 0.7), rng.uniform(8, 40)
                    box("Crown", (x - cw / 2, y - cd / 2, top), (x + cw / 2, y + cd / 2, top + ch),
                        rng.choice(tower_mats))
                    top += ch
                if rng.random() < 0.5:
                    mh = rng.uniform(10, 45)
                    box("Mast", (x - 0.4, y - 0.4, top), (x + 0.4, y + 0.4, top + mh), dark)
                    box("Beacon", (x - 0.9, y - 0.9, top + mh), (x + 0.9, y + 0.9, top + mh + 1.6), beacon)
                # Neon: tall blade signs and wide panels on the face turned to the room
                if ring < 2 and rng.random() < 0.85:
                    for _ in range(rng.randint(1, 3)):
                        color = rng.choice(NEONS)
                        sz = rng.uniform(-70, 60)
                        if rng.random() < 0.55:      # vertical blade
                            sw, sh = rng.uniform(1.5, 3.5), rng.uniform(18, 60)
                        else:                         # wide panel
                            sw, sh = rng.uniform(8, w * 0.8), rng.uniform(4, 12)
                        off = rng.uniform(-w / 2 + sw / 2, w / 2 - sw / 2)
                        if direction == "front":
                            lo = (x + off - sw / 2, y + d / 2, sz)
                            hi = (x + off + sw / 2, y + d / 2 + 0.6, sz + sh)
                        elif direction == "left":
                            lo = (x + w / 2, y + off - sw / 2, sz)
                            hi = (x + w / 2 + 0.6, y + off + sw / 2, sz + sh)
                        else:
                            lo = (x - w / 2 - 0.6, y + off - sw / 2, sz)
                            hi = (x - w / 2, y + off + sw / 2, sz + sh)
                        box("Neon", lo, hi, neon[color])

        # Flying traffic: lanes at several heights crossing the view, with light trails
        head = mat_emit("CarHead", (1.0, 0.95, 0.85), 90.0)
        tail = mat_emit("CarTail", (1.0, 0.06, 0.03), 70.0)
        body = mat_surface("CarBody", (0.03, 0.03, 0.035), 0.3, 0.8)
        trail_w = mat_emit("TrailW", (1.0, 0.9, 0.75), 5.0)
        trail_r = mat_emit("TrailR", (1.0, 0.05, 0.03), 4.0)
        lanes = [(-5, 46, 5), (7, 70, 7), (-22, 95, 9), (18, 140, 11), (-40, 200, 14)]
        # The app flies its own cars past the window, so its panorama is rendered without any
        for lane_z, away, count in (lanes if traffic else []):
            sign = rng.choice((-1, 1))
            for _ in range(count):
                across = centre + rng.uniform(-away * 1.6, away * 1.6)
                dz = rng.uniform(-1.5, 1.5)
                da = rng.uniform(-4, 4)
                length = 5.0

                def seg(a0, a1, half, z0, z1, mat, name):
                    p0 = to_world(direction, a0, away + da - half)
                    p1 = to_world(direction, a1, away + da + half)
                    box(name, (min(p0[0], p1[0]), min(p0[1], p1[1]), lane_z + dz + z0),
                        (max(p0[0], p1[0]), max(p0[1], p1[1]), lane_z + dz + z1), mat)

                seg(across - length / 2, across + length / 2, 1.0, 0.0, 1.1, body, "Car")
                front = across + sign * length / 2
                back = across - sign * length / 2
                seg(front, front + sign * 0.3, 0.9, 0.35, 0.7, head, "CarHead")
                seg(back - sign * 0.3, back, 0.9, 0.4, 0.75, tail, "CarTail")
                # Long-exposure streak behind the car
                seg(back - sign * rng.uniform(8, 22), back, 0.2, 0.5, 0.6, trail_r, "Trail")
                seg(front, front + sign * rng.uniform(4, 10), 0.2, 0.45, 0.55, trail_w, "Trail")

    # Street glow far below and the haze that carries the neon into the air
    glow = mat_emit("StreetGlow", (1.0, 0.35, 0.25), 0.35)
    box("Street", (-900, -900, STREET_Z - 1), (900, 900, STREET_Z), glow)
    fog = bpy.data.materials.new("Haze")
    fog.use_nodes = True
    nt = fog.node_tree
    nt.nodes.clear()
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    vol = nt.nodes.new("ShaderNodeVolumePrincipled")
    vol.inputs["Color"].default_value = (0.55, 0.7, 1.0, 1)
    vol.inputs["Density"].default_value = 0.0016
    vol.inputs["Anisotropy"].default_value = 0.35
    nt.links.new(vol.outputs[0], out.inputs["Volume"])
    # Only outside the glass: the air in the room stays clear
    for direction in directions:
        if direction == "front":
            haze = box("Haze", (-900, -900, STREET_Z), (900, -0.6, 450), fog)
        elif direction == "left":
            haze = box("Haze", (-900, -900, STREET_Z), (-RW / 2 - 0.6, 900, 450), fog)
        else:
            haze = box("Haze", (RW / 2 + 0.6, -900, STREET_Z), (900, 900, 450), fog)
    return haze


# ── Room ───────────────────────────────────────────────────────────

def build_room(variant):
    """Returns the directions in which the room has glass."""
    wall = mat_surface("Wall", (0.03, 0.033, 0.04), 0.55)
    panel = mat_surface("Panel", (0.055, 0.058, 0.07), 0.4, 0.3)
    floor = mat_surface("Floor", (0.02, 0.02, 0.024), 0.12)
    ceil = mat_surface("Ceiling", (0.022, 0.022, 0.026), 0.6)
    metal = mat_surface("Frame", (0.05, 0.05, 0.055), 0.3, 1.0)
    glass = mat_glass("Glass")
    fabric = mat_surface("Fabric", (0.09, 0.1, 0.13), 0.9)
    sheet = mat_surface("Sheet", (0.32, 0.33, 0.37), 0.85)
    wood = mat_surface("Wood", (0.07, 0.045, 0.03), 0.45)
    strip_c = mat_emit("StripCyan", CYAN, 14.0)
    strip_m = mat_emit("StripMagenta", MAGENTA, 12.0)
    strip_a = mat_emit("StripAmber", AMBER, 6.0)

    glazed = {"bay": ["front"], "capsule": ["right"], "corner": ["front", "right"]}[variant]
    hw = RW / 2
    t = 0.2

    box("Floor", (-hw - t, -t, -0.2), (hw + t, RD + t, 0.0), floor)
    box("Ceiling", (-hw - t, -t, RH), (hw + t, RD + t, RH + 0.2), ceil)
    box("Back", (-hw - t, RD, 0), (hw + t, RD + t, RH), wall)

    def glazing(direction):
        sill, head = 0.0, RH
        if direction == "front":
            box("Glass", (-hw, -0.03, sill), (hw, 0.0, head), glass)
            n = 4
            for i in range(n + 1):
                x = -hw + RW * i / n
                box("Mullion", (x - 0.03, -0.08, 0), (x + 0.03, 0.04, RH), metal)
            box("Sill", (-hw, -0.1, 0), (hw, 0.06, 0.06), metal)
            box("Head", (-hw, -0.1, RH - 0.1), (hw, 0.06, RH), metal)
        else:
            s = -1 if direction == "left" else 1
            x = s * hw
            box("Glass", (min(x, x + s * 0.03), 0.0, sill), (max(x, x + s * 0.03), RD, head), glass)
            n = 4
            for i in range(n + 1):
                y = RD * i / n
                box("Mullion", (x - 0.06, y - 0.03, 0), (x + 0.06, y + 0.03, RH), metal)
            box("Sill", (x - 0.08, 0, 0), (x + 0.08, RD, 0.06), metal)
            box("Head", (x - 0.08, 0, RH - 0.1), (x + 0.08, RD, RH), metal)

    for direction in ("front", "left", "right"):
        if direction in glazed:
            glazing(direction)
        elif direction == "front":
            box("FrontWall", (-hw - t, -t, 0), (hw + t, 0, RH), wall)
            # Ribbed panelling behind the screen
            for i in range(14):
                x = -hw + 0.25 + i * (RW - 0.5) / 13
                box("Rib", (x - 0.04, 0.0, 0.1), (x + 0.04, 0.05, RH - 0.1), panel)
        else:
            s = -1 if direction == "left" else 1
            x = s * hw
            box("SideWall", (min(x, x + s * t), 0, 0), (max(x, x + s * t), RD, RH), wall)
            for i in range(3):
                y0 = 0.4 + i * 2.0
                box("SidePanel", (x - s * 0.04 if s > 0 else x, y0, 0.3),
                    (x if s > 0 else x + 0.04, y0 + 1.8, RH - 0.3), panel)

    # Light lines: ceiling cove and floor wash
    box("CoveL", (-hw + 0.05, 0.2, RH - 0.06), (-hw + 0.09, RD - 0.2, RH - 0.03), strip_c)
    box("CoveR", (hw - 0.09, 0.2, RH - 0.06), (hw - 0.05, RD - 0.2, RH - 0.03), strip_m)
    box("CoveB", (-hw + 0.3, RD - 0.09, RH - 0.06), (hw - 0.3, RD - 0.05, RH - 0.03), strip_a)

    # Bed on a floating platform against the back wall, lit from underneath
    bx0, bx1, by0, by1 = -1.25, 1.25, RD - 2.6, RD - 0.15
    box("Platform", (bx0 - 0.35, by0 - 0.35, 0.16), (bx1 + 0.35, by1, 0.34), wood)
    box("PlatformGlow", (bx0 - 0.25, by0 - 0.25, 0.12), (bx1 + 0.25, by1, 0.15), strip_c)
    box("Mattress", (bx0, by0, 0.34), (bx1, by1 - 0.05, 0.6), sheet)
    box("Duvet", (bx0 - 0.03, by0 - 0.03, 0.56), (bx1 + 0.03, by0 + 1.5, 0.66), fabric)
    box("Headboard", (bx0 - 0.35, by1 - 0.12, 0.34), (bx1 + 0.35, by1, 1.45), panel)
    box("HeadGlow", (bx0 - 0.3, by1 - 0.14, 1.45), (bx1 + 0.3, by1 - 0.1, 1.48), strip_a)
    for px in (-0.62, 0.62):
        box("Pillow", (px - 0.42, by1 - 0.75, 0.6), (px + 0.42, by1 - 0.2, 0.76), sheet)
    # Bedside shelves and a low bench under the glass
    for s in (-1, 1):
        box("Shelf", (s * 1.75 - 0.3, RD - 0.6, 0.45), (s * 1.75 + 0.3, RD - 0.15, 0.5), wood)
        box("Lamp", (s * 1.75 - 0.05, RD - 0.4, 0.5), (s * 1.75 + 0.05, RD - 0.3, 0.78), strip_a)
    if "front" in glazed:
        box("Bench", (hw - 2.2, 0.3, 0.0), (hw - 0.4, 0.8, 0.34), wood)
        box("BenchPad", (hw - 2.2, 0.3, 0.34), (hw - 0.4, 0.8, 0.41), fabric)
    return glazed


def add_screen(variant):
    """Stand-in for the film: a glowing picture where the app would put the screen."""
    mat = bpy.data.materials.new("Picture")
    mat.use_nodes = True
    nt = mat.node_tree
    nt.nodes.clear()
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    em = nt.nodes.new("ShaderNodeEmission")
    grad = nt.nodes.new("ShaderNodeTexGradient")
    ramp = nt.nodes.new("ShaderNodeValToRGB")
    ramp.color_ramp.elements[0].color = (0.9, 0.35, 0.1, 1)
    ramp.color_ramp.elements[1].color = (0.1, 0.35, 0.9, 1)
    tc = nt.nodes.new("ShaderNodeTexCoord")
    nt.links.new(tc.outputs["Generated"], grad.inputs["Vector"])
    nt.links.new(grad.outputs["Fac"], ramp.inputs["Fac"])
    nt.links.new(ramp.outputs["Color"], em.inputs["Color"])
    em.inputs["Strength"].default_value = 0.7
    nt.links.new(em.outputs[0], out.inputs["Surface"])
    frame = mat_emit("HoloEdge", CYAN, 6.0)
    w, h = (3.0, 1.26) if variant != "capsule" else (4.0, 1.68)
    y = 0.75 if variant != "capsule" else 0.07
    z0 = 1.0
    box("Picture", (-w / 2, y, z0), (w / 2, y + 0.01, z0 + h), mat)
    e = 0.012
    for lo, hi in [((-w / 2 - e, y, z0 - e), (w / 2 + e, y + 0.012, z0)),
                   ((-w / 2 - e, y, z0 + h), (w / 2 + e, y + 0.012, z0 + h + e)),
                   ((-w / 2 - e, y, z0), (-w / 2, y + 0.012, z0 + h)),
                   ((w / 2, y, z0), (w / 2 + e, y + 0.012, z0 + h))]:
        box("HoloEdge", lo, hi, frame)


# ── Wall displays: energy swords, katanas, sidearms ────────────────

def rbox(name, centre, size, rot, mat):
    """Box given by centre, full size and Euler rotation (radians)."""
    bpy.ops.mesh.primitive_cube_add(size=1, location=centre, rotation=rot)
    obj = bpy.context.active_object
    obj.name = name
    obj.scale = size
    obj.data.materials.append(mat)
    return obj


def cyl(name, centre, radius, length, rot, mat, verts=20):
    """Cylinder along its local Z, turned by Euler rotation `rot`."""
    bpy.ops.mesh.primitive_cylinder_add(vertices=verts, radius=radius, depth=length,
                                        location=centre, rotation=rot)
    obj = bpy.context.active_object
    obj.name = name
    obj.data.materials.append(mat)
    bpy.ops.object.shade_smooth()
    return obj


class WallFrame:
    """Local frame of a wall: u along it, v up, n out into the room."""

    def __init__(self, origin, u, n):
        self.o, self.u, self.n = Vector(origin), Vector(u), Vector(n)
        self.yaw = math.atan2(self.u.y, self.u.x)

    def p(self, u, v, n=0.0):
        return self.o + self.u * u + Vector((0, 0, v)) + self.n * n

    def box(self, name, u, v, n, su, sv, sn, mat, roll=0.0):
        """Box of size (su along wall, sv up, sn out), rolled about the wall normal."""
        obj = rbox(name, self.p(u, v, n), (su, sn, sv), (0, 0, self.yaw), mat)
        if roll:
            obj.rotation_euler.rotate_axis("Y", roll)
        return obj

    def rod(self, name, u, v, n, radius, length, mat, roll=0.0):
        """Cylinder lying in the wall plane: vertical at roll 0, tilting with roll."""
        obj = cyl(name, self.p(u, v, n), radius, length, (0, 0, self.yaw), mat)
        if roll:
            obj.rotation_euler.rotate_axis("Y", roll)
        return obj

    def pin(self, name, u, v, n, radius, length, mat):
        """Cylinder sticking straight out of the wall."""
        obj = cyl(name, self.p(u, v, n), radius, length, (0, 0, self.yaw), mat, verts=12)
        obj.rotation_euler.rotate_axis("X", math.pi / 2)
        return obj


def backlit_panel(wall, u, v, w, h, color, mats):
    """Recessed display bay: dark back, glowing rim, thin frame."""
    wall.box("BayBack", u, v, 0.012, w, h, 0.02, mats["bay"])
    e = 0.012
    for du, dv, su, sv in [(0, h / 2, w, e), (0, -h / 2, w, e), (w / 2, 0, e, h), (-w / 2, 0, e, h)]:
        wall.box("BayRim", u + du, v + dv, 0.03, su + (e if sv == e else 0), sv, 0.012,
                 mat_emit("BayRim", color, 5.0))
    f = 0.03
    for du, dv, su, sv in [(0, h / 2 + f, w + 2 * f, f), (0, -h / 2 - f, w + 2 * f, f),
                           (w / 2 + f, 0, f, h + 2 * f), (-w / 2 - f, 0, f, h + 2 * f)]:
        wall.box("BayFrame", u + du, v + dv, 0.035, su, sv, 0.07, mats["frame"])


def energy_sword(wall, u, v, color, mats, length=0.92):
    """Hilt with a blade of light, hung upright on two clips. `v` is the bottom of the hilt."""
    hilt = 0.27
    wall.rod("Hilt", u, v + hilt / 2, 0.075, 0.019, hilt, mats["steel"])
    for k in (0.04, 0.1, 0.2):
        wall.rod("HiltRing", u, v + k, 0.075, 0.023, 0.018, mats["black"])
    wall.rod("Emitter", u, v + hilt + 0.012, 0.075, 0.026, 0.03, mats["brass"])
    wall.box("Switch", u, v + 0.15, 0.097, 0.012, 0.035, 0.008, mat_emit("Switch", color, 6.0))
    wall.rod("Blade", u, v + hilt + 0.03 + length / 2, 0.075, 0.0115, length,
             mat_emit("Blade", color, 34.0))
    wall.rod("BladeCore", u, v + hilt + 0.03 + length / 2, 0.075, 0.006, length + 0.004,
             mat_emit("BladeCore", (1, 1, 1), 60.0))
    for k in (0.07, hilt + 0.03 + length * 0.75):
        wall.pin("Clip", u, v + k, 0.04, 0.008, 0.07, mats["black"])


def katana(wall, u, v, mats, wrap, flip=False):
    """Sheathed sword and its bare blade above it on a two-arm rack, centred on (u, v)."""
    s = -1 if flip else 1
    blade_len, grip_len, segs = 0.72, 0.27, 9
    sag = 0.03  # depth of the curve
    for row, bare in ((0.07, True), (-0.07, False)):
        # Blade or scabbard as a shallow arc of short segments
        for i in range(segs):
            t0, t1 = i / segs, (i + 1) / segs
            tm = (t0 + t1) / 2
            x = s * (-0.36 + grip_len / 2 + blade_len * tm - 0.1)
            dip = sag * (1 - (2 * tm - 1) ** 2)
            slope = -s * sag * 4 * (2 * tm - 1) / blade_len
            if bare:
                wall.box("Blade", u + x, v + row - dip + sag, 0.085, blade_len / segs + 0.004,
                         0.028 - 0.012 * tm, 0.005, mats["blade"], roll=math.atan(slope))
            else:
                wall.box("Scabbard", u + x, v + row - dip + sag, 0.085, blade_len / segs + 0.004,
                         0.036, 0.016, mats["lacquer"], roll=math.atan(slope))
        gx = s * (-0.36 + grip_len / 2 - 0.1 - 0.02)
        wall.box("Grip", u + gx, v + row + sag * 0.15, 0.085, grip_len, 0.03, 0.02, mats["black"],
                 roll=s * 0.05)
        for k in range(6):
            wall.box("Wrap", u + gx + s * (-grip_len / 2 + 0.03 + k * 0.042), v + row + sag * 0.15,
                     0.096, 0.012, 0.026, 0.002, wrap, roll=0.5)
        wall.box("Guard", u + gx + s * (grip_len / 2 + 0.004), v + row + sag * 0.1, 0.085,
                 0.008, 0.07, 0.06, mats["brass"])
    for du in (-0.26, 0.26):
        wall.box("RackArm", u + du, v - 0.03, 0.05, 0.03, 0.3, 0.1, mats["wood"])
        for row in (0.045, -0.095):
            wall.box("RackHook", u + du, v + row, 0.1, 0.03, 0.02, 0.04, mats["wood"])


def pistol(wall, u, v, mats, glow, flip=False):
    s = -1 if flip else 1
    wall.box("Slide", u, v + 0.03, 0.075, 0.2, 0.038, 0.03, mats["gun"])
    wall.box("Frame", u - s * 0.01, v + 0.002, 0.075, 0.16, 0.024, 0.026, mats["black"])
    wall.box("Barrel", u + s * 0.115, v + 0.032, 0.075, 0.04, 0.022, 0.02, mats["steel"])
    wall.box("Grip", u - s * 0.07, v - 0.055, 0.075, 0.045, 0.1, 0.028, mats["black"], roll=s * 0.22)
    wall.box("Guard", u - s * 0.02, v - 0.03, 0.075, 0.06, 0.008, 0.012, mats["black"])
    wall.box("Sight", u + s * 0.06, v + 0.054, 0.075, 0.06, 0.008, 0.012, mats["steel"])
    wall.box("Cell", u + s * 0.02, v + 0.03, 0.092, 0.07, 0.01, 0.004, mat_emit("Cell", glow, 12.0))
    for du in (-0.05, 0.07):
        wall.pin("Peg", u + s * du, v - 0.012, 0.04, 0.006, 0.07, mats["steel"])


def rifle(wall, u, v, mats, glow, flip=False):
    s = -1 if flip else 1
    wall.box("Receiver", u, v, 0.08, 0.34, 0.07, 0.04, mats["gun"])
    wall.box("Handguard", u + s * 0.3, v + 0.005, 0.08, 0.28, 0.052, 0.036, mats["black"])
    wall.box("Barrel", u + s * 0.52, v + 0.012, 0.08, 0.2, 0.02, 0.02, mats["steel"])
    wall.box("Muzzle", u + s * 0.63, v + 0.012, 0.08, 0.05, 0.034, 0.032, mats["black"])
    wall.box("Stock", u - s * 0.3, v - 0.012, 0.08, 0.28, 0.06, 0.034, mats["black"], roll=-s * 0.06)
    wall.box("Butt", u - s * 0.445, v - 0.03, 0.08, 0.03, 0.11, 0.036, mats["gun"])
    wall.box("Grip", u - s * 0.1, v - 0.085, 0.08, 0.045, 0.11, 0.03, mats["black"], roll=s * 0.25)
    wall.box("Mag", u + s * 0.05, v - 0.09, 0.08, 0.055, 0.13, 0.028, mats["gun"], roll=-s * 0.1)
    wall.box("Rail", u + s * 0.1, v + 0.042, 0.08, 0.42, 0.012, 0.024, mats["steel"])
    wall.box("Scope", u + s * 0.02, v + 0.075, 0.08, 0.2, 0.04, 0.036, mats["black"])
    wall.box("Lens", u + s * 0.122, v + 0.075, 0.08, 0.004, 0.03, 0.028, mat_emit("Lens", glow, 8.0))
    wall.box("Cell", u + s * 0.3, v + 0.006, 0.1, 0.2, 0.008, 0.004, mat_emit("CellR", glow, 12.0))
    for du in (-0.28, 0.4):
        wall.pin("Peg", u + s * du, v - 0.04, 0.04, 0.007, 0.08, mats["steel"])


def enlarged(pivot, k, build):
    """Run `build` and scale everything it creates by `k` about `pivot`."""
    before = set(bpy.data.objects)
    build()
    pivot = Vector(pivot)
    for obj in set(bpy.data.objects) - before:
        obj.location = pivot + (obj.location - pivot) * k
        obj.scale = obj.scale * k


def build_weapon_displays():
    """Collector's walls for the capsule room: blades either side of the screen, guns on the side wall."""
    mats = {
        "bay": mat_surface("BayBack", (0.012, 0.013, 0.017), 0.7),
        "frame": mat_surface("BayFrame", (0.06, 0.06, 0.07), 0.3, 1.0),
        "steel": mat_surface("Steel", (0.55, 0.56, 0.6), 0.22, 1.0),
        "blade": mat_surface("BladeSteel", (0.8, 0.82, 0.85), 0.08, 1.0),
        "brass": mat_surface("Brass", (0.75, 0.52, 0.2), 0.3, 1.0),
        "black": mat_surface("MatteBlack", (0.012, 0.012, 0.014), 0.55),
        "gun": mat_surface("Gunmetal", (0.3, 0.32, 0.36), 0.3, 1.0),
        "lacquer": mat_surface("Lacquer", (0.05, 0.004, 0.006), 0.12),
        "wood": mat_surface("RackWood", (0.05, 0.03, 0.018), 0.45),
    }
    hw = RW / 2
    front = WallFrame((0, 0.05, 0), (-1, 0, 0), (0, 1, 0))   # u grows toward the viewer's right
    side = WallFrame((-hw + 0.04, 0, 0), (0, -1, 0), (1, 0, 0))  # the solid wall, u toward the screen

    # Left of the screen (window side): three energy swords in a tall bay
    backlit_panel(front, -2.72, 1.72, 1.0, 1.7, VIOLET, mats)
    for du, color in ((-0.3, CYAN), (0.0, MAGENTA), (0.3, AMBER)):
        energy_sword(front, -2.72 + du, 1.06, color, mats)

    # Right of the screen: three katanas on racks, one above the other
    backlit_panel(front, 2.72, 1.72, 1.0, 1.7, AMBER, mats)
    wraps = [mat_surface("WrapRed", (0.45, 0.02, 0.03), 0.8),
             mat_surface("WrapWhite", (0.6, 0.6, 0.58), 0.8),
             mat_surface("WrapTeal", (0.02, 0.3, 0.33), 0.8)]
    for i, wrap in enumerate(wraps):
        katana(front, 2.72, 2.22 - i * 0.5, mats, wrap, flip=(i == 1))
    area_light("KatanaSpot", front.p(2.72, 2.75, 0.5), (0, -0.55, -1), 12.0, (1.0, 0.85, 0.65), 0.5, 0.1)

    # Solid side wall: an armoury panel, two long guns over four sidearms
    backlit_panel(side, -1.75, 1.72, 2.6, 1.7, CYAN, mats)
    k = 1.55
    enlarged(side.p(-1.75, 2.22, 0.04), k, lambda: rifle(side, -1.75, 2.22, mats, CYAN))
    enlarged(side.p(-1.75, 1.74, 0.04), k, lambda: rifle(side, -1.75, 1.74, mats, MAGENTA, flip=True))
    for i, glow in enumerate((AMBER, CYAN, MAGENTA, TEAL)):
        u = -2.65 + i * 0.6
        enlarged(side.p(u, 1.2, 0.04), k, lambda u=u, glow=glow, i=i: pistol(side, u, 1.2, mats, glow, flip=(i >= 2)))
    area_light("ArmourySpot", side.p(-1.75, 2.85, 0.7), (-0.6, 0, -1), 30.0, (0.8, 0.9, 1.0), 2.2, 0.12)


# ── Scene ──────────────────────────────────────────────────────────

CAMERAS = {
    # eye, target, lens
    "bay": ((0.0, RD - 1.15, 1.28), (0.0, 0.0, 1.45), 17),
    "capsule": ((-1.3, RD - 1.15, 1.28), (1.5, 0.6, 1.4), 16),
    "corner": ((-1.2, RD - 1.15, 1.28), (1.6, 0.3, 1.4), 16),
    # Same room as "capsule", seen from the window side toward the armoury wall
    "capsule_wall": ((1.6, 3.6, 1.45), (-3.5, 1.75, 1.65), 20),
    # Close on the blades either side of the screen
    "capsule_blades": ((0.0, 3.0, 1.5), (0.0, 0.0, 1.75), 15),
}


def reset():
    bpy.ops.wm.read_factory_settings(use_empty=True)
    sc = bpy.context.scene
    world = bpy.data.worlds.new("Night")
    sc.world = world
    world.use_nodes = True
    bg = world.node_tree.nodes["Background"]
    bg.inputs["Color"].default_value = (0.004, 0.007, 0.016, 1)
    bg.inputs["Strength"].default_value = 1.0
    sc.render.engine = "CYCLES"
    try:
        prefs = bpy.context.preferences.addons["cycles"].preferences
        for kind in ("OPTIX", "CUDA"):
            prefs.compute_device_type = kind
            prefs.get_devices()
            gpus = [d for d in prefs.devices if d.type == kind]
            if gpus:
                for d in prefs.devices:
                    d.use = d.type == kind
                sc.cycles.device = "GPU"
                log(f"GPU: {kind} {gpus[0].name}")
                break
    except Exception as e:  # noqa: BLE001
        log(f"GPU unavailable ({e}); rendering on CPU")
    return sc


def render(view, samples, res, out_dir):
    variant = "capsule" if view.startswith("capsule") else view
    t0 = time.time()
    sc = reset()
    rng = random.Random({"bay": 11, "capsule": 23, "corner": 37}[variant])
    glazed = build_room(variant)
    build_city(rng, glazed)
    add_screen(variant)
    if variant == "capsule":
        build_weapon_displays()
    # A soft fill so the furniture reads; the room is otherwise lit by its strips and the city
    area_light("Fill", (0, RD - 2.5, RH - 0.15), (0, 0, -1), 14.0, (0.75, 0.85, 1.0), 2.5, 2.5)

    eye, target, lens = CAMERAS[view]
    cam_data = bpy.data.cameras.new("Cam")
    cam_data.lens = lens
    cam_data.clip_end = 2000
    cam = bpy.data.objects.new("Cam", cam_data)
    cam.location = eye
    cam.rotation_euler = (Vector(target) - Vector(eye)).to_track_quat("-Z", "Y").to_euler()
    sc.collection.objects.link(cam)
    sc.camera = cam

    sc.cycles.samples = samples
    sc.cycles.use_denoising = True
    sc.cycles.volume_bounces = 1
    sc.cycles.max_bounces = 6
    sc.view_settings.view_transform = "Filmic" if "Filmic" in [
        i.identifier for i in type(sc.view_settings).bl_rna.properties["view_transform"].enum_items
    ] else "AgX"
    sc.view_settings.exposure = 0.9
    sc.render.resolution_x, sc.render.resolution_y = res
    sc.render.image_settings.file_format = "PNG"
    os.makedirs(out_dir, exist_ok=True)
    sc.render.filepath = os.path.join(out_dir, f"chambre_{view}.png")
    bpy.ops.render.render(write_still=True)
    log(f"Rendered {sc.render.filepath} ({time.time() - t0:.1f}s)")


def main():
    a = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
    o = {"variant": "all", "samples": 96, "res": (1280, 720), "out": OUT_DIR}
    i = 0
    while i < len(a):
        if a[i] == "--variant":
            o["variant"] = a[i + 1]; i += 2
        elif a[i] == "--samples":
            o["samples"] = int(a[i + 1]); i += 2
        elif a[i] == "--res":
            w, h = a[i + 1].lower().split("x"); o["res"] = (int(w), int(h)); i += 2
        elif a[i] == "--out":
            o["out"] = a[i + 1]; i += 2
        else:
            i += 1
    variants = ["bay", "capsule", "corner"] if o["variant"] == "all" else [o["variant"]]
    for v in variants:
        render(v, o["samples"], o["res"], o["out"])


if __name__ == "__main__":
    main()
