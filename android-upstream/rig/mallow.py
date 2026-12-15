"""Blender 4.3. blender -b -t 6 -P rig/mallow.py -- /output/directory"""
import bpy, bmesh, math, sys
from pathlib import Path
from math import pi, cos, sin, sqrt, atan2
from mathutils import Vector

out = Path(sys.argv[sys.argv.index('--')+1]).resolve()
out.mkdir(exist_ok=True, parents=True)
bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.context.preferences.filepaths.save_version=0
scene=bpy.context.scene
scene.unit_settings.system='METRIC'
U=.0022
def xyz(p): return Vector(p)*U

def material(name,color,rough=.64):
    m=bpy.data.materials.new(name)
    m.use_nodes=True
    m.diffuse_color=(*color,1)
    p=m.node_tree.nodes.get('Principled BSDF')
    p.inputs['Base Color'].default_value=(*color,1)
    p.inputs['Roughness'].default_value=rough
    p.inputs['Specular IOR Level'].default_value=.24
    return m
mats=[material('Vanilla clay',(.75,.576,.416)),material('Soft shadow',(.25,.138,.072)),
      material('Smile interior',(.104,.052,.026)),material('Caramel tongue',(.54,.32,.186)),
      material('Eyes • warm toffee',(.39,.25,.146),.4),material('Eye edge',(.167,.093,.046))]

# All names survive GLB export, including the toe tips used by the viewer.
arm=bpy.data.armatures.new('Mallow • MediaPipe')
rig=bpy.data.objects.new('Mallow',arm)
scene.collection.objects.link(rig)
bpy.context.view_layer.objects.active=rig
rig.select_set(True)
bpy.ops.object.mode_set(mode='EDIT')
def bone(name,parent,head,tail):
    b=arm.edit_bones.new(name)
    b.head=xyz(head);b.tail=xyz(tail)
    if parent:
        b.parent=arm.edit_bones[parent]
        b.use_connect=(b.head-b.parent.tail).length<.00001
    b.align_roll(Vector((0,-1,0)) if abs(b.vector.normalized().y)<.9 else Vector((0,0,1)))
    return name
bone('Hips',None,(0,0,309),(0,0,353))
bone('Spine','Hips',(0,0,353),(0,0,412))
bone('UpperChest','Spine',(0,0,412),(0,0,495))
bone('Neck','UpperChest',(0,0,495),(0,0,539))
bone('Head','Neck',(0,0,539),(0,0,718))
for s,side in [(1,'L'),(-1,'R')]:
    def limb(name,parent,p,q):
        bone(name+side,parent,(s*p[0],*p[1:]),(s*q[0],*q[1:]))
    limb('Clavicle','UpperChest',(0,0,485),(100,0,485))
    limb('UpperArm','Clavicle'+side,(100,0,485),(185,0,486))
    limb('Forearm','UpperArm'+side,(185,0,486),(273,0,487))
    limb('Hand','Forearm'+side,(273,0,487),(378,0,487))
    limb('Thumb','Hand'+side,(293,-16,477),(324,-45,464))
    limb('Thigh','Hips',(44,0,309),(49,-3,188))
    limb('Shin','Thigh'+side,(49,-3,188),(54,0,65))
    limb('Foot','Shin'+side,(54,0,65),(64,-73,32))
    limb('Toe','Foot'+side,(64,-73,32),(68,-102,32))
bpy.ops.object.mode_set(mode='OBJECT')
rig.show_in_front=True
arm.display_type='STICK'
rig['convention']='BODY25 • front = -Y in Blender, +Z in glTF • left = +X'
rig['profile']='Mallow MP 2'
objects=[]
def reset():
    global verts,faces,colors,weights
    verts=[];faces=[];colors=[];weights=[]
def vert(p,w='Head'):
    verts.append(xyz(p));weights.append({w:1.} if isinstance(w,str) else w)
    return len(verts)-1
def face(indices,m=0):
    faces.append(indices);colors.append(m)
def bridge(a,b,m=0,skip=()):
    assert len(a)==len(b)
    for i in range(len(a)):
        if i in skip:continue
        j=(i+1)%len(a)
        face((a[i],a[j],b[j],b[i]),m)
def cap(r,p,w,m=0):
    n=vert(p,w)
    for i in range(len(r)):face((r[i-1],r[i],n),m)
def finish(name,level):
    me=bpy.data.meshes.new(name)
    me.from_pydata(verts,[],faces);me.update()
    ob=bpy.data.objects.new(name,me)
    scene.collection.objects.link(ob);objects.append(ob)
    for mat in mats:me.materials.append(mat)
    for p,c in zip(me.polygons,colors):p.material_index=c;p.use_smooth=True
    for n in arm.bones:ob.vertex_groups.new(name=n.name)
    for i,w in enumerate(weights):
        assert abs(sum(w.values())-1)<.0001 and len(w)<=4
        for group,value in w.items():
            if value>0:ob.vertex_groups[group].add([i],value,'REPLACE')
    bm=bmesh.new();bm.from_mesh(me)
    bmesh.ops.delete(bm,geom=[v for v in bm.verts if not v.link_faces],context='VERTS')
    assert all(e.is_manifold for e in bm.edges),name
    bmesh.ops.recalc_face_normals(bm,faces=list(bm.faces))
    bm.to_mesh(me);bm.free()
    if level:
        mod=ob.modifiers.new('Rounded contour','SUBSURF')
        mod.levels=level;mod.render_levels=level
    mod=ob.modifiers.new('MediaPipe rig','ARMATURE');mod.object=rig
    ob.parent=rig
    print(name,len(me.vertices),len(me.polygons))
def blend(a,b,t):return {a:1-t,b:t}
def smooth(a,b,v):
    t=min(1,max(0,(v-a)/(b-a)))
    return t*t*(3-2*t)
def border(grid,a,b):
    return ([grid[0][i%len(grid[0])] for i in range(a,b)] +
            [r[b%len(r)] for r in grid[:-1]]+
            [grid[-1][i%len(grid[-1])] for i in range(b,a,-1)]+
            [r[a%len(r)] for r in grid[:0:-1]])

# Continuous quad surface. Openings in the torso and mitts share their
# boundary vertices with the adjoining limb, so bends cannot open seams.
reset()
body=[]
for z,rx,ry in [(293,82,57),(315,83.5,66),(350,83,67),(386,79,62),(423,73,55),
               (440,71,53),(452,72,53),(467,75,54),(486,78,55),(505,76,52),
               (520,70,45),(523,51,38),(526,35,32),(532,32,31),(545,31,30),(557,29,28)]:
    ring=[]
    for i in range(40):
        t=i*pi/20
        w=blend('Hips','Spine',smooth(323,385,z)) if z<385 else blend('Spine','UpperChest',smooth(385,454,z))
        if z>=495:w=blend('UpperChest','Neck',smooth(495,532,z))
        if z>=532:w=blend('Neck','Head',smooth(532,551,z))
        ring.append(vert((rx*cos(t),ry*sin(t),z),w))
    if body:
        skip={i%40 for k in [0,20] for i in range(k-4,k+4)} if 452<z<=520 else ()
        bridge(body[-1],ring,skip=skip)
    body.append(ring)
cap(body[-1],(0,0,559),'Head')
crotch=[vert((0,y,z),'Hips') for y,z in [(35,275),(0,264),(-35,275)]]
for s,side,k in [(1,'L',0),(-1,'R',20)]:
    A,F,H,T=[n+side for n in ['UpperArm','Forearm','Hand','Thumb']]
    thigh,shin,foot,toe=[n+side for n in ['Thigh','Shin','Foot','Toe']]
    ring=[body[0][(k+i)%40] for i in range(-10,11)]+(crotch if s==1 else crotch[::-1])
    for z,cx,cy,rx,ry,leg in [
        (276,43,0,39,46,.35),(263,45,0,37.5,41,.80),(244,46,-1,36,38,1),
        (211,48,-2,34.5,35,1),(197,49,-3,34,35,1),(188,49,-3,34,35,1),
        (179,49,-3,34,35,1),(162,50,-2,34,35,1),(120,51,0,34,36,1),
        (94,52,0,35,36,1),(78,53,0,36,37,1),(68,54,-3,37,40,1),
        (62,56,-15,40,53,1),(56,60,-29,44,68,1),(45,65,-35,49,75,1),
        (26,68,-36,51,76,1),(12,69,-36,49,74,1),(4,69,-36,42,68,1),
        (1,69,-36,31,54,1),(0,69,-36,15,33,1)]:
        new=[]
        for i in range(24):
            t=(i-10)*pi/12
            y=cy+s*ry*sin(t)
            x=s*(cx+rx*cos(t)-.12*(y-cy)*smooth(85,45,z))
            if z>211:w=blend('Hips',thigh,leg)
            elif z>94:w=blend(thigh,shin,smooth(210,166,z))
            else:
                a=smooth(87,47,z);b=smooth(-55,-91,y)
                w={shin:1-a,foot:a*(1-b),toe:a*b}
            new.append(vert((x,y,z),w))
        bridge(ring,new);ring=new
    cap(ring,(s*69,-36,0),foot)
    # Rounded shoulder sockets and elbow support loops.
    ring=border(body[6:11],k-4,k+4)
    palm=[]
    for x,ry,rz,armWeight in [(81,36,33,.18),(94,33,31,.42),(105,32,31,.74),(118,31,30,1),
        (145,30,28,1),(168,29,27,1),(177,29,27,1),(185,29,27,1),(193,28.5,26.5,1),
        (203,28,26,1),(249,26,24,1),(264,25,23.5,1),(273,25,23,1),
        (281,27,24,1),(289,30,25,1),(297,32,26,1),(305,33,26,1),(313,33,25,1),
        (327,32,21,1),(345,31,17,1),(365,27,15,1),(377,20,12,1),(383,11,7,1)]:
        new=[]
        for i in range(24):
            t=(i-4)*pi/12-pi/2
            y=s*ry*cos(t);z=485+min(2,(x-81)/100)+rz*sin(t)
            if x<145:w=blend('UpperChest',A,armWeight)
            elif x<249:w=blend(A,F,smooth(165,205,x))
            else:w=blend(F,H,smooth(254,291,x))
            new.append(vert((s*x,y,z),w))
        start=-1 if s==1 else 5
        skip={i%24 for i in range(start,start+4)} if 281<x<=313 else ()
        bridge(ring,new,skip=skip);ring=new
        if 281<=x<=313:palm.append(ring)
    cap(ring,(s*385,0,487),H)
    thumb=border(palm,start,start+4)
    # Extrude along the normal of the existing thumb opening, then taper.
    center=sum((verts[i] for i in thumb),Vector())/len(thumb)
    axis=Vector((s*.71,-.675,-.24)).normalized()
    opening=[]
    for index in thumb:
        d=(verts[index]-center)/U
        opening.append((d-axis*axis.dot(d)).normalized())
    for length,radius,weight in [(7,14,.25),(16,13,.72),(24,12,1),(30,10.6,1),(34,7.5,1),(36,4,1)]:
        new=[vert(center/U+axis*length+d*radius,blend(H,T,weight)) for d in opening]
        bridge(thumb,new);thumb=new
    cap(thumb,center/U+axis*37,T)
finish('01 • Body and mitts',2)

# Sculpt a shallow smile directly into a sphere using concentric quad rings
# around a downward tilted axis. The entire face follows Head rigidly.
reset()
R=121.4
C=647
N=80
incl=.348
def front(u,v,d=0):
    y=sqrt(max(0,R*R-u*u-v*v))-d
    return (u,-y*cos(incl)-v*sin(incl),C+v*cos(incl)-y*sin(incl))
def mouth(t):
    x=45*cos(t)
    z=(610+9*min(1,sin(t)*2.8)+4*cos(t)**2) if sin(t)>=0 else 610+30*sin(t)
    dz=z-C
    return (x,dz*cos(incl)+sqrt(R*R-x*x-dz*dz)*sin(incl))
def lip(scale,depth):
    return [vert(front(scale*x,scale*v,depth)) for x,v in [mouth(i*2*pi/N) for i in range(N)]]
ring=lip(.16,22)
cap(ring,front(0,0,22),'Head',2)
for size,d,mat in [(.48,21,2),(.76,18,2),(.91,12,2),(.97,6,2),(.99,3,1),
                   (1.025,1,1),(1.075,-.8,0),(1.15,-.95,0),(1.23,0,0)]:
    new=lip(size,d)
    bridge(ring,new,mat);ring=new
for j in range(1,9):
    new=[]
    for i in range(N):
        t=i*2*pi/N;x,v=mouth(t);a=j/8
        new.append(vert(front(1.23*x*(1-a)+a*82*cos(t),1.23*v*(1-a)+a*82*sin(t))))
    bridge(ring,new);ring=new
offset=math.asin(82/R)
for j in range(1,39):
    t=offset+(pi-offset)*j/39
    new=[]
    for i in range(N):
        phi=i*2*pi/N
        u,v,d=R*sin(t)*cos(phi),R*sin(t)*sin(phi),R*cos(t)
        new.append(vert((u,-d*cos(incl)-v*sin(incl),C+v*cos(incl)-d*sin(incl))))
    bridge(ring,new);ring=new
cap(ring,(0,R*cos(incl),C+R*sin(incl)),'Head')
finish('02 • Head and recessed smile',0)

reset()
def eyePoint(s,t,r,raiseBy):
    def exp(v):return math.copysign(abs(v)**.74,v)
    x=s*43.5+9.2*r*exp(cos(t));z=666.5+25*r*exp(sin(t))
    return (x,-sqrt(R*R-x*x-(z-C)**2)-raiseBy,z)
for s in [-1,1]:
    ring=None
    for r,h,m in [(1.05,-2.5,5),(1,.55,5),(.86,2.8,5),(.68,4.3,4),(.36,5.2,4),(.16,5.4,4)]:
        new=[vert(eyePoint(s,i*pi/20,r,h)) for i in range(40)]
        if ring:bridge(ring,new,m)
        else:cap(new,eyePoint(s,0,0,-5),'Head',5)
        ring=new
    cap(ring,eyePoint(s,0,0,5.5),'Head',4)
finish('03 • Capsule eyes',0)
reset()
ring=None
for j in range(1,16):
    a=j*pi/16
    new=[vert(front(35*sin(a)*cos(i*pi/24),-24+19*sin(a)*sin(i*pi/24),16-11*cos(a))) for i in range(48)]
    if ring:bridge(ring,new,3)
    else:cap(new,front(0,-24,5),'Head',3)
    ring=new
cap(ring,front(0,-24,27),'Head',3)
finish('04 • Tongue',0)

# Freeze only the exported subdivision surface. Keep the editable low-density
# surface, skin weights and non-destructive modifiers in the .blend file.
for ob in objects:ob.select_set(True)
bpy.ops.export_scene.gltf(filepath=str(out/'Mallow.glb'),export_format='GLB',
    use_selection=True,export_apply=True,export_animations=False,export_skins=True,
    export_yup=True,export_texcoords=False,export_extras=True,export_all_influences=False)
for ob in objects:ob.select_set(False)
def point(obj,target):obj.rotation_euler=(xyz(target)-obj.location).to_track_quat('-Z','Y').to_euler()
stage=bpy.data.collections.new('Portrait studio')
scene.collection.children.link(stage)
def light(name,p,power,size,color):
    data=bpy.data.lights.new(name,'AREA');data.energy=power;data.shape='DISK';data.size=size;data.color=color
    ob=bpy.data.objects.new(name,data);stage.objects.link(ob);ob.location=xyz(p);point(ob,(0,0,400))
light('Key',(-630,-610,1060),88,1.7,(1,.94,.87))
light('Fill',(510,-520,600),33,1.9,(1,.96,.91))
light('Rim',(-90,440,1030),105,1.45,(1,.91,.80))
cam=bpy.data.objects.new('Front',bpy.data.cameras.new('Front'))
stage.objects.link(cam);cam.location=xyz((0,-1600,384));point(cam,(0,0,384))
cam.data.type='ORTHO';cam.data.ortho_scale=U*855;scene.camera=cam
scene.world=bpy.data.worlds.new('Soft night')
scene.world.color=(.13,.105,.088)
scene.render.engine='CYCLES';scene.cycles.samples=30;scene.cycles.use_denoising=False
scene.render.resolution_x=900;scene.render.resolution_y=900
scene.render.film_transparent=True
scene.render.filepath=str(out/'portrait.png')
for area in bpy.context.screen.areas:
    if area.type=='VIEW_3D':
        v=area.spaces.active;v.region_3d.view_location=xyz((0,0,380));v.region_3d.view_distance=2.45
        v.region_3d.view_rotation=(.70710678,.70710678,0,0)
        v.region_3d.view_perspective='ORTHO';v.shading.color_type='MATERIAL'
        v.overlay.show_floor=False;v.overlay.show_relationship_lines=False
stage.hide_viewport=True
bpy.ops.wm.save_as_mainfile(filepath=str(out/'Mallow.blend'))
if '--render' in sys.argv:bpy.ops.render.render(write_still=True)
