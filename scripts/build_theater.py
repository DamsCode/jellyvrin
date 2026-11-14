# ABOUTME: Procedurally builds the Multiplex theater (v2), previews it, bakes 4K atlases, exports the unlit GLB.
# ABOUTME: Self-contained: run from an EMPTY Blender session; does not read cinema_standard_multiplex.blend.
"""
Blender script: build + preview + bake + export the v2 Multiplex environment.

    blender --background --factory-startup --python scripts/build_theater.py -- [args]

Args (after "--"):
    --preview A,B,..   Render live-Cycles previews for the named views
                       (screen, left, right, back, up, aisle, wide)
    --res WxH          Preview resolution (default 1280x720)
    --samples N        Preview samples (default 64)
    --bake             Bake the lightmap atlases and export the GLB
    --bake-samples N   Bake samples (default 384)
    --atlas-scale F    Multiply atlas sizes (0.25 = quick test bake)
    --verify A,B,..    After baking, re-import the GLB and render it UNLIT for
                       the named views (faithful proxy of the on-device look)
    --out DIR          Where previews / verify renders go
    --save-blend       Save assets/cinema_multiplex_v2.blend for inspection
    --movie            House lights down: writes cinema_multiplex_movie.glb and *_movie atlases
    --movie-dim F      With --movie: darker still, F times the first movie brightness (0.45 for the current look)

Coordinate conventions are inherited from the v1 model so the app's seat
positions (TheaterExperiences.kt) and GLB placement (TheaterLayout.kt) stay valid:
    screen wall at Y=0, room extends +Y to 30 m, X in [-9, 9], Z up, ceiling at 10 m.
    Row k has its cushion front edge at Y = 5.0 + 1.07 k, floor height 0.2275 k.

The app renders the GLB with UNLIT_SHADER: one baseColorTexture per material,
sampled on UV0. So every surface is baked (albedo x lighting) into one of four
atlases and each mesh keeps a single UV set.
"""

import bpy
import bmesh
import math
import os
import shutil
import sys
import time

from mathutils import Matrix, Vector

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
ASSET_DIR = os.path.normpath(os.path.join(SCRIPT_DIR, "..", "assets"))
ATLAS_DIR = os.path.join(ASSET_DIR, "theater_v2")
GLB_OUTPUT = os.path.join(ASSET_DIR, "cinema_multiplex.glb")
APP_GLB = os.path.normpath(os.path.join(
    SCRIPT_DIR, "..", "app", "src", "main", "assets", "cinema_multiplex.glb"))

# ── Room constants (v1-compatible) ─────────────────────────────────
HALF_W = 9.0
DEPTH = 30.0
CEIL = 10.0
ROW0_Y = 5.0          # cushion front edge of row 0
PITCH = 1.07          # row-to-row distance
RISE = 0.2275         # floor rise per row (12 degree rake)
NROWS = 19            # v1 had 14 rows + an empty ramp; v2 seats the ramp too
TREAD0 = ROW0_Y - 0.57            # where tread k=1 would start minus one pitch
TOP_H = NROWS * RISE              # rear cross-aisle height
TOP_Y = TREAD0 + PITCH * NROWS    # rear cross-aisle start
SEAT_PITCH_X = 0.6083
SEATS_PER_ROW = 21                # one central block; the middle seat is on the screen axis
COVE_Z = 9.25                     # underside of the perimeter cove fascia

# 14 m x 5.86 m (2.39:1). The frame is built for a picture from 1 m up; the app lowers the picture
# 10 cm (TheaterExperiences.kt "Multiplex": screenBottomM), over the frame's black bottom band.
SCREEN_HALF_W = 7.0
SCREEN_Z0, SCREEN_Z1 = 1.0, 6.86

# The screen is a cylinder (app: screen width x SCREEN_CURVE_RADIUS_RATIO = 14 x 1.5 m), concave
# toward the audience, whose middle is at the screen position. The whole screen wall follows it,
# so that the picture's edges meet the wall instead of floating in front of a flat one.
CURVE_R = 21.0
CURVE_STEP = 0.25                 # metres of wall per facet
FRAME = 0.15                      # the black frame around the picture


def sag(x):
    """How far the screen wall stands toward the audience at sideways position x."""
    return CURVE_R - math.sqrt(CURVE_R * CURVE_R - x * x)


# Atlas name -> pixel size
ATLASES = {"Walls": 4096, "Floor": 4096, "Seats": 4096, "Ceiling": 2048}


def log(msg):
    print(f"[theater] {msg}", flush=True)


def tread_y(k):
    """Y where tread k starts (k >= 1)."""
    return TREAD0 + PITCH * k


def rake(y):
    """Continuous rake line used by wall dressing (always >= the stepped floor)."""
    return max(0.0, min(TOP_H, (y - TREAD0) * RISE / PITCH))


def floor_at(y):
    if y < tread_y(1):
        return 0.0
    return min(NROWS, int((y - TREAD0) / PITCH)) * RISE


# ── Geometry accumulator ───────────────────────────────────────────

class Geo:
    """Collects polygons for one bake group (= one mesh object, one atlas)."""

    def __init__(self, name):
        self.name = name
        self.v, self.f, self.m, self.sm = [], [], [], []
        self.mat_names = []

    def _mi(self, mat):
        if mat not in self.mat_names:
            self.mat_names.append(mat)
        return self.mat_names.index(mat)

    def poly(self, pts, mat, hint=None, smooth=False):
        pts = [Vector(p) for p in pts]
        if hint is not None:
            n = (pts[1] - pts[0]).cross(pts[2] - pts[0])
            if n.dot(Vector(hint)) < 0:
                pts.reverse()
        base = len(self.v)
        self.v.extend(p[:] for p in pts)
        self.f.append(tuple(range(base, base + len(pts))))
        self.m.append(self._mi(mat))
        self.sm.append(smooth)

    def box(self, mn, mx, mat, faces="xXyYzZ", over=None):
        """Axis-aligned box. `faces` picks sides (lowercase = min side);
        `over` maps a side letter to a different material."""
        x0, y0, z0 = mn
        x1, y1, z1 = mx
        defs = {
            "x": ([(x0, y0, z0), (x0, y1, z0), (x0, y1, z1), (x0, y0, z1)], (-1, 0, 0)),
            "X": ([(x1, y0, z0), (x1, y1, z0), (x1, y1, z1), (x1, y0, z1)], (1, 0, 0)),
            "y": ([(x0, y0, z0), (x1, y0, z0), (x1, y0, z1), (x0, y0, z1)], (0, -1, 0)),
            "Y": ([(x0, y1, z0), (x1, y1, z0), (x1, y1, z1), (x0, y1, z1)], (0, 1, 0)),
            "z": ([(x0, y0, z0), (x1, y0, z0), (x1, y1, z0), (x0, y1, z0)], (0, 0, -1)),
            "Z": ([(x0, y0, z1), (x1, y0, z1), (x1, y1, z1), (x0, y1, z1)], (0, 0, 1)),
        }
        over = over or {}
        for key in faces:
            pts, n = defs[key]
            self.poly(pts, over.get(key, mat), n)

    def curved_box(self, x0, x1, z0, z1, d0, d1, mat, faces="YzZ", over=None):
        """A strip that follows the screen wall's curve, from depth d0 to d1 in front of it.

        `faces`: Y front, z bottom, Z top, x / X the two ends (flat).
        """
        over = over or {}
        n = max(1, round(abs(x1 - x0) / CURVE_STEP))
        xs = [x0 + (x1 - x0) * i / n for i in range(n + 1)]
        for xa, xb in zip(xs, xs[1:]):
            sa, sb = sag(xa), sag(xb)
            if "Y" in faces:
                self.poly([(xa, sa + d1, z0), (xb, sb + d1, z0), (xb, sb + d1, z1), (xa, sa + d1, z1)],
                          over.get("Y", mat), (0, 1, 0))
            if "Z" in faces:
                self.poly([(xa, sa + d0, z1), (xb, sb + d0, z1), (xb, sb + d1, z1), (xa, sa + d1, z1)],
                          over.get("Z", mat), (0, 0, 1))
            if "z" in faces:
                self.poly([(xa, sa + d0, z0), (xb, sb + d0, z0), (xb, sb + d1, z0), (xa, sa + d1, z0)],
                          over.get("z", mat), (0, 0, -1))
        if "x" in faces:
            s = sag(x0)
            self.poly([(x0, s + d0, z0), (x0, s + d1, z0), (x0, s + d1, z1), (x0, s + d0, z1)],
                      over.get("x", mat), (-1, 0, 0))
        if "X" in faces:
            s = sag(x1)
            self.poly([(x1, s + d0, z0), (x1, s + d1, z0), (x1, s + d1, z1), (x1, s + d0, z1)],
                      over.get("X", mat), (1, 0, 0))

    def curved_wall(self, x0, x1, z0, z1, d, mat):
        """A single surface on the screen wall's curve (depth d in front of it), facing the audience."""
        self.curved_box(x0, x1, z0, z1, d, d, mat, faces="Y")

    def inst(self, proto, off, flip_x=False):
        """Append a prototype (verts, faces, mats, smooth) translated by `off`."""
        pv, pf, pm, ps = proto
        base = len(self.v)
        ox, oy, oz = off
        sx = -1.0 if flip_x else 1.0
        self.v.extend((sx * x + ox, y + oy, z + oz) for x, y, z in pv)
        for face, mat, smooth in zip(pf, pm, ps):
            idx = [base + i for i in face]
            if flip_x:
                idx.reverse()
            self.f.append(tuple(idx))
            self.m.append(self._mi(mat))
            self.sm.append(smooth)

    def build(self, materials):
        mesh = bpy.data.meshes.new(self.name)
        mesh.from_pydata(self.v, [], self.f)
        for name in self.mat_names:
            mesh.materials.append(materials[name])
        mesh.polygons.foreach_set("material_index", self.m)
        mesh.polygons.foreach_set("use_smooth", self.sm)
        mesh.update()
        # Weld coincident verts so smooth-shaded strips (curtains) interpolate.
        bm = bmesh.new()
        bm.from_mesh(mesh)
        bmesh.ops.remove_doubles(bm, verts=bm.verts, dist=1e-5)
        bm.to_mesh(mesh)
        bm.free()
        mesh.update()
        obj = bpy.data.objects.new(self.name, mesh)
        bpy.context.scene.collection.objects.link(obj)
        log(f"  {self.name}: {len(mesh.vertices)} verts, {len(mesh.polygons)} polys, "
            f"{sum(len(p.vertices) - 2 for p in mesh.polygons)} tris")
        return obj


def rbox_proto(mn, mx, r, seg, mat, rot_x_deg=0.0, offset=(0, 0, 0), mat_back=None):
    """Rounded box prototype. Optional rotation about X (around the box's min
    corner) then translation. `mat_back` is applied to faces facing +Y."""
    bm = bmesh.new()
    bmesh.ops.create_cube(bm, size=1.0)
    dims = Vector(mx) - Vector(mn)
    centre = (Vector(mx) + Vector(mn)) / 2
    bmesh.ops.scale(bm, vec=dims, verts=bm.verts)
    bmesh.ops.translate(bm, vec=centre, verts=bm.verts)
    if r > 0:
        bmesh.ops.bevel(bm, geom=list(bm.edges), offset=r, segments=seg,
                        affect="EDGES", profile=0.5)
    xf = Matrix.Translation(Vector(offset)) @ Matrix.Rotation(math.radians(rot_x_deg), 4, "X")
    bmesh.ops.transform(bm, matrix=xf, verts=bm.verts)
    bm.normal_update()
    bm.verts.ensure_lookup_table()
    verts = [v.co[:] for v in bm.verts]
    faces, mats, smooth = [], [], []
    for f in bm.faces:
        faces.append(tuple(v.index for v in f.verts))
        mats.append(mat_back if (mat_back and f.normal.y > 0.35) else mat)
        smooth.append(False)
    bm.free()
    return verts, faces, mats, smooth


def merge_protos(*protos):
    v, f, m, s = [], [], [], []
    for pv, pf, pm, ps in protos:
        base = len(v)
        v.extend(pv)
        f.extend(tuple(base + i for i in face) for face in pf)
        m.extend(pm)
        s.extend(ps)
    return v, f, m, s


def geo_to_proto(g):
    return g.v, g.f, [g.mat_names[i] for i in g.m], g.sm


# ── Materials ──────────────────────────────────────────────────────

def _new_mat(name):
    mat = bpy.data.materials.new(name)
    mat.use_nodes = True
    nt = mat.node_tree
    bsdf = nt.nodes.get("Principled BSDF")
    bsdf.inputs["Roughness"].default_value = 1.0
    bsdf.inputs["Metallic"].default_value = 0.0
    if "Specular IOR Level" in bsdf.inputs:
        bsdf.inputs["Specular IOR Level"].default_value = 0.0
    return mat, nt, bsdf


def mat_flat(name, color):
    mat, _nt, bsdf = _new_mat(name)
    bsdf.inputs["Base Color"].default_value = (*color, 1.0)
    return mat


def mat_emit(name, color, strength, base=(0.0, 0.0, 0.0)):
    mat, _nt, bsdf = _new_mat(name)
    bsdf.inputs["Base Color"].default_value = (*base, 1.0)
    bsdf.inputs["Emission Color"].default_value = (*color, 1.0)
    if MOVIE:
        # Per-row step lights are named "StepLed_r05": the scale is that of "StepLed"
        strength *= MOVIE_EMIT_SCALE.get(name.split("_")[0], 1.0) * MOVIE_DIM
    bsdf.inputs["Emission Strength"].default_value = strength
    return mat


def _object_coords(nt, scale):
    tc = nt.nodes.new("ShaderNodeTexCoord")
    mp = nt.nodes.new("ShaderNodeMapping")
    mp.inputs["Scale"].default_value = scale
    nt.links.new(tc.outputs["Object"], mp.inputs["Vector"])
    return mp


def mat_image(name, filename, tile_m, gain=1.0):
    """Box-projected tiling image in world metres (no UV map needed)."""
    mat, nt, bsdf = _new_mat(name)
    mp = _object_coords(nt, (1.0 / tile_m,) * 3)
    tex = nt.nodes.new("ShaderNodeTexImage")
    tex.image = bpy.data.images.load(os.path.join(ASSET_DIR, filename), check_existing=True)
    tex.projection = "BOX"
    tex.projection_blend = 0.0
    nt.links.new(mp.outputs["Vector"], tex.inputs["Vector"])
    if gain == 1.0:
        nt.links.new(tex.outputs["Color"], bsdf.inputs["Base Color"])
    else:
        mul = nt.nodes.new("ShaderNodeVectorMath")
        mul.operation = "SCALE"
        mul.inputs["Scale"].default_value = gain
        nt.links.new(tex.outputs["Color"], mul.inputs[0])
        nt.links.new(mul.outputs["Vector"], bsdf.inputs["Base Color"])
    return mat


def mat_fabric(name, filename, tile_m, dark, light):
    """Herringbone weave remapped to a two-tone colour (image luminance -> ramp)."""
    mat, nt, bsdf = _new_mat(name)
    mp = _object_coords(nt, (1.0 / tile_m,) * 3)
    tex = nt.nodes.new("ShaderNodeTexImage")
    tex.image = bpy.data.images.load(os.path.join(ASSET_DIR, filename), check_existing=True)
    tex.projection = "BOX"
    ramp = nt.nodes.new("ShaderNodeValToRGB")
    ramp.color_ramp.elements[0].position = 0.01
    ramp.color_ramp.elements[0].color = (*dark, 1.0)
    ramp.color_ramp.elements[1].position = 0.16
    ramp.color_ramp.elements[1].color = (*light, 1.0)
    nt.links.new(mp.outputs["Vector"], tex.inputs["Vector"])
    nt.links.new(tex.outputs["Color"], ramp.inputs["Fac"])
    nt.links.new(ramp.outputs["Color"], bsdf.inputs["Base Color"])
    return mat


def mat_noise(name, dark, light, scale, stretch=(1.0, 1.0, 1.0), detail=4.0):
    """Two-tone procedural (wood grain when stretched, velvet mottling otherwise)."""
    mat, nt, bsdf = _new_mat(name)
    mp = _object_coords(nt, stretch)
    noise = nt.nodes.new("ShaderNodeTexNoise")
    noise.inputs["Scale"].default_value = scale
    noise.inputs["Detail"].default_value = detail
    ramp = nt.nodes.new("ShaderNodeValToRGB")
    ramp.color_ramp.elements[0].position = 0.35
    ramp.color_ramp.elements[0].color = (*dark, 1.0)
    ramp.color_ramp.elements[1].position = 0.7
    ramp.color_ramp.elements[1].color = (*light, 1.0)
    nt.links.new(mp.outputs["Vector"], noise.inputs["Vector"])
    nt.links.new(noise.outputs["Fac"], ramp.inputs["Fac"])
    nt.links.new(ramp.outputs["Color"], bsdf.inputs["Base Color"])
    return mat


WARM = (1.0, 0.72, 0.42)


def build_materials():
    m = {}
    m["carpet"] = mat_image("Carpet", "texture_floor_carpet.png", 1.6, gain=1.25)
    m["wall_fabric"] = mat_fabric("WallFabric", "texture_wall_fabric.png", 0.9,
                                  (0.060, 0.012, 0.018), (0.26, 0.055, 0.07))
    m["wall_upper"] = mat_flat("WallUpper", (0.05, 0.035, 0.035))
    m["pilaster"] = mat_fabric("Pilaster", "texture_wall_fabric.png", 0.5,
                               (0.018, 0.018, 0.022), (0.075, 0.075, 0.085))
    m["wood"] = mat_noise("Walnut", (0.045, 0.02, 0.009), (0.15, 0.07, 0.03),
                          3.0, stretch=(14.0, 14.0, 0.9))
    m["wood_floor"] = mat_noise("StageWood", (0.02, 0.012, 0.008), (0.06, 0.035, 0.018),
                                3.0, stretch=(1.2, 14.0, 14.0))
    # A lacquered stage: it picks up a little of the room (the film's own reflection is painted by the app)
    stage = m["wood_floor"].node_tree.nodes["Principled BSDF"]
    stage.inputs["Roughness"].default_value = 0.32
    if "Specular IOR Level" in stage.inputs:
        stage.inputs["Specular IOR Level"].default_value = 0.35
    m["brass"] = mat_flat("Brass", (0.72, 0.48, 0.16))
    m["black"] = mat_flat("BlackMasking", (0.006, 0.006, 0.007))
    m["front_wall"] = mat_flat("FrontWall", (0.02, 0.018, 0.02))
    # The screen wall: dark satin, with enough sheen to catch the room's lights
    m["satin_wall"] = mat_flat("SatinWall", (0.03, 0.028, 0.034))
    sat = m["satin_wall"].node_tree.nodes["Principled BSDF"]
    sat.inputs["Roughness"].default_value = 0.3
    if "Specular IOR Level" in sat.inputs:
        sat.inputs["Specular IOR Level"].default_value = 0.6
    m["curtain"] = mat_noise("CurtainVelvet", (0.20, 0.01, 0.018), (0.42, 0.03, 0.045), 9.0)
    m["fringe"] = mat_flat("Fringe", (0.62, 0.42, 0.13))
    m["seat_velvet"] = mat_noise("SeatVelvet", (0.30, 0.022, 0.034), (0.40, 0.036, 0.05), 70.0)
    m["seat_shell"] = mat_flat("SeatShell", (0.075, 0.04, 0.045))
    m["seat_arm"] = mat_flat("SeatArm", (0.035, 0.028, 0.024))
    m["seat_hole"] = mat_flat("SeatCupHole", (0.004, 0.004, 0.004))
    m["ceiling"] = mat_flat("Ceiling", (0.032, 0.03, 0.036))
    m["tray"] = mat_flat("CeilingTray", (0.085, 0.07, 0.075))
    m["door_metal"] = mat_flat("DoorMetal", (0.07, 0.075, 0.09))
    m["steel"] = mat_flat("Steel", (0.45, 0.45, 0.47))
    m["speaker"] = mat_flat("Speaker", (0.012, 0.012, 0.013))
    m["speaker_grille"] = mat_flat("SpeakerGrille", (0.035, 0.035, 0.038))
    m["sconce_glass"] = mat_emit("SconceGlass", WARM, 2.2)
    # One material per row, so that the app can run a light along the aisle (pattern "chase")
    for k in range(1, NROWS + 1):
        m[f"led_step_{k}"] = mat_emit(f"StepLed_r{k:02d}", (1.0, 0.66, 0.30), 2.0)
    m["led_tray"] = mat_emit("TrayLed", WARM, 1.3)
    m["downlight"] = mat_emit("Downlight", (1.0, 0.85, 0.65), 1.6)
    m["exit_green"] = mat_emit("ExitGreen", (0.05, 0.75, 0.25), 1.0)
    m["exit_white"] = mat_emit("ExitWhite", (1.0, 1.0, 0.95), 1.6)
    m["booth_glass"] = mat_emit("BoothGlass", (0.35, 0.45, 0.7), 0.35)
    return m


# ── Floor group ────────────────────────────────────────────────────

AISLES = [(-8.82, -6.72), (6.72, 8.82)]


def _step_led(g, x0, x1, y_face, z_top, row):
    """Thin emissive strip just under a step nose, facing the screen (-Y)."""
    g.box((x0 + 0.06, y_face - 0.006, z_top - 0.04), (x1 - 0.06, y_face, z_top - 0.014),
          f"led_step_{row}", faces="yzZ")


def build_floor():
    g = Geo("Theater_Floor")
    # Flat front floor + tread 0 (row 0 sits at floor level)
    g.poly([(-HALF_W, 0, 0), (HALF_W, 0, 0), (HALF_W, tread_y(1), 0), (-HALF_W, tread_y(1), 0)],
           "carpet", (0, 0, 1))
    for k in range(1, NROWS + 1):
        y0 = tread_y(k)
        y1 = DEPTH if k == NROWS else tread_y(k + 1)
        h0, h1 = (k - 1) * RISE, k * RISE
        g.poly([(-HALF_W, y0, h1), (HALF_W, y0, h1), (HALF_W, y1, h1), (-HALF_W, y1, h1)],
               "carpet", (0, 0, 1))
        g.poly([(-HALF_W, y0, h0), (HALF_W, y0, h0), (HALF_W, y0, h1), (-HALF_W, y0, h1)],
               "carpet", (0, -1, 0))
        # Aisles: an intermediate half-step so the climb is two 11 cm steps per row
        hm = h0 + RISE / 2
        for x0, x1 in AISLES:
            g.box((x0, y0 - PITCH / 2, h0), (x1, y0, hm), "carpet", faces="xXyZ")
            _step_led(g, x0, x1, y0 - PITCH / 2, hm, k)
            _step_led(g, x0, x1, y0, h1, k)

    # Stage under the screen
    # (a crescent: 1.25 m deep all along the curved wall)
    g.curved_box(-HALF_W, HALF_W, 0.0, 0.6, 0.0, 1.25, "front_wall", faces="YZ",
                 over={"Z": "wood_floor"})
    g.curved_box(-HALF_W, HALF_W, 0.56, 0.6, 1.25, 1.29, "brass", faces="YZz")

    # Low partition behind the last row, capped with a brass rail
    for x0, x1 in [(-6.70, 6.70)]:
        g.box((x0, TOP_Y + 0.02, TOP_H), (x1, TOP_Y + 0.14, TOP_H + 0.95), "wood",
              faces="xXyYZ")
        g.box((x0 - 0.02, TOP_Y, TOP_H + 0.95), (x1 + 0.02, TOP_Y + 0.16, TOP_H + 1.0),
              "brass")
    return g


# ── Seats group ────────────────────────────────────────────────────

def seat_proto():
    cushion = rbox_proto((-0.255, 0.0, 0.36), (0.255, 0.46, 0.475), 0.035, 2, "seat_velvet")
    back = rbox_proto((-0.26, 0.0, 0.0), (0.26, 0.09, 0.74), 0.035, 2, "seat_velvet",
                      rot_x_deg=-7.0, offset=(0.0, 0.42, 0.30), mat_back="seat_shell")
    g = Geo("tmp")
    g.box((-0.245, 0.03, 0.325), (0.245, 0.45, 0.365), "seat_shell", faces="xXyYz")
    g.box((-0.05, 0.20, 0.0), (0.05, 0.30, 0.33), "seat_shell", faces="xXyY")
    return merge_protos(cushion, back, geo_to_proto(g))


def armrest_proto():
    pad = rbox_proto((-0.042, -0.02, 0.555), (0.042, 0.50, 0.615), 0.016, 1, "seat_arm")
    g = Geo("tmp")
    g.box((-0.022, 0.06, 0.0), (0.022, 0.50, 0.56), "seat_shell", faces="xXyY")
    # Cupholder: octagonal ring at the front of the armrest
    r_out, r_in, n = 0.052, 0.036, 8
    cy, z0, z1 = -0.045, 0.545, 0.612
    ring_o = [(r_out * math.cos(2 * math.pi * i / n), cy + r_out * math.sin(2 * math.pi * i / n))
              for i in range(n)]
    ring_i = [(r_in * math.cos(2 * math.pi * i / n), cy + r_in * math.sin(2 * math.pi * i / n))
              for i in range(n)]
    for i in range(n):
        j = (i + 1) % n
        (ax, ay), (bx, by) = ring_o[i], ring_o[j]
        (cx, cy2), (dx, dy) = ring_i[i], ring_i[j]
        mid = ((ax + bx) / 2, (ay + by) / 2 - cy, 0)
        g.poly([(ax, ay, z0), (bx, by, z0), (bx, by, z1), (ax, ay, z1)], "seat_shell", mid)
        g.poly([(ax, ay, z1), (bx, by, z1), (dx, dy, z1), (cx, cy2, z1)], "seat_shell", (0, 0, 1))
    g.poly([(x, y, z1 - 0.012) for x, y in ring_i], "seat_hole", (0, 0, 1))
    return merge_protos(pad, geo_to_proto(g))


def build_seats():
    g = Geo("Theater_Seats")
    seat, arm = seat_proto(), armrest_proto()
    for k in range(NROWS):
        y, z = ROW0_Y + PITCH * k, k * RISE
        mid = (SEATS_PER_ROW - 1) / 2
        for i in range(SEATS_PER_ROW):
            g.inst(seat, (SEAT_PITCH_X * (i - mid), y, z))
        for j in range(SEATS_PER_ROW + 1):
            g.inst(arm, (SEAT_PITCH_X * (j - mid - 0.5), y, z))
    return g


# ── Walls group ────────────────────────────────────────────────────

# The first one (1.5 m) would stand behind the curved screen wall, which reaches the side walls at 2 m
PILASTER_YS = [1.5 + 3.0 * i for i in range(1, 10)]
PIL_W, PIL_D = 0.5, 0.16
DOOR_Y0, DOOR_Y1 = 2.45, 3.55


def _wall_slab(g, s, depth, ya, yb, za0, za1, zb0, zb1, mat, top_mat=None, ends=False):
    """Slab standing `depth` proud of side wall s (+1/-1), bottom/top edges may slope."""
    xw, xf = s * HALF_W, s * (HALF_W - depth)
    n_in = (-s, 0, 0)
    g.poly([(xf, ya, za0), (xf, yb, zb0), (xf, yb, zb1), (xf, ya, za1)], mat, n_in)
    g.poly([(xw, ya, za1), (xw, yb, zb1), (xf, yb, zb1), (xf, ya, za1)], top_mat or mat, (0, 0, 1))
    if ends:
        g.poly([(xw, ya, za0), (xf, ya, za0), (xf, ya, za1), (xw, ya, za1)], mat, (0, -1, 0))
        g.poly([(xw, yb, zb0), (xf, yb, zb0), (xf, yb, zb1), (xw, yb, zb1)], mat, (0, 1, 0))


def _exit_sign(g, centre, normal_axis, text="SORTIE"):
    """Green illuminated exit sign. `normal_axis` is 'x+', 'x-' or 'y-' (facing)."""
    cx, cy, cz = centre
    w, h, d = 0.62, 0.20, 0.05
    if normal_axis.startswith("x"):
        s = 1 if normal_axis == "x+" else -1
        g.box((min(cx, cx + s * d), cy - w / 2 - 0.02, cz - h / 2 - 0.02),
              (max(cx, cx + s * d), cy + w / 2 + 0.02, cz + h / 2 + 0.02), "speaker")
        xf = cx + s * (d + 0.002)
        g.poly([(xf, cy - w / 2, cz - h / 2), (xf, cy + w / 2, cz - h / 2),
                (xf, cy + w / 2, cz + h / 2), (xf, cy - w / 2, cz + h / 2)],
               "exit_green", (s, 0, 0))
        _sign_text(g, text, lambda u, v: (xf + s * 0.002, cy + s * u, cz + v), (s, 0, 0), w, h)
    else:
        g.box((cx - w / 2 - 0.02, cy - d, cz - h / 2 - 0.02),
              (cx + w / 2 + 0.02, cy, cz + h / 2 + 0.02), "speaker")
        yf = cy - d - 0.002
        g.poly([(cx - w / 2, yf, cz - h / 2), (cx + w / 2, yf, cz - h / 2),
                (cx + w / 2, yf, cz + h / 2), (cx - w / 2, yf, cz + h / 2)],
               "exit_green", (0, -1, 0))
        _sign_text(g, text, lambda u, v: (cx + u, yf - 0.002, cz + v), (0, -1, 0), w, h)


_TEXT_CACHE = {}


def _text_tris(text):
    """Triangulated outline of `text` in the XY plane, centred, height normalised to 1."""
    if text in _TEXT_CACHE:
        return _TEXT_CACHE[text]
    tris = []
    try:
        cu = bpy.data.curves.new("SignText", type="FONT")
        cu.body = text
        cu.align_x = "CENTER"
        ob = bpy.data.objects.new("SignText", cu)
        bpy.context.scene.collection.objects.link(ob)
        bpy.context.view_layer.update()
        me = ob.evaluated_get(bpy.context.evaluated_depsgraph_get()).to_mesh()
        me.calc_loop_triangles()
        vs = [v.co.copy() for v in me.vertices]
        if vs:
            ymin, ymax = min(v.y for v in vs), max(v.y for v in vs)
            xmid = (min(v.x for v in vs) + max(v.x for v in vs)) / 2
            sc = 1.0 / (ymax - ymin)
            for t in me.loop_triangles:
                tris.append([((vs[i].x - xmid) * sc, (vs[i].y - (ymin + ymax) / 2) * sc)
                             for i in t.vertices])
        bpy.data.objects.remove(ob)
    except Exception as e:  # sign text is decoration; never fail the build over it
        log(f"  (sign text skipped: {e})")
    _TEXT_CACHE[text] = tris
    return tris


def _sign_text(g, text, to_world, normal, w, h):
    tris = _text_tris(text)
    if not tris:
        return
    width = max(abs(u) for tri in tris for u, _v in tri) * 2
    scale = min(h * 0.62, (w * 0.88) / width)
    for tri in tris:
        g.poly([to_world(u * scale, v * scale) for u, v in tri], "exit_white", normal)


def _curtain(g, x0, x1, z0, z1, y_base, amp, period, mat, fringe=0.0):
    """Pleated drape facing the audience (+Y): a sine-folded strip in X."""
    n = max(8, int((x1 - x0) / 0.03))

    def y_at(x):
        t = 2 * math.pi * x / period
        return y_base + amp * math.sin(t) + 0.3 * amp * math.sin(2.3 * t + 1.0)

    for i in range(n):
        xa = x0 + (x1 - x0) * i / n
        xb = x0 + (x1 - x0) * (i + 1) / n
        ya, yb = y_at(xa), y_at(xb)
        zlo = z0 + fringe
        g.poly([(xa, ya, zlo), (xb, yb, zlo), (xb, yb, z1), (xa, ya, z1)], mat, (0, 1, 0),
               smooth=True)
        if fringe > 0:
            g.poly([(xa, ya, z0), (xb, yb, z0), (xb, yb, zlo), (xa, ya, zlo)], "fringe",
                   (0, 1, 0), smooth=True)


def build_walls():
    g = Geo("Theater_Walls")
    # The side walls start where the curved screen wall meets them
    y_start = sag(HALF_W)
    breaks = sorted(set([y_start, TREAD0, TOP_Y, DEPTH] + [3.0 * i for i in range(11) if 3.0 * i > y_start + 0.3]))

    for s in (-1, 1):
        xw = s * HALF_W
        inward = (-s, 0, 0)
        for ya, yb in zip(breaks, breaks[1:]):
            # Fabric wall, bottom edge following the rake (hidden part trimmed)
            za, zb = max(0.0, rake(ya) - 0.35), max(0.0, rake(yb) - 0.35)
            g.poly([(xw, ya, za), (xw, yb, zb), (xw, yb, COVE_Z), (xw, ya, COVE_Z)],
                   "wall_fabric", inward)
            # Walnut wainscot + brass rail (interrupted by the exit door)
            segs = [(ya, yb)]
            if ya < DOOR_Y1 and yb > DOOR_Y0:
                segs = [(a, b) for a, b in [(ya, min(yb, DOOR_Y0 - 0.1)),
                                            (max(ya, DOOR_Y1 + 0.1), yb)] if b - a > 0.01]
            for a, b in segs:
                ra, rb = rake(a), rake(b)
                _wall_slab(g, s, 0.05, a, b, max(0, ra - 0.35), ra + 1.15,
                           max(0, rb - 0.35), rb + 1.15, "wood", ends=True)
                _wall_slab(g, s, 0.075, a, b, ra + 1.15, ra + 1.19, rb + 1.15, rb + 1.19,
                           "brass", ends=True)
        # Wall above the cove
        g.poly([(xw, y_start, COVE_Z), (xw, DEPTH, COVE_Z), (xw, DEPTH, CEIL), (xw, y_start, CEIL)],
               "wall_upper", inward)

        for py in PILASTER_YS:
            r = rake(py)
            xa, xb = sorted((xw, s * (HALF_W - PIL_D)))
            face = "x" if s > 0 else "X"
            g.box((xa, py - PIL_W / 2, max(0, r - 0.4)), (xb, py + PIL_W / 2, COVE_Z),
                  "pilaster", faces=face + "yY")
            # Walnut plinth and brass capital
            pa, pb = sorted((xw, s * (HALF_W - PIL_D - 0.04)))
            g.box((pa, py - PIL_W / 2 - 0.04, max(0, r - 0.4)),
                  (pb, py + PIL_W / 2 + 0.04, r + 1.30), "wood", faces=face + "yYZ")
            g.box((pa, py - PIL_W / 2 - 0.04, COVE_Z - 0.12),
                  (pb, py + PIL_W / 2 + 0.04, COVE_Z), "brass", faces=face + "yYz")
            # Twin brass inlay lines up the pilaster face
            xf = s * (HALF_W - PIL_D - 0.003)
            for dy in (-0.13, 0.13):
                g.poly([(xf, py + dy - 0.012, r + 1.30), (xf, py + dy + 0.012, r + 1.30),
                        (xf, py + dy + 0.012, COVE_Z - 0.12), (xf, py + dy - 0.012, COVE_Z - 0.12)],
                       "brass", inward)
            # Art-deco sconce: brass backplate + stepped glass
            zc = r + 2.75
            x_in = s * (HALF_W - PIL_D)

            def bx(depth0, depth1, hw, z0, z1, mat):
                a, b = sorted((x_in - s * depth0, x_in - s * depth1))
                g.box((a, py - hw, z0), (b, py + hw, z1), mat)

            bx(0.0, 0.02, 0.15, zc - 0.42, zc + 0.42, "brass")
            bx(0.02, 0.10, 0.085, zc - 0.28, zc + 0.28, "sconce_glass")
            bx(0.02, 0.075, 0.115, zc - 0.17, zc + 0.17, "sconce_glass")
            bx(0.02, 0.12, 0.10, zc - 0.31, zc - 0.28, "brass")
            bx(0.02, 0.12, 0.10, zc + 0.28, zc + 0.31, "brass")
            # Surround speaker higher up
            zs = r + 5.0
            a, b = sorted((x_in, x_in - s * 0.26))
            g.box((a, py - 0.19, zs), (b, py + 0.19, zs + 0.58), "speaker",
                  over={("x" if s > 0 else "X"): "speaker_grille"})

        # Exit door + sign
        a, b = sorted((xw, s * (HALF_W - 0.06)))
        g.box((a, DOOR_Y0 - 0.08, 0.0), (b, DOOR_Y1 + 0.08, 2.28), "speaker",
              faces=("x" if s > 0 else "X") + "yYZ")
        a, b = sorted((s * (HALF_W - 0.06), s * (HALF_W - 0.09)))
        g.box((a, DOOR_Y0, 0.0), (b, DOOR_Y1, 2.2), "door_metal",
              faces=("x" if s > 0 else "X") + "yYZ")
        a, b = sorted((s * (HALF_W - 0.09), s * (HALF_W - 0.14)))
        g.box((a, DOOR_Y0 + 0.1, 0.98), (b, DOOR_Y1 - 0.1, 1.04), "steel")
        _exit_sign(g, (s * (HALF_W - 0.02), (DOOR_Y0 + DOOR_Y1) / 2, 2.55),
                   "x-" if s > 0 else "x+")

        # Perimeter cove fascia along the side wall
        a, b = sorted((xw, s * (HALF_W - 0.42)))
        g.box((a, y_start, COVE_Z), (b, DEPTH, COVE_Z + 0.2), "pilaster",
              faces=("x" if s > 0 else "X") + "zZ")
        a, b = sorted((s * (HALF_W - 0.42), s * (HALF_W - 0.435)))
        g.box((a, y_start, COVE_Z), (b, DEPTH, COVE_Z + 0.035), "brass",
              faces=("x" if s > 0 else "X") + "zZ")

    # ── Front (screen) wall: curved like the screen ──
    sw_x = CURVE_R * math.sin(SCREEN_HALF_W / CURVE_R)   # the picture's half-width, seen from the front
    z0, z1 = SCREEN_Z0, SCREEN_Z1
    g.curved_wall(-HALF_W, HALF_W, 0.0, COVE_Z, 0.0, "satin_wall")
    # Black masking behind the picture + a thin black frame and brass outline around it
    b_out = FRAME
    g.curved_wall(-sw_x, sw_x, z0, z1, 0.02, "black")
    g.curved_box(-sw_x - b_out, -sw_x, z0 - b_out, z1 + b_out, 0.0, 0.12, "black", faces="xXYzZ")
    g.curved_box(sw_x, sw_x + b_out, z0 - b_out, z1 + b_out, 0.0, 0.12, "black", faces="xXYzZ")
    g.curved_box(-sw_x, sw_x, z0 - b_out, z0, 0.0, 0.12, "black", faces="YzZ")
    g.curved_box(-sw_x, sw_x, z1, z1 + b_out, 0.0, 0.12, "black", faces="YzZ")
    t = 0.035
    g.curved_box(-sw_x - b_out - t, -sw_x - b_out, z0 - b_out - t, z1 + b_out + t, 0.0, 0.14, "brass",
                 faces="xXYzZ")
    g.curved_box(sw_x + b_out, sw_x + b_out + t, z0 - b_out - t, z1 + b_out + t, 0.0, 0.14, "brass",
                 faces="xXYzZ")
    g.curved_box(-sw_x - b_out, sw_x + b_out, z0 - b_out - t, z0 - b_out, 0.0, 0.14, "brass",
                 faces="YzZ")
    g.curved_box(-sw_x - b_out, sw_x + b_out, z1 + b_out, z1 + b_out + t, 0.0, 0.14, "brass",
                 faces="YzZ")
    # Walnut slats on the satin wall, either side of the screen and above it. (No drapes: a
    # plain wall lets the app's wash of light read as light on a wall, not as a blur.)
    slat_w, slat_d, slat_pitch = 0.07, 0.04, 0.22
    x_in = sw_x + b_out + t + 0.12          # first slat beyond the frame
    top_z = z1 + b_out + t + 0.12
    # One row of slats across the whole width: full height beside the frame, only above it
    # in front of the screen. Each one stands on the wall at its own place along the curve.
    n = int(2 * (HALF_W - 0.1) / slat_pitch)
    for i in range(n + 1):
        xc = -(HALF_W - 0.1) + slat_w / 2 + i * slat_pitch
        z_low = 0.6 if abs(xc) >= x_in else top_z
        g.box((xc - slat_w / 2, sag(xc) - 0.02, z_low), (xc + slat_w / 2, sag(xc) + slat_d, COVE_Z - 0.02),
              "wood", faces="xXYzZ")
    # Front cove fascia above the wall
    g.curved_box(-HALF_W, HALF_W, COVE_Z, COVE_Z + 0.2, 0.0, 0.62, "pilaster", faces="YzZ")
    g.curved_box(-HALF_W, HALF_W, COVE_Z, COVE_Z + 0.035, 0.62, 0.635, "brass", faces="YzZ")
    g.curved_wall(-HALF_W, HALF_W, COVE_Z, CEIL, 0.0, "wall_upper")

    # ── Back wall ──
    yb = DEPTH
    g.poly([(-HALF_W, yb, TOP_H), (HALF_W, yb, TOP_H), (HALF_W, yb, COVE_Z), (-HALF_W, yb, COVE_Z)],
           "wall_fabric", (0, -1, 0))
    g.poly([(-HALF_W, yb, COVE_Z), (HALF_W, yb, COVE_Z), (HALF_W, yb, CEIL), (-HALF_W, yb, CEIL)],
           "wall_upper", (0, -1, 0))
    g.box((-HALF_W, yb - 0.42, COVE_Z), (HALF_W, yb, COVE_Z + 0.2), "pilaster", faces="yzZ")
    g.box((-HALF_W, yb - 0.435, COVE_Z), (HALF_W, yb - 0.42, COVE_Z + 0.035), "brass", faces="yzZ")
    door_xs = [(-7.4, -5.6), (5.6, 7.4)]
    # Wainscot between the doors, entrance double doors with signs
    edges = [-HALF_W] + [x for pair in door_xs for x in (pair[0] - 0.1, pair[1] + 0.1)] + [HALF_W]
    for a, b in zip(edges[0::2], edges[1::2]):
        g.box((a, yb - 0.05, TOP_H), (b, yb, TOP_H + 1.15), "wood", faces="xXyZ")
        g.box((a, yb - 0.075, TOP_H + 1.15), (b, yb, TOP_H + 1.19), "brass", faces="xXyZz")
    for x0, x1 in door_xs:
        g.box((x0 - 0.08, yb - 0.06, TOP_H), (x1 + 0.08, yb, TOP_H + 2.38), "speaker",
              faces="xXyZ")
        xm = (x0 + x1) / 2
        for a, b in [(x0, xm - 0.01), (xm + 0.01, x1)]:
            g.box((a, yb - 0.09, TOP_H), (b, yb - 0.06, TOP_H + 2.3), "wood", faces="xXyZ")
        for hx in (xm - 0.09, xm + 0.09):
            g.box((hx - 0.015, yb - 0.14, TOP_H + 0.85), (hx + 0.015, yb - 0.09, TOP_H + 1.35),
                  "brass")
        _exit_sign(g, (xm, yb - 0.02, TOP_H + 2.62), "y-")
    # Brass dividers splitting the back wall into panels
    for x in (-4.5, -1.5, 1.5, 4.5):
        g.box((x - 0.02, yb - 0.02, TOP_H + 1.19), (x + 0.02, yb, COVE_Z), "brass", faces="xXy")
    # Projection port
    pz0, pz1 = TOP_H + 2.35, TOP_H + 2.95
    g.box((-1.0, yb - 0.05, pz0 - 0.08), (1.0, yb, pz1 + 0.08), "speaker", faces="xXyzZ")
    g.poly([(-0.9, yb - 0.052, pz0), (0.9, yb - 0.052, pz0), (0.9, yb - 0.052, pz1),
            (-0.9, yb - 0.052, pz1)], "booth_glass", (0, -1, 0))
    return g


# ── Ceiling group ──────────────────────────────────────────────────

TRAYS = [(2.0, 9.5), (11.25, 18.75), (20.5, 28.0)]
TRAY_HALF_W = 6.0
TRAY_H = 0.6
DOWNLIGHTS = [(sx * 7.55, 3.0 * i) for sx in (-1, 1) for i in range(1, 10)] + \
             [(x, 29.0) for x in (-4.5, -1.5, 1.5, 4.5)]


def build_ceiling():
    g = Geo("Theater_Ceiling")
    xs = [-HALF_W, -TRAY_HALF_W, TRAY_HALF_W, HALF_W]
    ys = [0.0] + [v for t in TRAYS for v in t] + [DEPTH]
    for i in range(3):
        for j in range(len(ys) - 1):
            if i == 1 and (ys[j], ys[j + 1]) in TRAYS:
                continue
            g.poly([(xs[i], ys[j], CEIL), (xs[i + 1], ys[j], CEIL),
                    (xs[i + 1], ys[j + 1], CEIL), (xs[i], ys[j + 1], CEIL)], "ceiling", (0, 0, -1))
    w = TRAY_HALF_W
    for y0, y1 in TRAYS:
        zt = CEIL + TRAY_H
        g.poly([(-w, y0, zt), (w, y0, zt), (w, y1, zt), (-w, y1, zt)], "tray", (0, 0, -1))
        walls = [((-w, y0), (w, y0), (0, 1, 0)), ((-w, y1), (w, y1), (0, -1, 0)),
                 ((-w, y0), (-w, y1), (1, 0, 0)), ((w, y0), (w, y1), (-1, 0, 0))]
        for (ax, ay), (bx, by), n in walls:
            g.poly([(ax, ay, CEIL), (bx, by, CEIL), (bx, by, zt), (ax, ay, zt)], "tray", n)
            # LED line just above the tray lip
            off = Vector(n) * 0.012
            g.poly([(ax + off.x, ay + off.y, CEIL + 0.05), (bx + off.x, by + off.y, CEIL + 0.05),
                    (bx + off.x, by + off.y, CEIL + 0.085), (ax + off.x, ay + off.y, CEIL + 0.085)],
                   "led_tray", n)
        # Brass trim framing the tray opening
        t, d = 0.06, 0.012
        for mn, mx in [((-w - t, y0 - t, CEIL - d), (w + t, y0, CEIL)),
                       ((-w - t, y1, CEIL - d), (w + t, y1 + t, CEIL)),
                       ((-w - t, y0, CEIL - d), (-w, y1, CEIL)),
                       ((w, y0, CEIL - d), (w + t, y1, CEIL))]:
            g.box(mn, mx, "brass", faces="xXyYz")
    # Recessed downlights (octagonal lenses)
    for cx, cy in DOWNLIGHTS:
        pts = [(cx + 0.07 * math.cos(2 * math.pi * i / 8), cy + 0.07 * math.sin(2 * math.pi * i / 8),
                CEIL - 0.004) for i in range(8)]
        g.poly(pts, "downlight", (0, 0, -1))
    return g


# ── Lights ─────────────────────────────────────────────────────────

LIGHT_LEVELS = {
    "sconce": 26.0,       # W per up/down wash
    "cove": 150.0,        # W per side-wall cove run
    "cove_end": 40.0,     # W for the front/back cove runs
    "tray": 14.0,         # W per tray edge
    "downlight": 22.0,    # W per aisle downlight
    "screen": 260.0,      # W, stands in for the movie's spill into the room
    "curtain": 34.0,      # W per curtain wash
    "exit": 2.0,
    "fill": 230.0,        # W, soft overhead house fill so seats and floor stay readable
}


# Movie mode: house lights down. Only the aisle safety lighting, the exit signs and
# the screen's own spill stay; a trace of the sconces keeps the walls readable.
MOVIE_LIGHT_SCALE = {
    "sconce": 0.06, "cove": 0.02, "cove_end": 0.02, "tray": 0.03, "downlight": 0.0,
    "screen": 0.75, "curtain": 0.0, "exit": 1.0, "fill": 0.02,
}
MOVIE_EMIT_SCALE = {
    "SconceGlass": 0.08, "TrayLed": 0.04, "Downlight": 0.0, "StepLed": 0.6, "BoothGlass": 0.6,
}
MOVIE = False
# Extra darkening of the movie variant: 1 = as first designed, 0.5 = half as bright
MOVIE_DIM = 1.0


def _add_light(name, kind, loc, direction, energy, color, **kw):
    data = bpy.data.lights.new(name, kind)
    data.energy = energy
    data.color = color
    for key, val in kw.items():
        setattr(data, key, val)
    obj = bpy.data.objects.new(name, data)
    obj.location = loc
    obj.rotation_euler = Vector(direction).to_track_quat("-Z", "Y").to_euler()
    bpy.context.scene.collection.objects.link(obj)
    return obj


def build_lights(scale=1.0):
    L = {k: v * scale * (MOVIE_LIGHT_SCALE[k] * MOVIE_DIM if MOVIE else 1.0) for k, v in LIGHT_LEVELS.items()}
    for s in (-1, 1):
        for py in PILASTER_YS:
            zc = rake(py) + 2.75
            x = s * (HALF_W - PIL_D - 0.2)
            for dz, off in ((1, 0.45), (-1, -0.45)):
                _add_light(f"Sconce_{'R' if s > 0 else 'L'}_{py:.0f}_{'U' if dz > 0 else 'D'}",
                           "SPOT", (x, py, zc + off), (s * 0.32, 0, dz), L["sconce"], WARM,
                           spot_size=math.radians(125), spot_blend=0.85, shadow_soft_size=0.06)
        # Cove wash above the fascia, grazing the upper wall and ceiling edge
        _add_light(f"Cove_{'R' if s > 0 else 'L'}", "AREA",
                   (s * (HALF_W - 0.25), DEPTH / 2, COVE_Z + 0.24), (s * 0.5, 0, 1), L["cove"],
                   WARM, shape="RECTANGLE", size=0.12, size_y=DEPTH - 0.6)
        _add_light(f"Exit_{'R' if s > 0 else 'L'}", "POINT", (s * (HALF_W - 0.3), 3.0, 2.55),
                   (0, 0, -1), L["exit"], (0.1, 1.0, 0.35), shadow_soft_size=0.1)
        # Curtain wash from the ceiling
        _add_light(f"CurtainWash_{'R' if s > 0 else 'L'}", "SPOT", (s * 6.6, 3.2, CEIL - 0.1),
                   (s * 0.18, -1.0, -1.25), L["curtain"], (1.0, 0.8, 0.6),
                   spot_size=math.radians(50), spot_blend=0.9, shadow_soft_size=0.15)
    _add_light("Cove_Back", "AREA", (0, DEPTH - 0.25, COVE_Z + 0.24), (0, 0.5, 1),
               L["cove_end"], WARM, shape="RECTANGLE", size=2 * HALF_W - 0.6, size_y=0.12)
    for x in (-6.5, 6.5):
        _add_light(f"Exit_Back_{x:.0f}", "POINT", (x, DEPTH - 0.3, TOP_H + 2.62), (0, 0, -1),
                   L["exit"], (0.1, 1.0, 0.35), shadow_soft_size=0.1)
    # Tray coves: four thin up-lights per tray give an edge-to-centre falloff
    w = TRAY_HALF_W
    for ti, (y0, y1) in enumerate(TRAYS):
        ym, z = (y0 + y1) / 2, CEIL + 0.12
        for n, loc, sx, sy in [("S", (0, y0 + 0.12, z), 2 * w - 0.4, 0.06),
                               ("N", (0, y1 - 0.12, z), 2 * w - 0.4, 0.06),
                               ("W", (-w + 0.12, ym, z), 0.06, y1 - y0 - 0.4),
                               ("E", (w - 0.12, ym, z), 0.06, y1 - y0 - 0.4)]:
            _add_light(f"Tray{ti}_{n}", "AREA", loc, (0, 0, 1), L["tray"], WARM,
                       shape="RECTANGLE", size=sx, size_y=sy)
    for i, (cx, cy) in enumerate(DOWNLIGHTS):
        _add_light(f"Downlight_{i}", "SPOT", (cx, cy, CEIL - 0.05), (0, 0, -1), L["downlight"],
                   (1.0, 0.85, 0.65), spot_size=math.radians(58), spot_blend=0.6,
                   shadow_soft_size=0.05)
    # Soft house fill from the ceiling trays
    _add_light("HouseFill", "AREA", (0, 15.0, CEIL + 0.3), (0, 0, -1), L["fill"],
               (1.0, 0.82, 0.62), shape="RECTANGLE", size=11.0, size_y=25.0)
    # The movie screen's light spilling into the room
    _add_light("ScreenGlow", "AREA", (0, 0.3, (SCREEN_Z0 + SCREEN_Z1) / 2), (0, 1, 0),
               L["screen"], (0.85, 0.9, 1.0), shape="RECTANGLE",
               size=2 * SCREEN_HALF_W, size_y=SCREEN_Z1 - SCREEN_Z0)


# ── Scene assembly ─────────────────────────────────────────────────

def reset_scene():
    for coll in (bpy.data.objects, bpy.data.meshes, bpy.data.materials, bpy.data.lights,
                 bpy.data.cameras, bpy.data.images):
        for item in list(coll):
            coll.remove(item)
    world = bpy.context.scene.world or bpy.data.worlds.new("World")
    bpy.context.scene.world = world
    world.use_nodes = True
    bg = world.node_tree.nodes.get("Background")
    if bg:
        bg.inputs["Color"].default_value = (0, 0, 0, 1)
        bg.inputs["Strength"].default_value = 0.0


def build_scene(light_scale=1.0):
    reset_scene()
    mats = build_materials()
    log("Building geometry...")
    objs = {}
    for atlas, builder in (("Floor", build_floor), ("Seats", build_seats),
                           ("Walls", build_walls), ("Ceiling", build_ceiling)):
        objs[atlas] = builder().build(mats)
    build_lights(light_scale)
    return objs


def use_gpu():
    sc = bpy.context.scene
    sc.render.engine = "CYCLES"
    try:
        prefs = bpy.context.preferences.addons["cycles"].preferences
        for kind in ("OPTIX", "CUDA"):
            try:
                prefs.compute_device_type = kind
                prefs.get_devices()
                gpus = [d for d in prefs.devices if d.type == kind]
                if gpus:
                    for d in prefs.devices:
                        d.use = d.type == kind
                    sc.cycles.device = "GPU"
                    log(f"Cycles device: {kind} ({gpus[0].name})")
                    return
            except Exception:
                continue
    except Exception as e:
        log(f"GPU setup failed ({e}); using CPU")
    sc.cycles.device = "CPU"
    log("Cycles device: CPU")


# ── Preview ────────────────────────────────────────────────────────

SEAT_EYE = Vector((0.0, 14.63, 9 * RISE + 1.08))   # Multiplex "Middle" seat
VIEWS = {
    "screen": (SEAT_EYE, Vector((0, 0.0, 3.5)), 95),
    "left": (SEAT_EYE, Vector((-9, 9.0, 3.6)), 95),
    "right": (SEAT_EYE, Vector((9, 11.0, 3.6)), 95),
    "back": (SEAT_EYE, Vector((1.5, 30.0, 5.5)), 95),
    "up": (SEAT_EYE, Vector((0.5, 10.0, 10.0)), 95),
    "aisle": (SEAT_EYE, Vector((-0.2, 9.5, 0.9)), 80),
    "wide": (Vector((6.5, 27.5, TOP_H + 1.7)), Vector((-1.5, 0.0, 2.5)), 80),
    "front": (Vector((0.0, 12.49, 7 * RISE + 1.08)), Vector((0, 0.0, 3.5)), 95),
}


def set_camera(view):
    eye, target, fov = VIEWS[view]
    cam = bpy.data.objects.get("PreviewCam")
    if cam is None:
        cam = bpy.data.objects.new("PreviewCam", bpy.data.cameras.new("PreviewCam"))
        bpy.context.scene.collection.objects.link(cam)
    cam.location = eye
    cam.rotation_euler = (target - eye).to_track_quat("-Z", "Y").to_euler()
    cam.data.sensor_fit = "HORIZONTAL"
    cam.data.lens_unit = "FOV"
    cam.data.angle = math.radians(fov)
    cam.data.clip_start = 0.05
    bpy.context.scene.camera = cam


def add_preview_screen(strength=1.6):
    """Camera-only glowing quad where the app's video panel sits."""
    mat = bpy.data.materials.new("PreviewScreen")
    mat.use_nodes = True
    nt = mat.node_tree
    nt.nodes.clear()
    em = nt.nodes.new("ShaderNodeEmission")
    em.inputs["Color"].default_value = (0.75, 0.8, 0.9, 1.0)
    em.inputs["Strength"].default_value = strength
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    nt.links.new(em.outputs["Emission"], out.inputs["Surface"])
    # Curved like the app's screen: a cylinder of radius CURVE_R, 0.2 m in front of the wall
    sw = CURVE_R * math.sin(SCREEN_HALF_W / CURVE_R)
    n = 56
    xs = [-sw + 2 * sw * i / n for i in range(n + 1)]
    verts = [v for x in xs for v in ((x, 0.2 + sag(x), SCREEN_Z0), (x, 0.2 + sag(x), SCREEN_Z1))]
    faces = [(2 * i, 2 * i + 2, 2 * i + 3, 2 * i + 1) for i in range(n)]
    mesh = bpy.data.meshes.new("PreviewScreen")
    mesh.from_pydata(verts, [], faces)
    mesh.materials.append(mat)
    obj = bpy.data.objects.new("PreviewScreen", mesh)
    bpy.context.scene.collection.objects.link(obj)
    for attr in ("visible_diffuse", "visible_glossy", "visible_transmission",
                 "visible_volume_scatter", "visible_shadow"):
        setattr(obj, attr, False)
    return obj


def render_views(views, out_dir, prefix, res, samples):
    sc = bpy.context.scene
    sc.cycles.samples = samples
    sc.cycles.use_denoising = True
    sc.view_settings.view_transform = "Standard"
    sc.view_settings.look = "None"
    sc.render.resolution_x, sc.render.resolution_y = res
    sc.render.resolution_percentage = 100
    sc.render.image_settings.file_format = "PNG"
    os.makedirs(out_dir, exist_ok=True)
    for view in views:
        set_camera(view)
        sc.render.filepath = os.path.join(out_dir, f"{prefix}_{view}.png")
        t = time.time()
        bpy.ops.render.render(write_still=True)
        log(f"Rendered {sc.render.filepath} ({time.time() - t:.1f}s)")


# ── Animated lights ────────────────────────────────────────────────

# Emitters the app animates while the room is shown, by material name (up to the first
# underscore): the pattern it plays on them (LightPatterns in LightAnimation.kt). They are
# taken out of the baked groups into meshes of their own with a flat material; everything
# else stays baked.
ANIMATED = {
    "StepLed": "chase",         # a pulse of light climbing the aisle steps, toward the screen
    "TrayLed": "breathe",
    "SconceGlass": "breathe",
    "BoothGlass": "flicker",    # the projection port
}

# The wall panel the app paints with the film's glow (ScreenGlow.kt: MULTIPLEX must agree).
# It lies just against the wall, behind the picture (and behind the black frame, which so
# separates the picture from the light), and is drawn additively: black adds nothing.
GLOW_X0, GLOW_X1, GLOW_Z0, GLOW_Z1, GLOW_Y = -8.9, 8.9, 0.1, 9.95, 0.09   # up to the ceiling
# The floor panel in front of the screen, on the stage (ScreenGlow.MULTIPLEX.floor)
FLOOR_GLOW_X0, FLOOR_GLOW_X1, FLOOR_GLOW_Y0, FLOOR_GLOW_Y1, FLOOR_GLOW_Z = -7.4, 7.4, 0.05, 1.25, 0.606
# The ceiling in front of the screen, where the wall glow carries on (ScreenGlow.MULTIPLEX.ceiling)
CEILING_GLOW_X0, CEILING_GLOW_X1, CEILING_GLOW_Y0, CEILING_GLOW_Y1, CEILING_GLOW_Z = -8.9, 8.9, 0.05, 9.0, CEIL - 0.03
# A sheet of light in front of the cove fascia (0.62 m deep, brass lip at 0.635), which hides the wall
# glow from the seats (ScreenGlow.MULTIPLEX.top)
TOP_GLOW_X0, TOP_GLOW_X1, TOP_GLOW_Z0, TOP_GLOW_Z1, TOP_GLOW_Y = -8.9, 8.9, 9.05, CEIL - 0.02, 0.66


def material_stem(mat):
    return mat.name.split("_")[0]


def split_animated(objs):
    """Take the faces of the animated emitters out of the baked groups.

    Returns {material: [objects]}. The new objects stay in the scene, so they still light
    the room during the bake, but they are not part of the atlases.
    """
    taken = {}
    for obj in objs.values():
        for i, mat in enumerate(list(obj.data.materials)):
            if mat is None or material_stem(mat) not in ANIMATED:
                continue
            before = set(bpy.data.objects)
            bpy.ops.object.select_all(action="DESELECT")
            obj.select_set(True)
            bpy.context.view_layer.objects.active = obj
            bpy.ops.object.mode_set(mode="EDIT")
            bpy.ops.mesh.select_all(action="DESELECT")
            obj.active_material_index = i
            bpy.ops.object.material_slot_select()
            try:
                bpy.ops.mesh.separate(type="SELECTED")
            except RuntimeError:
                pass   # no face used this material
            bpy.ops.object.mode_set(mode="OBJECT")
            for new in set(bpy.data.objects) - before:
                taken.setdefault(mat, []).append(new)
    log(f"{sum(len(v) for v in taken.values())} animated emitter parts on {len(taken)} materials")
    return taken


def _white_image():
    img = bpy.data.images.get("White")
    if img is None:
        img = bpy.data.images.new("White", 4, 4, alpha=False)
        img.pixels = [1.0] * (4 * 4 * 4)
        os.makedirs(ATLAS_DIR, exist_ok=True)
        img.filepath_raw = os.path.join(ATLAS_DIR, "White.png")
        img.file_format = "PNG"
        img.save()
    return img


def _join(objs, name):
    objs = [o for o in objs if o.type == "MESH"]
    bpy.ops.object.select_all(action="DESELECT")
    for o in objs:
        o.select_set(True)
    bpy.context.view_layer.objects.active = objs[0]
    bpy.ops.object.join()
    obj = bpy.context.view_layer.objects.active
    obj.name = name
    bpy.ops.object.transform_apply(location=False, rotation=True, scale=True)
    return obj


def make_light_meshes(taken):
    """Give each animated emitter a flat white-textured material that tells the app what to play.

    The name is "Anim_<pattern>_<RRGGBB>_<n>": the colour the emitter shows when looked at
    directly (as the bake would have saved it), linear 0-255, and n, which offsets the
    pattern (for the step lights it is the row, so that the light can climb the aisle).
    The engine draws a plain material black, and the app sets the colour through the texture.
    """
    white = _white_image()
    meshes, seq = [], 0
    for mat, objs in taken.items():
        pattern = ANIMATED[material_stem(mat)]
        bsdf = mat.node_tree.nodes["Principled BSDF"]
        colour = tuple(bsdf.inputs["Emission Color"].default_value)[:3]
        strength = bsdf.inputs["Emission Strength"].default_value
        rgb = tuple(min(c * strength, 1.0) for c in colour)
        if "_r" in mat.name:
            index = int(mat.name.split("_r")[1])
        else:
            index = 100 + seq
            seq += 1
        name = "Anim_%s_%02X%02X%02X_%d" % ((pattern,) + tuple(round(c * 255) for c in rgb) + (index,))
        flat = bpy.data.materials.new(name)
        flat.use_nodes = True
        fbsdf = flat.node_tree.nodes["Principled BSDF"]
        fbsdf.inputs["Roughness"].default_value = 1.0
        tex = flat.node_tree.nodes.new("ShaderNodeTexImage")
        tex.image = white
        flat.node_tree.links.new(tex.outputs["Color"], fbsdf.inputs["Base Color"])
        for obj in objs:
            obj.data.materials.clear()
            obj.data.materials.append(flat)
        meshes.append(_join(objs, name))
    log(f"{len(meshes)} animated light meshes")
    return meshes


def _curved_strip(name, x0, x1, rows, mat_name):
    """A panel that follows the screen wall's curve, with a picture mapped across it.

    `rows` is a list of (y_offset_from_wall, z, v): two or more rows of vertices along the
    panel, v being the picture's vertical coordinate (0..1, up) at that row. The picture's
    horizontal coordinate is (x - x0) / (x1 - x0).
    """
    n = max(1, round((x1 - x0) / CURVE_STEP))
    xs = [x0 + (x1 - x0) * i / n for i in range(n + 1)]
    verts, uvs = [], []
    for x in xs:
        for off, z, v in rows:
            verts.append((x, sag(x) + off, z))
            uvs.append(((x - x0) / (x1 - x0), v))
    faces = []
    k = len(rows)
    for i in range(n):
        for r in range(k - 1):
            a, b = i * k + r, (i + 1) * k + r
            faces.append((a, b, b + 1, a + 1))
    mesh = bpy.data.meshes.new(name)
    mesh.from_pydata(verts, [], faces)
    uv = mesh.uv_layers.new(name="UVMap")
    for loop in mesh.loops:
        uv.data[loop.index].uv = uvs[loop.vertex_index]
    mat = bpy.data.materials.new(mat_name)
    mat.use_nodes = True
    tex = mat.node_tree.nodes.new("ShaderNodeTexImage")
    tex.image = _white_image()
    mat.node_tree.links.new(tex.outputs["Color"], mat.node_tree.nodes["Principled BSDF"].inputs["Base Color"])
    mesh.materials.append(mat)
    obj = bpy.data.objects.new(name, mesh)
    bpy.context.scene.collection.objects.link(obj)
    return obj


def build_glow_panel():
    return _curved_strip("Glow_Screen", GLOW_X0, GLOW_X1,
                         [(GLOW_Y, GLOW_Z0, 0.0), (GLOW_Y, GLOW_Z1, 1.0)], "Glow_Screen")


def build_floor_glow_panel():
    """The stage floor in front of the screen, painted by the app with the film's reflection.

    Row 0 of its picture is the far edge (y1), the last row the foot of the screen (y0);
    y0 and y1 are distances from the curved wall.
    """
    z = FLOOR_GLOW_Z
    return _curved_strip("Glow_Floor", FLOOR_GLOW_X0, FLOOR_GLOW_X1,
                         [(FLOOR_GLOW_Y0, z, 0.0), (FLOOR_GLOW_Y1, z, 1.0)], "Glow_Floor")


# The wave of colour that crosses the room (LightWave.kt: MULTIPLEX must agree). Two panels on the
# side walls and one under the ceiling, each painted by the app with the screen's colour as it was
# when the wave left the screen, so a new colour sweeps from the front to the back.
WAVE_Y0, WAVE_Y1 = 2.0, DEPTH
WAVE_WALL_X = HALF_W - 0.5        # in front of the pilasters, the sconces and the speakers (0.26 m deep)
WAVE_CEIL_Z = CEIL - 0.03


def _grid_panel(name, cols, rows, point, uv):
    """A panel of cols x rows quads: point(u, v) is a vertex's place, uv(u, v) its picture coordinate."""
    verts, uvs = [], []
    for c in range(cols + 1):
        for r in range(rows + 1):
            verts.append(point(c / cols, r / rows))
            uvs.append(uv(c / cols, r / rows))
    faces = [(c * (rows + 1) + r, (c + 1) * (rows + 1) + r,
              (c + 1) * (rows + 1) + r + 1, c * (rows + 1) + r + 1)
             for c in range(cols) for r in range(rows)]
    mesh = bpy.data.meshes.new(name)
    mesh.from_pydata(verts, [], faces)
    layer = mesh.uv_layers.new(name="UVMap")
    for loop in mesh.loops:
        layer.data[loop.index].uv = uvs[loop.vertex_index]
    mat = bpy.data.materials.new(name)
    mat.use_nodes = True
    tex = mat.node_tree.nodes.new("ShaderNodeTexImage")
    tex.image = _white_image()
    mat.node_tree.links.new(tex.outputs["Color"], mat.node_tree.nodes["Principled BSDF"].inputs["Base Color"])
    mesh.materials.append(mat)
    obj = bpy.data.objects.new(name, mesh)
    bpy.context.scene.collection.objects.link(obj)
    return obj


def build_wave_panels():
    """Glow_WallL, Glow_WallR (u: front to back, v: bottom to top) and Glow_Ceiling (v: left to right)."""
    panels = []
    for name, s in (("Glow_WallL", -1), ("Glow_WallR", 1)):
        def point(u, v, s=s):
            y = WAVE_Y0 + (WAVE_Y1 - WAVE_Y0) * u
            z_low = max(0.0, rake(y) - 0.3)
            return (s * WAVE_WALL_X, y, z_low + (COVE_Z - z_low) * v)
        panels.append(_grid_panel(name, 56, 1, point, lambda u, v: (u, v)))
    panels.append(_grid_panel(
        "Glow_Ceiling", 56, 1,
        lambda u, v: (-HALF_W + 2 * HALF_W * v, WAVE_Y0 + (WAVE_Y1 - WAVE_Y0) * u, WAVE_CEIL_Z),
        lambda u, v: (u, v)))
    return panels


def build_ceiling_glow_panel():
    """The ceiling in front of the screen, painted by the app with the light of the picture's top edge.

    Row 0 of its picture is the far edge (y1), the last row is against the screen wall (y0);
    y0 and y1 are distances from the curved wall.
    """
    z = CEILING_GLOW_Z
    return _curved_strip("Glow_CeilingFront", CEILING_GLOW_X0, CEILING_GLOW_X1,
                         [(CEILING_GLOW_Y0, z, 0.0), (CEILING_GLOW_Y1, z, 1.0)], "Glow_CeilingFront")


def build_top_glow_panel():
    """A sheet in front of the cove fascia above the screen; row 0 of its picture is the top (z1)."""
    return _curved_strip("Glow_Top", TOP_GLOW_X0, TOP_GLOW_X1,
                         [(TOP_GLOW_Y, TOP_GLOW_Z0, 0.0), (TOP_GLOW_Y, TOP_GLOW_Z1, 1.0)], "Glow_Top")



# ── Bake + export ──────────────────────────────────────────────────

def unwrap(obj):
    bpy.ops.object.select_all(action="DESELECT")
    obj.select_set(True)
    bpy.context.view_layer.objects.active = obj
    obj.data.uv_layers.new(name="Lightmap")
    bpy.ops.object.mode_set(mode="EDIT")
    bpy.ops.mesh.select_all(action="SELECT")
    t = time.time()
    bpy.ops.uv.smart_project(angle_limit=math.radians(66), island_margin=0.0016,
                             area_weight=0.0, correct_aspect=True, scale_to_bounds=False)
    bpy.ops.object.mode_set(mode="OBJECT")
    log(f"  Unwrapped {obj.name} ({time.time() - t:.1f}s)")


def bake_atlas(atlas, obj, size, samples):
    img = bpy.data.images.new(f"Atlas_{atlas}", size, size, alpha=False)
    for mat in obj.data.materials:
        nt = mat.node_tree
        node = nt.nodes.get("BakeTarget") or nt.nodes.new("ShaderNodeTexImage")
        node.name = "BakeTarget"
        node.image = img
        for n in nt.nodes:
            n.select = False
        node.select = True
        nt.nodes.active = node
    bpy.ops.object.select_all(action="DESELECT")
    obj.select_set(True)
    bpy.context.view_layer.objects.active = obj
    sc = bpy.context.scene
    sc.cycles.samples = samples
    sc.cycles.use_denoising = True
    sc.render.bake.margin = max(4, size // 256)
    sc.render.bake.use_clear = True
    t = time.time()
    bpy.ops.object.bake(type="COMBINED")
    os.makedirs(ATLAS_DIR, exist_ok=True)
    path = os.path.join(ATLAS_DIR, f"Atlas_{atlas}{'_movie' if MOVIE else ''}.png")
    img.filepath_raw = path
    img.file_format = "PNG"
    img.save()
    log(f"  Baked {atlas} {size}px, {samples} samples ({time.time() - t:.1f}s) -> {path}")
    return path


def export_glb(objs, atlas_paths, extra=()):
    for atlas, obj in objs.items():
        img = bpy.data.images.load(atlas_paths[atlas], check_existing=False)
        mat, nt, bsdf = _new_mat(f"Theater_{atlas}")
        tex = nt.nodes.new("ShaderNodeTexImage")
        tex.image = img
        nt.links.new(tex.outputs["Color"], bsdf.inputs["Base Color"])
        obj.data.materials.clear()
        obj.data.materials.append(mat)
        obj.data.polygons.foreach_set("material_index", [0] * len(obj.data.polygons))
        obj.data.update()
    bpy.ops.object.select_all(action="DESELECT")
    for obj in list(objs.values()) + list(extra):
        obj.select_set(True)
    bpy.ops.export_scene.gltf(filepath=GLB_OUTPUT, use_selection=True, export_format="GLB",
                              export_apply=True, export_image_format="AUTO",
                              export_materials="EXPORT", export_lights=False)
    os.makedirs(os.path.dirname(APP_GLB), exist_ok=True)
    shutil.copy2(GLB_OUTPUT, APP_GLB)
    log(f"Exported {GLB_OUTPUT} ({os.path.getsize(GLB_OUTPUT) / 1e6:.1f} MB) and copied to app assets")


def verify_glb(views, out_dir, res):
    """Re-import the exported GLB and render it shadeless — what the device shows."""
    reset_scene()
    bpy.ops.import_scene.gltf(filepath=GLB_OUTPUT)
    for mat in bpy.data.materials:
        if not mat.use_nodes:
            continue
        nt = mat.node_tree
        tex = next((n for n in nt.nodes if n.bl_idname == "ShaderNodeTexImage"), None)
        out = next((n for n in nt.nodes if n.bl_idname == "ShaderNodeOutputMaterial"), None)
        if not tex or not out:
            continue
        if mat.name.startswith("Glow_"):
            for ob in bpy.data.objects:   # painted by the app, black until then
                if ob.name.startswith("Glow_"):
                    ob.hide_render = True
            continue
        em = nt.nodes.new("ShaderNodeEmission")
        if mat.name.startswith("Anim_"):
            hex_colour = mat.name.split("_")[2]
            em.inputs["Color"].default_value = (*[int(hex_colour[i:i + 2], 16) / 255 for i in (0, 2, 4)], 1.0)
        else:
            nt.links.new(tex.outputs["Color"], em.inputs["Color"])
        nt.links.new(em.outputs["Emission"], out.inputs["Surface"])
    tris = sum(len(p.vertices) - 2 for o in bpy.data.objects if o.type == "MESH"
               for p in o.data.polygons)
    log(f"GLB re-imported: {len([o for o in bpy.data.objects if o.type == 'MESH'])} meshes, "
        f"{tris} tris, {len(bpy.data.images)} images")
    add_preview_screen()
    render_views(views, out_dir, "glb", res, 8)


# ── Main ───────────────────────────────────────────────────────────

def parse_args():
    a = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
    o = {"preview": [], "verify": [], "res": (1280, 720), "samples": 64, "bake": False,
         "bake_samples": 384, "atlas_scale": 1.0, "out": os.path.join(ASSET_DIR, "theater_v2"),
         "save_blend": False, "light": 1.0, "movie": False}
    i = 0
    while i < len(a):
        k = a[i]
        if k in ("--preview", "--verify"):
            o[k[2:]] = a[i + 1].split(","); i += 2
        elif k == "--res":
            w, h = a[i + 1].lower().split("x"); o["res"] = (int(w), int(h)); i += 2
        elif k == "--samples":
            o["samples"] = int(a[i + 1]); i += 2
        elif k == "--bake-samples":
            o["bake_samples"] = int(a[i + 1]); i += 2
        elif k == "--atlas-scale":
            o["atlas_scale"] = float(a[i + 1]); i += 2
        elif k == "--light":
            o["light"] = float(a[i + 1]); i += 2
        elif k == "--out":
            o["out"] = a[i + 1]; i += 2
        elif k == "--movie-dim":
            o["movie_dim"] = float(a[i + 1]); i += 2
        elif k == "--movie":
            o["movie"] = True; i += 1
        elif k == "--bake":
            o["bake"] = True; i += 1
        elif k == "--save-blend":
            o["save_blend"] = True; i += 1
        else:
            i += 1
    return o


def main():
    global MOVIE, MOVIE_DIM, GLB_OUTPUT, APP_GLB
    o = parse_args()
    MOVIE_DIM = o.get("movie_dim", 1.0)
    if o["movie"]:
        MOVIE = True
        GLB_OUTPUT = GLB_OUTPUT.replace(".glb", "_movie.glb")
        APP_GLB = APP_GLB.replace(".glb", "_movie.glb")
    t0 = time.time()
    use_gpu()
    objs = build_scene(o["light"])

    if o["preview"]:
        screen = add_preview_screen()
        render_views(o["preview"], o["out"], "preview", o["res"], o["samples"])
        bpy.data.objects.remove(screen)

    if o["save_blend"]:
        path = os.path.join(ASSET_DIR, "cinema_multiplex_v2.blend")
        bpy.ops.wm.save_as_mainfile(filepath=path)
        log(f"Saved {path}")

    if o["bake"]:
        animated = split_animated(objs)
        log("Unwrapping lightmap UVs...")
        for obj in objs.values():
            unwrap(obj)
        log("Baking atlases...")
        paths = {}
        for atlas, obj in objs.items():
            size = max(256, int(ATLASES[atlas] * o["atlas_scale"]))
            paths[atlas] = bake_atlas(atlas, obj, size, o["bake_samples"])
        lights = make_light_meshes(animated)
        if MOVIE:
            lights.append(build_glow_panel())   # only shown while a film plays
            lights.append(build_floor_glow_panel())
            lights.append(build_ceiling_glow_panel())
            lights.append(build_top_glow_panel())
            lights.extend(build_wave_panels())
        export_glb(objs, paths, lights)
        if o["verify"]:
            verify_glb(o["verify"], o["out"], o["res"])

    log(f"Done in {time.time() - t0:.1f}s")


if __name__ == "__main__":
    main()
