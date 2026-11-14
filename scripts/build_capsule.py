"""Build the "Night City Capsule" environment: a bedroom high above a neon city.

The room, its furniture and the weapon displays come from concept_future_room.py.
This script turns them into what the headset can show:

  1. the city outside is rendered once as a panorama and wrapped on a dome behind
     the glass (it is far away, so nothing is lost by flattening it);
  2. the room's lighting is baked into two texture atlases, because the app draws
     environments unlit;
  3. everything is exported as one GLB into the app's assets.

    blender --background --factory-startup --python scripts/build_capsule.py -- \
        [--bake-samples 256] [--pano-samples 192] [--atlas 4096] [--quick]
"""
import importlib
import math
import os
import random
import shutil
import sys
import time

import bpy
from mathutils import Vector

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, SCRIPT_DIR)
room = importlib.import_module("concept_future_room")
neon_city = importlib.import_module("neon_city")

ASSET_DIR = os.path.normpath(os.path.join(SCRIPT_DIR, "..", "assets"))
WORK_DIR = os.path.join(ASSET_DIR, "capsule")
GLB_NAME = "night_city_capsule.glb"
GLB_OUTPUT = os.path.join(ASSET_DIR, GLB_NAME)
APP_GLB = os.path.normpath(os.path.join(SCRIPT_DIR, "..", "app", "src", "main", "assets", GLB_NAME))

# Where the viewer sits (on the bed), matching the seat defined in TheaterExperiences.kt:
# 4.9 m from the screen, which itself stands 0.2 m off the wall.
EYE = Vector((0.0, 5.1, 1.25))
# The film: a 16:9 picture on the front wall (TheaterExperiences.kt must agree)
SCREEN_W, SCREEN_H, SCREEN_BOTTOM = 3.6, 2.025, 0.75
# Panorama window: the half of the world on the glass side, 60 degrees up and down
PANO_LAT = math.radians(60)
DOME_RADIUS = 28.0
# Movie variant (--movie): file-name suffix, and how bright the city on the glass stays
SUFFIX = ""
MOVIE_CITY_BRIGHTNESS = 0.12


def log(msg):
    print(f"[capsule] {msg}", flush=True)


def created_by(build):
    before = set(bpy.data.objects)
    build()
    return [o for o in bpy.data.objects if o not in before]


# ── Animated lights ────────────────────────────────────────────────

# Emitters the app animates while the room is shown, by material name (without Blender's
# ".001" suffix): the pattern the app plays on them. The pattern names are the app's
# (LightPatterns in LightAnimation.kt). Everything else is baked into the atlases as before.
ANIMATED = {
    "StripCyan": "breathe",
    "StripMagenta": "breathe",
    "StripAmber": "flicker",
    "HoloEdge": "breathe",
    "BayRim": "breathe",
    "Blade": "hum",
    "Cell": "blink",
    "CellR": "blink",
    "Lens": "blink",
}


def material_stem(mat):
    return mat.name.split(".")[0]


def take_animated(*lists):
    """Remove from the given lists the objects that show an animated emitter.

    Returns {material: (objects, pattern, colour, strength)}. They stay in the scene, so
    they still light the room during the bake, but they are not part of the atlases.
    """
    taken = {}
    for objs in lists:
        for obj in list(objs):
            if obj.type != "MESH" or len(obj.data.materials) != 1:
                continue
            mat = obj.data.materials[0]
            if mat is None or material_stem(mat) not in ANIMATED:
                continue
            bsdf = mat.node_tree.nodes["Principled BSDF"]
            if mat not in taken:
                taken[mat] = ([], ANIMATED[material_stem(mat)],
                              tuple(bsdf.inputs["Emission Color"].default_value)[:3],
                              bsdf.inputs["Emission Strength"].default_value)
            taken[mat][0].append(obj)
            objs.remove(obj)
    return taken


def make_animated(taken, scale):
    """Give each animated emitter a flat material that tells the app what to play.

    The material name is "Anim_<pattern>_<RRGGBB>_<n>": the colour is the one the emitter
    shows when looked at directly (as in tame_emitters), in linear 0-255, and n tells the
    app how to offset the pattern so that neighbours do not blink in step.
    One mesh per material keeps the draw calls down.
    """
    # The engine's unlit shader draws texture x colour, and a material with no texture
    # comes out black: give the lights a plain white one
    white = bpy.data.images.new("White", 4, 4, alpha=False)
    white.pixels = [1.0] * (4 * 4 * 4)
    white.filepath_raw = os.path.join(WORK_DIR, "White.png")
    white.file_format = "PNG"
    white.save()
    meshes = []
    for n, (mat, (objs, pattern, colour, strength)) in enumerate(taken.items()):
        shown = min(strength, 1.0) * scale
        rgb = tuple(min(c * shown, 1.0) for c in colour)
        name = "Anim_%s_%02X%02X%02X_%d" % ((pattern,) + tuple(round(c * 255) for c in rgb) + (n,))
        flat = bpy.data.materials.new(name)
        flat.use_nodes = True
        bsdf = flat.node_tree.nodes["Principled BSDF"]
        # White: the app sets the colour itself, and a white base makes that unambiguous
        # whether the engine replaces the material's colour or multiplies it
        bsdf.inputs["Base Color"].default_value = (1.0, 1.0, 1.0, 1.0)
        bsdf.inputs["Roughness"].default_value = 1.0
        tex = flat.node_tree.nodes.new("ShaderNodeTexImage")
        tex.image = white
        flat.node_tree.links.new(tex.outputs["Color"], bsdf.inputs["Base Color"])
        for obj in objs:
            obj.data.materials.clear()
            obj.data.materials.append(flat)
        meshes.append(join(objs, name))
    log(f"{len(meshes)} animated light meshes")
    return meshes


# The wall panel the app paints with the film's glow (ScreenGlow.kt: X0, X1, Z0, Z1 must agree).
# It stands just in front of the screen wall; the app draws it additively, so wherever its
# picture is black nothing shows.
GLOW_X0, GLOW_X1, GLOW_Z0, GLOW_Z1, GLOW_Y = -3.4, 3.4, 0.15, 3.0, 0.1


def build_glow_panel():
    mesh = bpy.data.meshes.new("Glow_Screen")
    mesh.from_pydata([(GLOW_X0, GLOW_Y, GLOW_Z0), (GLOW_X1, GLOW_Y, GLOW_Z0),
                      (GLOW_X1, GLOW_Y, GLOW_Z1), (GLOW_X0, GLOW_Y, GLOW_Z1)], [], [(0, 1, 2, 3)])
    uv = mesh.uv_layers.new(name="UVMap")
    for loop in mesh.loops:
        x, _y, z = mesh.vertices[loop.vertex_index].co
        uv.data[loop.index].uv = ((x - GLOW_X0) / (GLOW_X1 - GLOW_X0), (z - GLOW_Z0) / (GLOW_Z1 - GLOW_Z0))
    white = bpy.data.images.get("White")
    mat = bpy.data.materials.new("Glow_Screen")
    mat.use_nodes = True
    tex = mat.node_tree.nodes.new("ShaderNodeTexImage")
    tex.image = white
    mat.node_tree.links.new(tex.outputs["Color"], mat.node_tree.nodes["Principled BSDF"].inputs["Base Color"])
    mesh.materials.append(mat)
    obj = bpy.data.objects.new("Glow_Screen", mesh)
    bpy.context.scene.collection.objects.link(obj)
    return obj


# ── Emitters ───────────────────────────────────────────────────────

def tame_emitters(light_boost, shown_scale=1.0):
    """Neon must light the room strongly yet be saved in its own colour.

    A baked texture clips at white, so a strip emitting 14x its colour would come out
    white. Each emitter therefore shows its plain colour when looked at directly and
    its full strength only to the rays that light other surfaces.
    """
    for mat in bpy.data.materials:
        if not mat.use_nodes:
            continue
        nt = mat.node_tree
        bsdf = nt.nodes.get("Principled BSDF")
        if bsdf is None:
            continue
        inp = bsdf.inputs["Emission Strength"]
        if inp.is_linked or inp.default_value <= 0.0:
            continue
        strength = inp.default_value
        shown = min(strength, 1.0) * shown_scale
        lp = nt.nodes.new("ShaderNodeLightPath")
        either = nt.nodes.new("ShaderNodeMath")
        either.operation = "MAXIMUM"
        nt.links.new(lp.outputs["Is Diffuse Ray"], either.inputs[0])
        nt.links.new(lp.outputs["Is Glossy Ray"], either.inputs[1])
        blend = nt.nodes.new("ShaderNodeMath")
        blend.operation = "MULTIPLY_ADD"          # f * (lit - shown) + shown
        blend.inputs[1].default_value = strength * light_boost - shown
        blend.inputs[2].default_value = shown
        nt.links.new(either.outputs[0], blend.inputs[0])
        nt.links.new(blend.outputs[0], inp)


def add_screen_spill():
    """The film's own light on the room, as in the cinema's bake. Not exported."""
    mat = bpy.data.materials.new("ScreenSpill")
    mat.use_nodes = True
    nt = mat.node_tree
    nt.nodes.clear()
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    em = nt.nodes.new("ShaderNodeEmission")
    em.inputs["Color"].default_value = (0.8, 0.88, 1.0, 1)
    em.inputs["Strength"].default_value = 1.1
    nt.links.new(em.outputs[0], out.inputs["Surface"])
    return room.box("ScreenSpill", (-SCREEN_W / 2, 0.2, SCREEN_BOTTOM),
                    (SCREEN_W / 2, 0.21, SCREEN_BOTTOM + SCREEN_H), mat)


# ── Extra furniture ────────────────────────────────────────────────

def furnish():
    """What a lived-in room has beyond a bed: rug, low table, console under the screen."""
    hw = room.RW / 2
    wood = room.mat_surface("FurnWood", (0.07, 0.045, 0.03), 0.45)
    dark = room.mat_surface("FurnDark", (0.02, 0.021, 0.025), 0.35, 0.6)
    rug = room.mat_surface("Rug", (0.07, 0.03, 0.05), 0.95)
    rug_line = room.mat_surface("RugLine", (0.16, 0.12, 0.14), 0.95)
    glow_c = room.mat_emit("ConsoleGlow", room.CYAN, 8.0)
    glow_a = room.mat_emit("TableGlow", room.AMBER, 5.0)
    cup = room.mat_surface("Ceramic", (0.5, 0.5, 0.48), 0.4)
    leaf = room.mat_surface("Leaf", (0.02, 0.09, 0.04), 0.6)
    pot = room.mat_surface("Pot", (0.03, 0.03, 0.035), 0.5)

    # Rug between the bed and the screen wall
    room.box("Rug", (-1.7, 1.2, 0.0), (1.7, 3.6, 0.012), rug)
    for i in range(5):
        y = 1.45 + i * 0.47
        room.box("RugLine", (-1.55, y, 0.012), (1.55, y + 0.03, 0.014), rug_line)
    # Long low console under the screen, floating off the floor with a light line below
    room.box("Console", (-2.0, 0.06, 0.22), (2.0, 0.5, 0.52), dark)
    room.box("ConsoleTop", (-2.03, 0.05, 0.52), (2.03, 0.52, 0.545), wood)
    room.box("ConsoleGlow", (-1.9, 0.1, 0.2), (1.9, 0.14, 0.215), glow_c)
    for x in (-1.45, -0.5, 0.5, 1.45):
        room.box("ConsoleSlot", (x - 0.4, 0.5, 0.27), (x + 0.4, 0.505, 0.47), wood)
    # Low table on the rug with a mug and a tablet
    room.box("TableTop", (-0.55, 2.1, 0.3), (0.55, 2.75, 0.33), wood)
    room.box("TableBase", (-0.4, 2.2, 0.03), (0.4, 2.65, 0.3), dark)
    room.box("TableGlow", (-0.5, 2.15, 0.285), (0.5, 2.7, 0.298), glow_a)
    room.cyl("Mug", (0.3, 2.4, 0.375), 0.04, 0.09, (0, 0, 0), cup)
    room.box("Tablet", (-0.35, 2.3, 0.33), (-0.08, 2.5, 0.338), dark)
    room.box("TabletScreen", (-0.34, 2.31, 0.338), (-0.09, 2.49, 0.339),
             room.mat_emit("TabletScreen", room.TEAL, 2.0))
    # A plant in the corner by the glass, and a floor lamp on the other side
    px, py = hw - 0.45, 0.5
    room.cyl("Pot", (px, py, 0.2), 0.17, 0.4, (0, 0, 0), pot)
    rng = random.Random(5)
    for _ in range(26):
        a, tilt, ln = rng.uniform(0, 6.28), rng.uniform(0.15, 0.75), rng.uniform(0.5, 1.15)
        d = Vector((math.cos(a) * math.sin(tilt), math.sin(a) * math.sin(tilt), math.cos(tilt)))
        c = Vector((px, py, 0.4)) + d * ln / 2
        obj = room.rbox("Leaf", c, (0.07, 0.008, ln), (0, 0, 0), leaf)
        obj.rotation_euler = d.to_track_quat("Z", "Y").to_euler()
    lx = -hw + 0.4
    room.cyl("LampPole", (lx, 0.45, 0.8), 0.012, 1.6, (0, 0, 0), dark)
    room.cyl("LampFoot", (lx, 0.45, 0.01), 0.14, 0.02, (0, 0, 0), dark)
    room.cyl("LampShade", (lx, 0.45, 1.68), 0.035, 0.34, (0, 0, 0),
             room.mat_emit("LampShade", room.AMBER, 9.0))


# ── Refinement: nothing in a real room has razor-sharp edges ───────

SOFT = ("Mattress", "Duvet", "Pillow", "BenchPad", "Sheet")
UNTOUCHED = ("Leaf", "Wrap", "RugLine", "TabletScreen", "Blade", "BladeCore", "Cell", "Lens", "Switch")


def refine(objs):
    """Round every edge a little, and the bedding a lot, so edges catch the light."""
    t = time.time()
    done = 0
    for obj in objs:
        if obj.type != "MESH" or obj.name.split(".")[0] in UNTOUCHED:
            continue
        bpy.ops.object.select_all(action="DESELECT")
        obj.select_set(True)
        bpy.context.view_layer.objects.active = obj
        bpy.ops.object.transform_apply(location=False, rotation=False, scale=True)
        smallest = min(obj.dimensions)
        if smallest < 0.004:
            continue
        soft = obj.name.split(".")[0] in SOFT
        bevel = obj.modifiers.new("Bevel", "BEVEL")
        bevel.width = min(0.045, smallest * 0.45) if soft else min(0.006, smallest * 0.25)
        bevel.segments = 5 if soft else 2
        bevel.limit_method = "ANGLE"
        bevel.angle_limit = math.radians(40)
        for poly in obj.data.polygons:
            poly.use_smooth = True
        # Keep the big faces flat-looking: let them dominate the blended normals
        normals = obj.modifiers.new("Normals", "WEIGHTED_NORMAL")
        normals.keep_sharp = False
        try:
            bpy.ops.object.modifier_apply(modifier=bevel.name)
            bpy.ops.object.modifier_apply(modifier=normals.name)
        except RuntimeError as e:
            log(f"  refine skipped for {obj.name}: {e}")
            obj.modifiers.clear()
        done += 1
    log(f"Refined {done} objects ({time.time() - t:.1f}s)")


def lived_in():
    """Small things that make the room someone's: books, a jacket, a headset, wall art."""
    hw = room.RW / 2
    rng = random.Random(9)
    dark = room.mat_surface("PropDark", (0.02, 0.021, 0.025), 0.4, 0.5)
    spines = [room.mat_surface(f"Book{i}", c, 0.7) for i, c in enumerate(
        [(0.25, 0.04, 0.05), (0.04, 0.12, 0.2), (0.3, 0.22, 0.05), (0.05, 0.16, 0.1),
         (0.2, 0.2, 0.21), (0.12, 0.05, 0.18)])]
    # Books and small objects on the console under the screen
    x = -1.85
    while x < -1.0:
        w, h = rng.uniform(0.025, 0.05), rng.uniform(0.17, 0.26)
        room.box("Book", (x, 0.14, 0.545), (x + w, 0.34, 0.545 + h), rng.choice(spines))
        x += w + 0.003
    for i in range(4):
        room.box("BookFlat", (1.15, 0.12, 0.545 + i * 0.035), (1.45, 0.34, 0.578 + i * 0.035),
                 rng.choice(spines))
    room.cyl("Speaker", (1.75, 0.27, 0.66), 0.075, 0.23, (0, 0, 0), dark)
    room.cyl("SpeakerRing", (1.75, 0.27, 0.78), 0.078, 0.008, (0, 0, 0),
             room.mat_emit("SpeakerRing", room.MAGENTA, 6.0))
    # A game controller and a headset on the low table
    room.box("Pad", (-0.05, 2.5, 0.33), (0.12, 2.6, 0.36), dark)
    for dx in (-0.07, 0.14):
        room.cyl("PadGrip", (dx, 2.54, 0.345), 0.028, 0.05, (math.pi / 2, 0, 0), dark)
    room.cyl("HeadsetBand", (0.3, 2.62, 0.42), 0.09, 0.03, (math.pi / 2, 0, 0), dark)
    # Framed light panels on the back wall above the bed head, and a hanging jacket by the window
    art = [room.CYAN, room.MAGENTA, room.AMBER]
    for i, color in enumerate(art):
        cx = -0.9 + i * 0.9
        room.box("ArtFrame", (cx - 0.33, room.RD - 0.04, 1.75), (cx + 0.33, room.RD - 0.01, 2.6), dark)
        room.box("ArtGlow", (cx - 0.28, room.RD - 0.045, 1.8), (cx + 0.28, room.RD - 0.04, 2.55),
                 room.mat_emit(f"Art{i}", color, 1.6))
        for k in range(4):
            y0 = 1.9 + k * 0.16
            room.box("ArtBar", (cx - 0.2, room.RD - 0.05, y0), (cx - 0.2 + rng.uniform(0.15, 0.4), room.RD - 0.045, y0 + 0.05), dark)
    # A second plant and a floor cushion by the glass
    room.box("Cushion", (hw - 1.4, 2.4, 0.0), (hw - 0.6, 3.2, 0.16), room.mat_surface("Cushion", (0.12, 0.05, 0.09), 0.9))
    bpy.context.active_object.name = "BenchPad"


# ── City panorama on a dome ────────────────────────────────────────

def darkened_copy(src, brightness, dst):
    """The panorama at a fraction of its brightness (linear light), for the movie variant."""
    import numpy as np
    img = bpy.data.images.load(src, check_existing=False)
    px = np.empty(len(img.pixels), dtype=np.float32)
    img.pixels.foreach_get(px)
    px = px.reshape(-1, 4)
    px[:, :3] *= brightness   # Blender hands pixels over as linear light
    img.pixels.foreach_set(px.ravel())
    img.filepath_raw = dst
    img.file_format = "PNG"
    img.save()
    bpy.data.images.remove(img)
    log(f"Darkened panorama to {brightness:.0%} -> {dst}")
    return dst


def render_panorama(hidden, samples, width):
    """Equirectangular view of the glass side of the world, from the viewer's head."""
    sc = bpy.context.scene
    for obj in hidden:
        obj.hide_render = True
    cam_data = bpy.data.cameras.new("Pano")
    cam_data.type = "PANO"
    holder = cam_data if hasattr(cam_data, "panorama_type") else cam_data.cycles
    holder.panorama_type = "EQUIRECTANGULAR"
    holder.longitude_min, holder.longitude_max = -math.pi / 2, math.pi / 2
    holder.latitude_min, holder.latitude_max = -PANO_LAT, PANO_LAT
    cam_data.clip_end = 3000
    cam = bpy.data.objects.new("Pano", cam_data)
    cam.location = EYE
    # Looking straight out through the glass (+X), head upright
    cam.rotation_euler = Vector((1, 0, 0)).to_track_quat("-Z", "Y").to_euler()
    sc.collection.objects.link(cam)
    sc.camera = cam
    height = int(round(width * (2 * PANO_LAT) / math.pi))
    sc.render.resolution_x, sc.render.resolution_y = width, height
    sc.render.resolution_percentage = 100
    sc.cycles.samples = samples
    sc.cycles.use_denoising = True
    sc.cycles.volume_bounces = 1
    names = [i.identifier for i in type(sc.view_settings).bl_rna.properties["view_transform"].enum_items]
    sc.view_settings.view_transform = "Filmic" if "Filmic" in names else "AgX"
    sc.view_settings.exposure = 0.9
    sc.render.image_settings.file_format = "PNG"
    os.makedirs(WORK_DIR, exist_ok=True)
    path = os.path.join(WORK_DIR, "City_Panorama.png")
    sc.render.filepath = path
    t = time.time()
    bpy.ops.render.render(write_still=True)
    log(f"Panorama {width}x{height}, {samples} samples ({time.time() - t:.1f}s) -> {path}")
    for obj in hidden:
        obj.hide_render = False
    bpy.data.objects.remove(cam)
    return path


def build_dome(pano_path, flip_u=False):
    """Inward-facing patch of a sphere around the viewer carrying the panorama."""
    nu, nv = 64, 32
    verts, uvs, faces = [], [], []
    for j in range(nv + 1):
        lat = -PANO_LAT + 2 * PANO_LAT * j / nv
        for i in range(nu + 1):
            lon = -math.pi / 2 + math.pi * i / nu
            # lon grows toward the camera's right; looking down +X with Z up, right is -Y
            d = Vector((math.cos(lat) * math.cos(lon), -math.cos(lat) * math.sin(lon), math.sin(lat)))
            verts.append(EYE + d * DOME_RADIUS)
            u = i / nu
            uvs.append((1 - u if flip_u else u, j / nv))
    for j in range(nv):
        for i in range(nu):
            a = j * (nu + 1) + i
            faces.append((a, a + 1, a + nu + 2, a + nu + 1))
    mesh = bpy.data.meshes.new("Capsule_City")
    mesh.from_pydata(verts, [], faces)
    layer = mesh.uv_layers.new(name="UVMap")
    for loop in mesh.loops:
        layer.data[loop.index].uv = uvs[loop.vertex_index]
    mesh.update()
    obj = bpy.data.objects.new("Capsule_City", mesh)
    bpy.context.scene.collection.objects.link(obj)
    mat = bpy.data.materials.new("Capsule_City")
    mat.use_nodes = True
    nt = mat.node_tree
    bsdf = nt.nodes["Principled BSDF"]
    tex = nt.nodes.new("ShaderNodeTexImage")
    tex.image = bpy.data.images.load(pano_path, check_existing=False)
    nt.links.new(tex.outputs["Color"], bsdf.inputs["Base Color"])
    mesh.materials.append(mat)
    return obj


# ── Bake + export ──────────────────────────────────────────────────

def join(objs, name):
    objs = [o for o in objs if o.type == "MESH"]   # lamps stay in the scene, unjoined
    bpy.ops.object.select_all(action="DESELECT")
    for o in objs:
        o.select_set(True)
    bpy.context.view_layer.objects.active = objs[0]
    bpy.ops.object.join()
    obj = bpy.context.view_layer.objects.active
    obj.name = name
    bpy.ops.object.transform_apply(location=False, rotation=True, scale=True)
    return obj


def unwrap(obj):
    bpy.ops.object.select_all(action="DESELECT")
    obj.select_set(True)
    bpy.context.view_layer.objects.active = obj
    obj.data.uv_layers.new(name="Lightmap")
    bpy.ops.object.mode_set(mode="EDIT")
    bpy.ops.mesh.select_all(action="SELECT")
    bpy.ops.uv.smart_project(angle_limit=math.radians(66), island_margin=0.002,
                             area_weight=0.0, correct_aspect=True, scale_to_bounds=False)
    bpy.ops.object.mode_set(mode="OBJECT")


def bake_atlas(obj, atlas, size, samples):
    img = bpy.data.images.new(f"Atlas_{atlas}", size, size, alpha=False)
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
    sc.render.bake.margin = max(4, size // 256)
    sc.render.bake.use_clear = True
    t = time.time()
    bpy.ops.object.bake(type="COMBINED")
    path = os.path.join(WORK_DIR, f"Atlas_{atlas}{SUFFIX}.png")
    img.filepath_raw = path
    img.file_format = "PNG"
    img.save()
    log(f"Baked {atlas} {size}px, {samples} samples ({time.time() - t:.1f}s)")
    return path


def use_atlas(obj, path, name):
    mat = bpy.data.materials.new(name)
    mat.use_nodes = True
    nt = mat.node_tree
    tex = nt.nodes.new("ShaderNodeTexImage")
    tex.image = bpy.data.images.load(path, check_existing=False)
    nt.links.new(tex.outputs["Color"], nt.nodes["Principled BSDF"].inputs["Base Color"])
    obj.data.materials.clear()
    obj.data.materials.append(mat)
    obj.data.polygons.foreach_set("material_index", [0] * len(obj.data.polygons))
    obj.data.update()


def verify(views, res):
    """Re-import the GLB and render it shadeless: what the headset will show."""
    bpy.ops.wm.read_factory_settings(use_empty=True)
    sc = bpy.context.scene
    sc.render.engine = "CYCLES"
    sc.world = bpy.data.worlds.new("Black")
    sc.world.use_nodes = True
    sc.world.node_tree.nodes["Background"].inputs["Strength"].default_value = 0.0
    bpy.ops.import_scene.gltf(filepath=GLB_OUTPUT)
    for mat in bpy.data.materials:
        if not mat.use_nodes:
            continue
        nt = mat.node_tree
        tex = next((n for n in nt.nodes if n.bl_idname == "ShaderNodeTexImage"), None)
        out = next((n for n in nt.nodes if n.bl_idname == "ShaderNodeOutputMaterial"), None)
        if out and mat.name == "Glow_Screen":
            for ob in bpy.data.objects:   # painted by the app, black until then: not part of the picture
                if ob.name.startswith("Glow_Screen"):
                    ob.hide_render = True
            continue
        if out and mat.name.startswith("Anim_"):
            # Animated lights are a plain colour: shown as they are at full brightness
            em = nt.nodes.new("ShaderNodeEmission")
            hex_colour = mat.name.split("_")[2]
            em.inputs["Color"].default_value = (*[int(hex_colour[i:i + 2], 16) / 255 for i in (0, 2, 4)], 1.0)
            nt.links.new(em.outputs[0], out.inputs["Surface"])
        elif tex and out:
            em = nt.nodes.new("ShaderNodeEmission")
            nt.links.new(tex.outputs["Color"], em.inputs["Color"])
            nt.links.new(em.outputs[0], out.inputs["Surface"])
    tris = sum(len(p.vertices) - 2 for o in bpy.data.objects if o.type == "MESH" for p in o.data.polygons)
    log(f"GLB re-imported: {tris} triangles, {len(bpy.data.images)} images")
    # Stand-in for the film
    mat = bpy.data.materials.new("Film")
    mat.use_nodes = True
    nt = mat.node_tree
    nt.nodes.clear()
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    em = nt.nodes.new("ShaderNodeEmission")
    em.inputs["Color"].default_value = (0.55, 0.6, 0.7, 1)
    nt.links.new(em.outputs[0], out.inputs["Surface"])
    room.box("Film", (-SCREEN_W / 2, 0.2, SCREEN_BOTTOM), (SCREEN_W / 2, 0.205, SCREEN_BOTTOM + SCREEN_H), mat)
    sc.cycles.samples = 8
    sc.view_settings.view_transform = "Standard"
    sc.render.resolution_x, sc.render.resolution_y = res
    sc.render.image_settings.file_format = "PNG"
    for name, (eye, target, lens) in views.items():
        cam_data = bpy.data.cameras.new(name)
        cam_data.lens = lens
        cam_data.clip_end = 500
        cam = bpy.data.objects.new(name, cam_data)
        cam.location = eye
        cam.rotation_euler = (Vector(target) - Vector(eye)).to_track_quat("-Z", "Y").to_euler()
        sc.collection.objects.link(cam)
        sc.camera = cam
        sc.render.filepath = os.path.join(WORK_DIR, f"rendu_{name}{SUFFIX}.png")
        bpy.ops.render.render(write_still=True)
        log(f"Rendered {sc.render.filepath}")


VIEWS = {
    "lit": (tuple(EYE), (0.0, 0.0, 1.6), 15),
    "fenetre": ((-1.3, 5.3, 1.3), (3.5, 1.5, 1.5), 15),
    "armes": ((1.6, 3.6, 1.45), (-3.5, 1.75, 1.65), 20),
}


def main():
    a = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
    global SUFFIX, GLB_OUTPUT, APP_GLB
    o = {"bake_samples": 256, "pano_samples": 192, "atlas": 4096, "pano_width": 4096, "flip": False,
         "movie": None}
    i = 0
    while i < len(a):
        if a[i] == "--bake-samples":
            o["bake_samples"] = int(a[i + 1]); i += 2
        elif a[i] == "--pano-samples":
            o["pano_samples"] = int(a[i + 1]); i += 2
        elif a[i] == "--atlas":
            o["atlas"] = int(a[i + 1]); i += 2
        elif a[i] == "--quick":
            o.update(bake_samples=24, pano_samples=24, atlas=1024, pano_width=2048); i += 1
        elif a[i] == "--movie":
            o["movie"] = float(a[i + 1]); i += 2
        elif a[i] == "--flip-city":
            o["flip"] = True; i += 1
        else:
            i += 1
    if o["movie"] is not None:
        SUFFIX = "_movie"
        GLB_OUTPUT = GLB_OUTPUT.replace(".glb", "_movie.glb")
        APP_GLB = APP_GLB.replace(".glb", "_movie.glb")
    t0 = time.time()
    os.makedirs(WORK_DIR, exist_ok=True)
    room.reset()

    log("Building the room...")
    shell = created_by(lambda: room.build_room("capsule"))
    shell += created_by(furnish)
    shell += created_by(lived_in)
    props = created_by(room.build_weapon_displays)
    # The app has no glass: the opening is simply open, the mullions stay
    for obj in [x for x in shell if x.name.startswith("Glass")]:
        shell.remove(obj)
        bpy.data.objects.remove(obj)
    refine(shell + props)
    # A mirror-like floor would freeze reflections seen from nowhere in particular
    bpy.data.materials["Floor"].node_tree.nodes["Principled BSDF"].inputs["Roughness"].default_value = 0.3
    # The lights the app animates stay out of the atlases (they still light the room)
    animated = take_animated(shell, props)
    log(f"{sum(len(v[0]) for v in animated.values())} animated emitters on {len(animated)} materials")

    log("Building the city...")
    neon_city.set_sky(o["movie"] or 1.0)
    city = created_by(lambda: neon_city.build_city(random.Random(23)))
    rain = created_by(lambda: neon_city.build_rain(random.Random(5)))
    if o["movie"] is not None:
        # The city lights the room through the glass: dim its windows and screens as well
        for mat in bpy.data.materials:
            if mat.use_nodes and mat.name.startswith("City"):
                gain = mat.node_tree.nodes.get("Gain")
                if gain is not None:
                    gain.inputs[1].default_value *= o["movie"]
    if o["movie"] is None:
        pano = render_panorama(shell + props, o["pano_samples"], o["pano_width"])
    else:
        # Same city, dimmer: reuse the full-quality panorama of the lit room
        pano = darkened_copy(os.path.join(WORK_DIR, "City_Panorama.png"), MOVIE_CITY_BRIGHTNESS,
                             os.path.join(WORK_DIR, "City_Panorama_movie.png"))

    # The haze only matters to the view outside; for lighting the room it is just slow
    for obj in rain + [x for x in city if x.name.startswith("Haze")]:
        if obj in city:
            city.remove(obj)
        bpy.data.objects.remove(obj)
    spill = add_screen_spill()
    tame_emitters(light_boost=2.2 * (o["movie"] or 1.0), shown_scale=o["movie"] or 1.0)
    if o["movie"] is not None:
        # The display spotlights (katanas, armoury wall) are real lights, not emitters: dim them too
        for lamp in bpy.data.lights:
            lamp.energy *= o["movie"]

    log("Baking the room's lighting...")
    room_obj = join(shell, "Capsule_Room")
    props_obj = join(props, "Capsule_Props")
    paths = {}
    for obj, atlas in ((room_obj, "Room"), (props_obj, "Props")):
        unwrap(obj)
        paths[atlas] = bake_atlas(obj, atlas, o["atlas"], o["bake_samples"])

    for obj in city + [spill]:
        bpy.data.objects.remove(obj)
    use_atlas(room_obj, paths["Room"], "Capsule_Room")
    use_atlas(props_obj, paths["Props"], "Capsule_Props")
    dome = build_dome(pano, o["flip"])
    lights = make_animated(animated, o["movie"] or 1.0)
    if o["movie"] is not None:
        lights.append(build_glow_panel())   # only shown while a film plays

    bpy.ops.object.select_all(action="DESELECT")
    for obj in [room_obj, props_obj, dome] + lights:
        obj.select_set(True)
    bpy.ops.export_scene.gltf(filepath=GLB_OUTPUT, use_selection=True, export_format="GLB",
                              export_apply=True, export_image_format="AUTO",
                              export_materials="EXPORT", export_lights=False)
    os.makedirs(os.path.dirname(APP_GLB), exist_ok=True)
    shutil.copy2(GLB_OUTPUT, APP_GLB)
    log(f"Exported {GLB_OUTPUT} ({os.path.getsize(GLB_OUTPUT) / 1e6:.1f} MB) and copied to app assets")

    verify(VIEWS, (1280, 720))
    log(f"Done in {time.time() - t0:.1f}s")


if __name__ == "__main__":
    main()
