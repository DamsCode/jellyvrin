# ABOUTME: Builds the Panorama room: the Multiplex's screen and seats in a dark hall with screens on its side walls.
# ABOUTME: Self-contained Blender script; flat colours only (the app lights nothing): no baking, so it runs in seconds.
"""
    blender --background --factory-startup --python scripts/build_panorama.py -- [--verify OUT_DIR]

Writes assets/cinema_panorama.glb and copies it to the app's assets.

Same conventions as scripts/build_theater.py: the screen wall is at Y=0, the room extends +Y to 30 m,
X is sideways, Z up, the ceiling is at 10 m, and the seat rows are the Multiplex's, so that the
app's seat distances stay valid.

The side screens are two materials, "Panel_P" (the model's +x wall) and "Panel_M", each one strip of
PANELS pictures side by side: panel k takes the strip's k-th slice (PanelWall.kt: PANORAMA must agree).
The app paints those strips with the colours of the film's edges.
"""

import math
import os
import shutil
import sys

import bpy
from mathutils import Vector

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
ASSET_DIR = os.path.normpath(os.path.join(SCRIPT_DIR, "..", "assets"))
FLAT_DIR = os.path.join(ASSET_DIR, "panorama")
GLB_OUTPUT = os.path.join(ASSET_DIR, "cinema_panorama.glb")
APP_GLB = os.path.normpath(os.path.join(SCRIPT_DIR, "..", "app", "src", "main", "assets", "cinema_panorama.glb"))

HALF_W = 8.5
DEPTH = 30.0
CEIL = 10.0
ROW0_Y, PITCH, RISE, NROWS = 5.0, 1.07, 0.2275, 19      # the Multiplex's rows
TREAD0 = ROW0_Y - 0.57
SEAT_PITCH_X = 0.6083
SEATS_PER_ROW = 21

# PanelWall.PANORAMA
PANELS = 7
PANEL_FIRST_Y, PANEL_PITCH, PANEL_W = 3.2, 3.4, 2.3
PANEL_Z0, PANEL_Z1 = 2.2, 7.2
PANEL_X = HALF_W - 0.1           # the screens' surface; the pillars stand in front of it
PILLAR_D = 0.4                   # how far the pillars stand out of the wall

# Flat colours as 0-255 bytes: the app draws them as they are
COLOURS = {
    "wall": (5, 5, 8),
    "front": (3, 3, 5),
    "ceiling": (6, 6, 9),
    "floor": (7, 8, 16),
    "step": (13, 17, 38),
    "pillar": (11, 11, 17),
    "trim": (30, 32, 44),
    "seat": (4, 6, 18),
    "seat_rim": (14, 24, 64),
    "stage": (8, 8, 12),
}


def log(msg):
    print(f"[panorama] {msg}", flush=True)


def flat_material(name, rgb):
    """A material of one flat colour: the engine draws a plain material colour black, so it is a texture."""
    os.makedirs(FLAT_DIR, exist_ok=True)
    img = bpy.data.images.new(f"Flat_{name}", 4, 4, alpha=False)
    img.colorspace_settings.name = "Non-Color"      # the bytes stay as written
    img.pixels = ([c / 255.0 for c in rgb] + [1.0]) * 16
    img.filepath_raw = os.path.join(FLAT_DIR, f"Flat_{name}.png")
    img.file_format = "PNG"
    img.save()
    return image_material(f"Flat_{name}", img)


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


class Soup:
    """Polygons with a material each, built into one mesh object."""

    def __init__(self, name):
        self.name = name
        self.v, self.f, self.m, self.uv = [], [], [], []
        self.mats = []

    def quad(self, pts, mat, uvs=None):
        base = len(self.v)
        self.v.extend(tuple(p) for p in pts)
        self.f.append(tuple(range(base, base + len(pts))))
        if mat not in self.mats:
            self.mats.append(mat)
        self.m.append(self.mats.index(mat))
        self.uv.append(uvs or [(0.0, 0.0)] * len(pts))

    def box(self, mn, mx, mat, faces="xXyYzZ", over=None):
        x0, y0, z0 = mn
        x1, y1, z1 = mx
        sides = {
            "x": [(x0, y0, z0), (x0, y1, z0), (x0, y1, z1), (x0, y0, z1)],
            "X": [(x1, y0, z0), (x1, y1, z0), (x1, y1, z1), (x1, y0, z1)],
            "y": [(x0, y0, z0), (x1, y0, z0), (x1, y0, z1), (x0, y0, z1)],
            "Y": [(x0, y1, z0), (x1, y1, z0), (x1, y1, z1), (x0, y1, z1)],
            "z": [(x0, y0, z0), (x1, y0, z0), (x1, y1, z0), (x0, y1, z0)],
            "Z": [(x0, y0, z1), (x1, y0, z1), (x1, y1, z1), (x0, y1, z1)],
        }
        over = over or {}
        for key in faces:
            self.quad(sides[key], over.get(key, mat))

    def build(self, materials):
        mesh = bpy.data.meshes.new(self.name)
        mesh.from_pydata(self.v, [], self.f)
        for name in self.mats:
            mesh.materials.append(materials[name])
        mesh.polygons.foreach_set("material_index", self.m)
        layer = mesh.uv_layers.new(name="UVMap")
        for poly in mesh.polygons:
            for k, loop in enumerate(poly.loop_indices):
                layer.data[loop].uv = self.uv[poly.index][k]
        mesh.update()
        obj = bpy.data.objects.new(self.name, mesh)
        bpy.context.scene.collection.objects.link(obj)
        log(f"  {self.name}: {len(mesh.vertices)} verts, {len(mesh.polygons)} polys")
        return obj


def tread_y(k):
    return TREAD0 + PITCH * k


def panel_span(k):
    centre = PANEL_FIRST_Y + PANEL_PITCH * k
    return centre - PANEL_W / 2, centre + PANEL_W / 2


def build_hall():
    g = Soup("Panorama_Hall")
    # Floor: a flat front, then one tread a row with a lit nose
    g.quad([(-HALF_W, 0, 0), (HALF_W, 0, 0), (HALF_W, tread_y(1), 0), (-HALF_W, tread_y(1), 0)], "floor")
    for k in range(1, NROWS + 1):
        y0 = tread_y(k)
        y1 = DEPTH if k == NROWS else tread_y(k + 1)
        h0, h1 = (k - 1) * RISE, k * RISE
        g.quad([(-HALF_W, y0, h1), (HALF_W, y0, h1), (HALF_W, y1, h1), (-HALF_W, y1, h1)], "floor")
        g.quad([(-HALF_W, y0, h0), (HALF_W, y0, h0), (HALF_W, y0, h1), (-HALF_W, y0, h1)], "step")
    # Stage under the screen
    g.box((-HALF_W, 0.0, 0.0), (HALF_W, 1.25, 0.6), "stage", faces="YZ")
    # Shell
    g.quad([(-HALF_W, 0, 0), (HALF_W, 0, 0), (HALF_W, 0, CEIL), (-HALF_W, 0, CEIL)], "front")
    g.quad([(-HALF_W, DEPTH, 0), (HALF_W, DEPTH, 0), (HALF_W, DEPTH, CEIL), (-HALF_W, DEPTH, CEIL)], "wall")
    g.quad([(-HALF_W, 0, CEIL), (HALF_W, 0, CEIL), (HALF_W, DEPTH, CEIL), (-HALF_W, DEPTH, CEIL)], "ceiling")
    for s in (-1, 1):
        g.quad([(s * HALF_W, 0, 0), (s * HALF_W, DEPTH, 0), (s * HALF_W, DEPTH, CEIL), (s * HALF_W, 0, CEIL)], "wall")
        # Pillars between the screens, and a lintel and a sill for each screen, standing out of the wall
        x0, x1 = (HALF_W - PILLAR_D, HALF_W) if s > 0 else (-HALF_W, -HALF_W + PILLAR_D)
        edges = [0.0]
        for k in range(PANELS):
            a, b = panel_span(k)
            g.box((x0, edges[-1], 0.0), (x1, a, CEIL), "pillar", faces="xXyY")
            edges.append(b)
            g.box((x0, a, PANEL_Z1), (x1, b, CEIL), "pillar", faces="xXyYz")
            g.box((x0, a, 0.0), (x1, b, PANEL_Z0), "pillar", faces="xXyYZ")
            # a thin trim round the opening, on the face toward the room
            inner = x0 if s > 0 else x1
            t = 0.04
            for (ya, yb, za, zb) in ((a, b, PANEL_Z1 - t, PANEL_Z1), (a, b, PANEL_Z0, PANEL_Z0 + t),
                                     (a, a + t, PANEL_Z0, PANEL_Z1), (b - t, b, PANEL_Z0, PANEL_Z1)):
                g.quad([(inner, ya, za), (inner, yb, za), (inner, yb, zb), (inner, ya, zb)], "trim")
        g.box((x0, edges[-1], 0.0), (x1, DEPTH, CEIL), "pillar", faces="xXyY")
    return g


def seat_boxes(g, y, z, x):
    # base, cushion, and a back with a lit rim along its top and the cushion's nose
    g.box((x - 0.05, y + 0.20, z), (x + 0.05, y + 0.30, z + 0.33), "seat", faces="xXyY")
    g.box((x - 0.255, y, z + 0.33), (x + 0.255, y + 0.46, z + 0.475), "seat", faces="xXyYz",
          over={"y": "seat_rim"})
    g.box((x - 0.26, y + 0.42, z + 0.30), (x + 0.26, y + 0.52, z + 0.92), "seat", faces="xXyYz")
    g.box((x - 0.26, y + 0.42, z + 0.92), (x + 0.26, y + 0.52, z + 1.02), "seat_rim", faces="xXyYZ")
    g.quad([(x - 0.255, y, z + 0.475), (x + 0.255, y, z + 0.475), (x + 0.255, y + 0.42, z + 0.475),
            (x - 0.255, y + 0.42, z + 0.475)], "seat")


def build_seats():
    g = Soup("Panorama_Seats")
    mid = (SEATS_PER_ROW - 1) / 2
    for k in range(NROWS):
        y, z = ROW0_Y + PITCH * k, k * RISE
        for i in range(SEATS_PER_ROW):
            seat_boxes(g, y, z, SEAT_PITCH_X * (i - mid))
    return g


def build_panels(white, side):
    """The strip of screens on one wall: side +1 is the model's +x wall ("Panel_P"), -1 the other ("Panel_M")."""
    name = "Panel_P" if side > 0 else "Panel_M"
    g = Soup(name)
    for k in range(PANELS):
        a, b = panel_span(k)
        u0, u1 = k / PANELS, (k + 1) / PANELS
        x = side * PANEL_X
        # u runs from the screen wall to the back; v is 1 at the top (row 0 of the picture)
        g.quad([(x, a, PANEL_Z0), (x, b, PANEL_Z0), (x, b, PANEL_Z1), (x, a, PANEL_Z1)], name,
               uvs=[(u0, 0.0), (u1, 0.0), (u1, 1.0), (u0, 1.0)])
    return g


# The colour that washes the walls and ceiling, and the stage's reflection (LightWave.PANORAMA and
# ScreenGlow.PANORAMA.floor must agree). Same names as the Multiplex's: the app finds them and paints them.
WAVE_Y0, WAVE_Y1 = 2.0, DEPTH
WAVE_WALL_X = HALF_W - PILLAR_D - 0.05      # in front of the pillars
FLOOR_GLOW_X0, FLOOR_GLOW_X1, FLOOR_GLOW_Y0, FLOOR_GLOW_Y1, FLOOR_GLOW_Z = -7.4, 7.4, 0.05, 1.25, 0.605


def build_light_panels(white, materials):
    """Glow_WallL, Glow_WallR (u: front to back, v: up), Glow_Ceiling (u: front to back) and Glow_Floor."""
    objs = []
    top = CEIL - 0.04
    for name, s in (("Glow_WallL", -1), ("Glow_WallR", 1)):
        materials[name] = image_material(name, white)
        g = Soup(name)
        x = s * WAVE_WALL_X
        g.quad([(x, WAVE_Y0, 0.0), (x, WAVE_Y1, 0.0), (x, WAVE_Y1, top), (x, WAVE_Y0, top)], name,
               uvs=[(0, 0), (1, 0), (1, 1), (0, 1)])
        objs.append(g)
    materials["Glow_Ceiling"] = image_material("Glow_Ceiling", white)
    g = Soup("Glow_Ceiling")
    xw, z = HALF_W - 0.05, CEIL - 0.03
    g.quad([(-xw, WAVE_Y0, z), (xw, WAVE_Y0, z), (xw, WAVE_Y1, z), (-xw, WAVE_Y1, z)], "Glow_Ceiling",
           uvs=[(0, 0), (0, 1), (1, 1), (1, 0)])
    objs.append(g)
    materials["Glow_Floor"] = image_material("Glow_Floor", white)
    g = Soup("Glow_Floor")
    z = FLOOR_GLOW_Z
    # u across, v: 0 against the screen wall, 1 at the far edge (row 0 of the picture)
    g.quad([(FLOOR_GLOW_X0, FLOOR_GLOW_Y0, z), (FLOOR_GLOW_X1, FLOOR_GLOW_Y0, z),
            (FLOOR_GLOW_X1, FLOOR_GLOW_Y1, z), (FLOOR_GLOW_X0, FLOOR_GLOW_Y1, z)], "Glow_Floor",
           uvs=[(0, 0), (1, 0), (1, 1), (0, 1)])
    objs.append(g)
    return objs


def reset_scene():
    bpy.ops.wm.read_factory_settings(use_empty=True)


def export():
    bpy.ops.object.select_all(action="DESELECT")
    for obj in bpy.data.objects:
        if obj.type == "MESH":
            obj.select_set(True)
    bpy.ops.export_scene.gltf(filepath=GLB_OUTPUT, use_selection=True, export_format="GLB",
                              export_apply=True, export_image_format="AUTO",
                              export_materials="EXPORT", export_lights=False)
    os.makedirs(os.path.dirname(APP_GLB), exist_ok=True)
    shutil.copy2(GLB_OUTPUT, APP_GLB)
    log(f"Exported {GLB_OUTPUT} ({os.path.getsize(GLB_OUTPUT) / 1e6:.1f} MB) and copied to app assets")


def verify(out_dir):
    """Re-import the GLB and draw it flat, as the app does, from the Multiplex's middle seat."""
    reset_scene()
    bpy.ops.import_scene.gltf(filepath=GLB_OUTPUT)
    # stand-ins for what the app draws: the film's picture and some colour on the side screens
    scene = bpy.context.scene
    names = [o.name for o in bpy.data.objects if o.type == "MESH"]
    log("objects in the GLB: " + ", ".join(sorted(names)))
    mats = sorted({m.name for o in bpy.data.objects if o.type == "MESH" for m in o.data.materials})
    log("materials in the GLB: " + ", ".join(mats))
    screen = bpy.data.meshes.new("VerifyScreen")
    screen.from_pydata([(-6.9, 0.3, 1.15), (6.9, 0.3, 1.15), (6.9, 0.3, 7.0), (-6.9, 0.3, 7.0)], [], [(0, 1, 2, 3)])
    obj = bpy.data.objects.new("VerifyScreen", screen)
    scene.collection.objects.link(obj)
    mat = bpy.data.materials.new("VerifyScreen")
    mat.diffuse_color = (0.05, 0.4, 0.8, 1.0)
    screen.materials.append(mat)
    for o in bpy.data.objects:
        if o.type == "MESH" and o.name.startswith("Panel_"):
            pm = bpy.data.materials.new("Tint_" + o.name)
            pm.diffuse_color = (0.04, 0.3, 0.6, 1.0)
            o.data.materials.clear()
            o.data.materials.append(pm)
    for o in bpy.data.objects:
        if o.type == "MESH" and o.name.startswith("Glow_"):
            o.hide_render = True        # drawn by the app, and white until it paints them
    cam = bpy.data.cameras.new("Cam")
    cam.lens = 18
    cam_obj = bpy.data.objects.new("Cam", cam)
    scene.collection.objects.link(cam_obj)
    cam_obj.location = (0.0, 14.63, 9 * RISE + 1.08)
    scene.camera = cam_obj
    scene.render.engine = "BLENDER_WORKBENCH"
    scene.display.shading.light = "FLAT"
    scene.display.shading.color_type = "TEXTURE"
    scene.render.resolution_x, scene.render.resolution_y = 1600, 900
    os.makedirs(out_dir, exist_ok=True)
    for name, yaw in (("ahead", 0), ("turned", 55)):
        cam_obj.rotation_euler = (math.radians(90), 0, math.radians(180 + yaw))
        scene.render.filepath = os.path.join(out_dir, f"panorama_{name}.png")
        bpy.ops.render.render(write_still=True)
        log(f"Rendered {scene.render.filepath}")


def main():
    argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
    verify_dir = argv[argv.index("--verify") + 1] if "--verify" in argv else None
    reset_scene()
    materials = {name: flat_material(name, rgb) for name, rgb in COLOURS.items()}
    # The seats' rims are lit by the film: the app finds them by this name and sets their colour
    materials["seat_rim"].name = "Seat_Rim"
    # The screens' own pictures start white; the app paints over them
    white = bpy.data.images.new("White", 4, 4, alpha=False)
    white.colorspace_settings.name = "Non-Color"
    white.pixels = [1.0] * 64
    white.filepath_raw = os.path.join(FLAT_DIR, "White.png")
    white.file_format = "PNG"
    white.save()
    materials["Panel_P"] = image_material("Panel_P", white)
    materials["Panel_M"] = image_material("Panel_M", white)
    # The soup's materials are keyed by the names used above
    flat = {k: v for k, v in materials.items()}
    build_hall().build(flat)
    build_seats().build(flat)
    build_panels(white, +1).build(flat)
    build_panels(white, -1).build(flat)
    for soup in build_light_panels(white, flat):
        soup.build(flat)
    export()
    if verify_dir:
        verify(verify_dir)


if __name__ == "__main__":
    main()
