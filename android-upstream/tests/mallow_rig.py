"""Check the exact binary packaged for Android, without Blender or third-party libraries."""
import json
from pathlib import Path
from struct import unpack_from
import sys

raw = Path(sys.argv[1]).read_bytes()
magic, version, size, length, kind = unpack_from('<4sIII4s',raw)
assert (magic, version, size, kind)==(b'glTF', 2, len(raw), b'JSON')
g=json.loads(raw[20:20+length])
data=memoryview(raw)[28+length:]
assert len(g['skins'])==1 and not g.get('animations')
joints=g['skins'][0]['joints']
names=[g['nodes'][j]['name'] for j in joints]
assert len(names)==len(set(names))
parent={child:n['name'] for n in g['nodes'] for child in n.get('children',[])}
def chain(*bones):
    for a,b in zip(bones,bones[1:]):
        assert parent[joints[names.index(b)]]==a,(a,b)
chain('Hips','Spine','UpperChest','Neck','Head')
for side in 'LR':
    chain('UpperChest',*(n+side for n in ('Clavicle','UpperArm','Forearm','Hand','Thumb')))
    chain('Hips',*(n+side for n in ('Thigh','Shin','Foot','Toe')))
def values(i):
    a=g['accessors'][i]
    v=g['bufferViews'][a['bufferView']]
    offset=v.get('byteOffset',0)+a.get('byteOffset',0)
    t={5121:'B',5123:'H',5126:'f'}[a['componentType']]
    for k in range(a['count']):
        yield unpack_from('<4'+t,data,offset+k*v.get('byteStride',{'B':4,'H':8,'f':16}[t]))
used=set()
count=0
for node in g['nodes']:
    if 'mesh' not in node:continue
    assert node['skin']==0
    mesh=g['meshes'][node['mesh']]
    for part in mesh['primitives']:
        attrs=part['attributes']
        assert 'JOINTS_1' not in attrs
        n=g['accessors'][attrs['POSITION']]['count']
        assert all(g['accessors'][attrs[key]]['count']==n for key in ('JOINTS_0','WEIGHTS_0'))
        for ids,weights in zip(values(attrs['JOINTS_0']),values(attrs['WEIGHTS_0'])):
            assert abs(sum(weights)-1)<.0001 and min(weights)>=0
            influences={names[j] for j,w in zip(ids,weights) if w>0}
            if not mesh['name'].startswith('01'):assert influences=={'Head'}
            used.update(influences)
            count+=1
assert set(names)-used=={'ClavicleL','ClavicleR'},set(names)-used
print(f'{count} vertices, {len(names)} joints. Chain, head attachment and weight checks passed.')
