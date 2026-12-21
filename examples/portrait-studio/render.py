"""Blender 4.3.2 CPU. See the accompanying notice for credit and input hashes."""
from pathlib import Path
import math
import sys
import bpy
from mathutils import Vector

root = Path.cwd()
bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.fbx(filepath=str(root / 'scan/Head.fbx'))
s = bpy.context.scene
head = s.objects['head']
head.scale *= 33
head.rotation_euler.z = math.radians(14)
for f in head.data.polygons:
    f.use_smooth = True
head.modifiers.new('Smooth scan', 'SUBSURF').render_levels = 2
m = bpy.data.materials.new('Skin')
head.data.materials.clear()
head.data.materials.append(m)
m.use_nodes = True
n, link = m.node_tree.nodes, m.node_tree.links.new
p = n.get('Principled BSDF')
p.inputs['Roughness'].default_value = .51
def texture(filename):
    t = n.new('ShaderNodeTexImage')
    t.image = bpy.data.images.load(str(root / 'scan' / filename))
    return t
link(texture('lambertian.jpg').outputs[0], p.inputs['Base Color'])
b = n.new('ShaderNodeBump')
b.inputs['Strength'].default_value = .27
b.inputs['Distance'].default_value = .00055
t = texture('bump-lowRes.png')
t.image.colorspace_settings.name = 'Non-Color'
link(t.outputs[0], b.inputs['Height'])
link(b.outputs[0], p.inputs['Normal'])
s.world = bpy.data.worlds.new('Slate')
s.world.color = (.015,.026,.037)
def aim(obj):
    obj.rotation_euler = (Vector((.013,0,.172))-obj.location).to_track_quat('-Z','Y').to_euler()
def light(loc, power, size, color):
    bpy.ops.object.light_add(type='AREA',location=loc)
    ob=bpy.context.object
    ob.data.energy,ob.data.size,ob.data.color=power,size,color
    aim(ob)
light((-.32,-.35,.46), 3.8, .32, (1,.87,.75))
light((.40,-.32,.19), .75, .32, (.73,.85,1))
light((.17,.23,.33), 1.65, .25, (.72,.86,1))
bpy.ops.object.camera_add(location=(.013,-.85,.172))
s.camera = bpy.context.object
aim(s.camera)
cam = s.camera.data
cam.lens=107
cam.dof.aperture_fstop=1.6
s.render.engine='CYCLES'
s.cycles.samples=84
s.cycles.max_bounces=1
s.cycles.use_denoising=False
s.cycles.use_adaptive_sampling=False
s.render.resolution_x,s.render.resolution_y=720,864
s.render.resolution_percentage=100
s.render.image_settings.color_mode='RGB'
s.view_settings.view_transform='Standard'
for i,distance in enumerate((.744,.762,.78,.802,.832,.855,0)):
    if str(i) not in sys.argv[sys.argv.index('--')+1:]: continue
    cam.dof.use_dof=bool(distance)
    cam.dof.focus_distance=distance
    s.cycles.seed=150+i
    s.view_settings.exposure=0
    bpy.ops.render.render()
    for ev in ((0,-1,1) if distance else (0,)):
        s.view_settings.exposure=ev
        bpy.data.images['Render Result'].save_render(str(root / f'renders/f{i}_{ev}.png'), scene=s)
