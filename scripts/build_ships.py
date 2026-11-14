"""Hover vehicles that fly past the Night City Capsule's window.

Four designs, each about 1 m long with its nose along +Z once exported (the app scales
them): a sleek coupe, a police interceptor, a cargo hauler and a passenger shuttle. Each
is lit by coloured lights in Blender and baked into one small texture, because the app
draws models unlit.

    blender --background --factory-startup --python scripts/build_ships.py -- [--samples 96]
"""
import math
import os
import shutil
import sys
import time

import bpy
from mathutils import Vector

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import concept_future_room as room  # noqa: E402

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
ASSET_DIR = os.path.normpath(os.path.join(SCRIPT_DIR, "..", "assets"))
OUT_DIR = os.path.join(ASSET_DIR, "ships")
APP_ASSETS = os.path.normpath(os.path.join(SCRIPT_DIR, "..", "app", "src", "main", "assets"))

CYAN, MAGENTA, AMBER, VIOLET = room.CYAN, room.MAGENTA, room.AMBER, room.VIOLET
RED, BLUE, WARM = (1.0, 0.05, 0.04), (0.1, 0.25, 1.0), (1.0, 0.75, 0.4)
TEX = 512


def log(msg):
    print(f"[ships] {msg}", flush=True)


class M:
    """Materials shared by the designs."""

    def __init__(self):
        self.body = room.mat_surface("ShipBody", (0.045, 0.048, 0.06), 0.28, 0.85)
        self.body_light = room.mat_surface("ShipBodyLight", (0.55, 0.57, 0.62), 0.3, 0.7)
        self.dark = room.mat_surface("ShipDark", (0.01, 0.011, 0.014), 0.5, 0.5)
        self.glass = room.mat_emit("ShipGlass", (0.04, 0.12, 0.3), 1.0)
        self.head = room.mat_emit("ShipHead", (1.0, 0.95, 0.85), 1.5)
        self.tail = room.mat_emit("ShipTail", RED, 1.4)
        self.cyan = room.mat_emit("ShipCyan", CYAN, 1.3)
        self.magenta = room.mat_emit("ShipMagenta", MAGENTA, 1.3)
        self.amber = room.mat_emit("ShipAmber", AMBER, 1.3)
        self.violet = room.mat_emit("ShipViolet", VIOLET, 1.3)
        self.red = room.mat_emit("ShipRed", RED, 1.5)
        self.blue = room.mat_emit("ShipBlue", BLUE, 1.5)
        self.window = room.mat_emit("ShipWindow", WARM, 1.1)


def ellipsoid(name, centre, radii, mat):
    bpy.ops.mesh.primitive_uv_sphere_add(segments=28, ring_count=14, radius=1.0, location=centre)
    obj = bpy.context.active_object
    obj.name = name
    obj.scale = radii
    obj.data.materials.append(mat)
    bpy.ops.object.shade_smooth()
    return obj


def slab(name, centre, size, mat, rot=(0, 0, 0), bevel=0.01):
    obj = room.rbox(name, centre, size, rot, mat)
    if bevel:
        bpy.context.view_layer.objects.active = obj
        mod = obj.modifiers.new("Bevel", "BEVEL")
        mod.width = min(bevel, min(size) * 0.4)
        mod.segments = 3
        bpy.ops.object.shade_smooth()
        bpy.ops.object.modifier_apply(modifier=mod.name)
    return obj


def thruster(centre, radius, mat, housing, axis="Z"):
    """A glowing disc in a dark collar. axis: which way the exhaust points (Z = down)."""
    rot = (0, 0, 0) if axis == "Z" else (math.pi / 2, 0, 0)
    room.cyl("Collar", centre, radius * 1.35, radius * 0.9, rot, housing, verts=24)
    drop = Vector(centre) + (Vector((0, 0, -radius * 0.45)) if axis == "Z" else Vector((0, radius * 0.45, 0)))
    room.cyl("Exhaust", drop, radius * 0.9, radius * 0.25, rot, mat, verts=24)


# ── The designs ────────────────────────────────────────────────────

def coupe(m, police=False):
    ellipsoid("Hull", (0, 0, 0.065), (0.17, 0.5, 0.062), m.body)
    slab("Belly", (0, 0.02, 0.022), (0.27, 0.82, 0.045), m.dark, bevel=0.012)
    ellipsoid("Canopy", (0, -0.1, 0.112), (0.098, 0.21, 0.058), m.glass)
    for s in (-1, 1):
        slab("Fin", (s * 0.2, 0.33, 0.07), (0.16, 0.22, 0.012), m.body, rot=(0, 0, -s * 0.3))
        slab("Intake", (s * 0.095, -0.2, 0.09), (0.03, 0.12, 0.02), m.dark)
        thruster((s * 0.16, -0.24, 0.02), 0.04, m.cyan, m.dark)
        thruster((s * 0.17, 0.3, 0.02), 0.045, m.cyan, m.dark)
        room.cyl("Head", (s * 0.075, -0.495, 0.07), 0.016, 0.02, (math.pi / 2, 0, 0), m.head, verts=12)
    slab("TailFin", (0, 0.4, 0.15), (0.014, 0.16, 0.13), m.body, bevel=0.006)
    slab("TailBar", (0, 0.497, 0.068), (0.22, 0.012, 0.02), m.tail, bevel=0.004)
    slab("Underglow", (0, 0.0, 0.0), (0.2, 0.6, 0.008), m.magenta, bevel=0.003)
    if police:
        slab("StripeL", (-0.168, 0.0, 0.07), (0.01, 0.55, 0.026), m.body_light, bevel=0.004)
        slab("StripeR", (0.168, 0.0, 0.07), (0.01, 0.55, 0.026), m.body_light, bevel=0.004)
        slab("LightRed", (-0.04, 0.03, 0.183), (0.07, 0.038, 0.022), m.red, bevel=0.006)
        slab("LightBlue", (0.04, 0.03, 0.183), (0.07, 0.038, 0.022), m.blue, bevel=0.006)
        slab("LightBase", (0, 0.03, 0.17), (0.17, 0.05, 0.012), m.dark, bevel=0.004)


def hauler(m):
    slab("Cargo", (0, 0.17, 0.105), (0.32, 0.62, 0.2), m.body, bevel=0.02)
    slab("Cab", (0, -0.31, 0.08), (0.27, 0.32, 0.14), m.body, bevel=0.03)
    slab("Windscreen", (0, -0.462, 0.1), (0.2, 0.012, 0.07), m.glass, bevel=0.006)
    slab("Chassis", (0, 0.0, 0.015), (0.3, 0.92, 0.03), m.dark, bevel=0.01)
    for s in (-1, 1):
        for y, r in ((-0.3, 0.05), (0.4, 0.055)):
            slab("Pod", (s * 0.2, y, 0.04), (0.08, 0.16, 0.06), m.dark, bevel=0.015)
            thruster((s * 0.2, y, 0.01), r, m.amber, m.dark)
        slab("Stripe", (s * 0.163, 0.17, 0.07), (0.008, 0.56, 0.022), m.cyan, bevel=0.003)
        slab("Advert", (s * 0.163, 0.18, 0.14), (0.008, 0.36, 0.08), m.magenta if s < 0 else m.violet, bevel=0.003)
        room.cyl("Head", (s * 0.09, -0.47, 0.06), 0.02, 0.02, (math.pi / 2, 0, 0), m.head, verts=12)
    slab("TailBar", (0, 0.484, 0.12), (0.26, 0.01, 0.026), m.tail, bevel=0.004)
    slab("RoofLight", (0, -0.31, 0.155), (0.12, 0.05, 0.012), m.amber, bevel=0.004)


def shuttle(m):
    slab("Body", (0, 0.02, 0.1), (0.3, 0.92, 0.18), m.body, bevel=0.035)
    ellipsoid("Nose", (0, -0.45, 0.1), (0.15, 0.11, 0.09), m.body)
    ellipsoid("Cockpit", (0, -0.5, 0.115), (0.08, 0.06, 0.045), m.glass)
    slab("Belly", (0, 0.0, 0.015), (0.26, 0.9, 0.03), m.dark, bevel=0.01)
    for s in (-1, 1):
        for k in range(9):
            slab("Window", (s * 0.151, -0.32 + k * 0.085, 0.125), (0.006, 0.058, 0.05), m.window, bevel=0.003)
        slab("Wing", (s * 0.2, 0.3, 0.09), (0.12, 0.26, 0.012), m.body, rot=(0, 0, -s * 0.25))
        thruster((s * 0.1, 0.46, 0.09), 0.055, m.cyan, m.dark, axis="Y")
        thruster((s * 0.17, -0.1, 0.02), 0.04, m.cyan, m.dark)
        thruster((s * 0.17, 0.2, 0.02), 0.04, m.cyan, m.dark)
    slab("RoofStripe", (0, 0.0, 0.192), (0.1, 0.8, 0.008), m.violet, bevel=0.003)
    slab("TailBar", (0, 0.484, 0.12), (0.24, 0.01, 0.024), m.tail, bevel=0.004)
    slab("HeadBar", (0, -0.55, 0.075), (0.16, 0.01, 0.018), m.head, bevel=0.004)


DESIGNS = {"coupe": lambda m: coupe(m), "police": lambda m: coupe(m, police=True),
           "hauler": hauler, "shuttle": shuttle}


# ── Bake and export ────────────────────────────────────────────────

def join_ship(name):
    parts = [o for o in bpy.context.scene.objects if o.type == "MESH" and not o.name.startswith("Ship_")]
    bpy.ops.object.select_all(action="DESELECT")
    for o in parts:
        o.select_set(True)
    bpy.context.view_layer.objects.active = parts[0]
    bpy.ops.object.join()
    obj = bpy.context.view_layer.objects.active
    obj.name = "Ship_" + name
    bpy.ops.object.transform_apply(location=False, rotation=True, scale=True)
    return obj


def add_studio_lights():
    room.area_light("Key", (-1.4, -1.2, 1.8), (1.4, 1.2, -1.8), 110.0, (0.25, 0.75, 1.0), 1.4, 1.4)
    room.area_light("Rim", (1.5, 1.4, 1.0), (-1.5, -1.4, -1.0), 110.0, (1.0, 0.2, 0.6), 1.4, 1.4)
    room.area_light("Top", (0.0, 0.0, 2.2), (0, 0, -1), 40.0, (0.8, 0.85, 1.0), 1.6, 1.6)
    room.area_light("Under", (0.0, 0.0, -1.2), (0, 0, 1), 25.0, (1.0, 0.45, 0.2), 1.2, 1.2)


def unwrap(obj):
    bpy.ops.object.select_all(action="DESELECT")
    obj.select_set(True)
    bpy.context.view_layer.objects.active = obj
    obj.data.uv_layers.new(name="Lightmap")
    bpy.ops.object.mode_set(mode="EDIT")
    bpy.ops.mesh.select_all(action="SELECT")
    bpy.ops.uv.smart_project(angle_limit=math.radians(66), island_margin=0.004, area_weight=0.0,
                             correct_aspect=True, scale_to_bounds=False)
    bpy.ops.object.mode_set(mode="OBJECT")


def bake(obj, name, samples):
    img = bpy.data.images.new(f"Atlas_{name}", TEX, TEX, alpha=False)
    for mat in obj.data.materials:
        nt = mat.node_tree
        node = nt.nodes.new("ShaderNodeTexImage")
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
    sc.render.bake.margin = 6
    sc.render.bake.use_clear = True
    bpy.ops.object.bake(type="COMBINED")
    os.makedirs(OUT_DIR, exist_ok=True)
    path = os.path.join(OUT_DIR, f"Atlas_{name}.png")
    img.filepath_raw = path
    img.file_format = "PNG"
    img.save()
    return path


def texture_only(obj, path, name):
    mat = bpy.data.materials.new("Ship_" + name)
    mat.use_nodes = True
    nt = mat.node_tree
    tex = nt.nodes.new("ShaderNodeTexImage")
    tex.image = bpy.data.images.load(path, check_existing=False)
    nt.links.new(tex.outputs["Color"], nt.nodes["Principled BSDF"].inputs["Base Color"])
    obj.data.materials.clear()
    obj.data.materials.append(mat)
    obj.data.polygons.foreach_set("material_index", [0] * len(obj.data.polygons))
    obj.data.update()


def preview(obj, name):
    """Shadeless render of the baked texture, from three quarters in front: what the headset shows."""
    sc = bpy.context.scene
    for mat in obj.data.materials:
        nt = mat.node_tree
        tex = next(n for n in nt.nodes if n.bl_idname == "ShaderNodeTexImage")
        out = next(n for n in nt.nodes if n.bl_idname == "ShaderNodeOutputMaterial")
        em = nt.nodes.new("ShaderNodeEmission")
        nt.links.new(tex.outputs["Color"], em.inputs["Color"])
        nt.links.new(em.outputs[0], out.inputs["Surface"])
    for lamp in [o for o in sc.objects if o.type == "LIGHT"]:
        bpy.data.objects.remove(lamp)
    cam_data = bpy.data.cameras.new("Cam")
    cam_data.lens = 50
    cam = bpy.data.objects.new("Cam", cam_data)
    cam.location = (-1.1, -1.3, 0.75)
    cam.rotation_euler = (Vector((0, 0, 0.1)) - cam.location).to_track_quat("-Z", "Y").to_euler()
    sc.collection.objects.link(cam)
    sc.camera = cam
    sc.cycles.samples = 16
    sc.view_settings.view_transform = "Standard"
    sc.render.resolution_x, sc.render.resolution_y = 800, 500
    sc.render.filepath = os.path.join(OUT_DIR, f"apercu_{name}.png")
    sc.render.image_settings.file_format = "PNG"
    bpy.ops.render.render(write_still=True)
    bpy.data.objects.remove(cam)


def main():
    a = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
    samples = int(a[a.index("--samples") + 1]) if "--samples" in a else 96
    only = a[a.index("--only") + 1].split(",") if "--only" in a else list(DESIGNS)
    t0 = time.time()
    os.makedirs(OUT_DIR, exist_ok=True)
    for name in only:
        room.reset()
        sc = bpy.context.scene
        sc.world.node_tree.nodes["Background"].inputs["Color"].default_value = (0.04, 0.025, 0.09, 1)
        sc.world.node_tree.nodes["Background"].inputs["Strength"].default_value = 1.0
        m = M()
        DESIGNS[name](m)
        add_studio_lights()
        obj = join_ship(name)
        unwrap(obj)
        path = bake(obj, name, samples)
        texture_only(obj, path, name)
        glb = os.path.join(OUT_DIR, f"ship_{name}.glb")
        bpy.ops.object.select_all(action="DESELECT")
        obj.select_set(True)
        bpy.context.view_layer.objects.active = obj
        bpy.ops.export_scene.gltf(filepath=glb, use_selection=True, export_format="GLB", export_apply=True,
                                  export_image_format="AUTO", export_materials="EXPORT", export_lights=False)
        shutil.copy2(glb, os.path.join(APP_ASSETS, f"ship_{name}.glb"))
        tris = sum(len(p.vertices) - 2 for p in obj.data.polygons)
        log(f"{name}: {tris} triangles, {os.path.getsize(glb) / 1e3:.0f} KB")
        preview(obj, name)
    log(f"Done in {time.time() - t0:.1f}s")


if __name__ == "__main__":
    main()
