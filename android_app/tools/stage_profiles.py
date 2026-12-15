"""Compile offsets and material parameters for the stage resources in a local Android index."""
import base64
import hashlib
import json
import re
import sqlite3
import struct
import sys
import warnings
from pathlib import Path
root=Path(__file__).resolve().parents[2]
sys.path[:0]=[str(root/'desktop_app'),str(root/'desktop_app/lib')]
import UnityPy
import numpy as np
import wbtool

UnityPy.config.FALLBACK_UNITY_VERSION='2022.3.62f1'
warnings.filterwarnings('ignore')
cache=root/'android_app/build'
db=sqlite3.connect(cache/'device-meta.sqlite')
key=(root/'desktop_app/candidate.bin').read_bytes()
def bundle(name):
    h,seed=db.execute('select h,e from a where n=?',(name,)).fetchone()
    raw=(cache/h).read_bytes()
    return h,raw,UnityPy.load(wbtool.decrypt_bytes(raw,key,seed))

def basis(stage):
    _,_,env=bundle(f'Work/FieldTest/BattleViewCameraSetting/BattleView_BGb{stage:05}')
    tr=next(o.read() for o in env.objects if o.type.name=='Transform' and o.read().m_GameObject.read().m_Name=='BattleFieldCamera')
    rot=np.eye(3)
    while tr:
        q=tr.m_LocalRotation;x,y,z,w=q.x,q.y,q.z,q.w
        rot=np.array([[1-2*(y*y+z*z),2*(x*y-z*w),2*(x*z+y*w)],
                      [2*(x*y+z*w),1-2*(x*x+z*z),2*(y*z-x*w)],
                      [2*(x*z-y*w),2*(y*z+x*w),1-2*(x*x+y*y)]])@rot
        tr=tr.m_Father.read() if tr.m_Father.m_PathID else None
    return rot.flatten().tolist()

def b64(data):return base64.b64encode(data).decode()
def generate(name,shader):
    h,raw,env=bundle(name)
    scene=next(o.read() for o in env.objects if o.type.name=='RenderSettings')
    ptr=scene.m_SkyboxMaterial
    sky_edits={}
    if ptr.m_PathID:
        src=next(o for o in env.objects if o.path_id==ptr.m_PathID and o.type.name=='Material' and (not ptr.m_FileID or o.assets_file.name.lower()==scene.object_reader.assets_file.externals[ptr.m_FileID-1].path.split('/')[-1].lower()))
    else:
        src=next(o for o in env.objects if o.type.name=='Material' and o.assets_file.name.endswith('.sharedAssets'))
        reader=scene.object_reader;original=reader.get_raw_data()
        ptr.m_FileID=next(i for i,x in enumerate(reader.assets_file.externals,1) if x.path.split('/')[-1].lower()==src.assets_file.name.lower())
        ptr.m_PathID=src.path_id;scene.save()
        assert len(original)==len(reader.data)
        sky_edits[reader.assets_file.name]=[(reader.byte_start+i,b) for i,(a,b) in enumerate(zip(original,reader.data)) if a!=b]
    af=src.assets_file
    cube=next(o for o in af.objects.values() if o.type.name=='Cubemap')
    idx=next(i for i,x in enumerate(af.externals,1) if x.path.split('/')[-1].lower()==shader[0].lower())
    tree=src.read_typetree();tree['m_Shader']={'m_FileID':idx,'m_PathID':shader[1]}
    props=tree['m_SavedProperties'];props['m_TexEnvs']=[('_Tex',{'m_Texture':{'m_FileID':0,'m_PathID':cube.path_id},'m_Scale':{'x':1.,'y':1.},'m_Offset':{'x':0.,'y':0.}})]
    props['m_Floats']=[('_Exposure',1.),('_Rotation',0.)];props['m_Colors']=[('_Tint',dict(r=.5,g=.5,b=.5,a=1.))]
    src.save_typetree(tree)
    tex=cube.read();tex.m_Name='CraftStageBackdrop';tex.m_Width=tex.m_Height=1024;tex.m_TextureFormat=34;tex.m_MipCount=1;tex.m_CompleteImageSize=1024*1024//2;tex.m_ImageCount=6;tex.m_ColorSpace=1
    marker=b'AtelierCubeData!';tex.image_data=marker;tex.m_StreamData.path='';tex.m_StreamData.size=tex.m_StreamData.offset=0;tex.save()
    pos=cube.data.index(marker);assert cube.data[pos-4:pos]==struct.pack('<i',len(marker))
    data_offset=af.header.data_offset
    assert af.header.version==22
    af.reader.Position=0;meta=af.reader.read_bytes(data_offset)
    def slot(o):
        sig=struct.pack('<qqIi',o.path_id,o.byte_start-data_offset,o.byte_size,o.type_id)
        assert meta.count(sig)==1
        return meta.index(sig)+8
    nodes={}
    for o in env.objects:
        if o.type.name not in ('MeshRenderer','SkinnedMeshRenderer','ParticleSystemRenderer','TrailRenderer','LineRenderer','Terrain','BillboardRenderer'):continue
        r=o.read()
        if r.m_Enabled:
            original=o.get_raw_data();r.m_Enabled=False;r.save();delta=[i for i,(x,y) in enumerate(zip(original,o.data)) if x!=y]
            assert len(original)==len(o.data) and len(delta)==1 and original[delta[0]]==1 and o.data[delta[0]]==0
            nodes.setdefault(o.assets_file.name,[]).append(o.byte_start+delta[0])
    return dict(hash=h,sha=hashlib.sha256(raw).hexdigest(),nodes=nodes,skyEdits=sky_edits,materials=af.name,base=data_offset,materialSlot=slot(src),cubeSlot=slot(cube),material=b64(src.data),prefix=b64(cube.data[:pos-4]),suffix=b64(cube.data[pos+len(marker):]))
if __name__=='__main__':
    _,_,sh=bundle('shader');obj=next(o for o in sh.objects if o.type.name=='Shader' and o.read().m_ParsedForm.m_Name=='Skybox/Cubemap');shader=obj.assets_file.name,obj.path_id
    result={}
    for name, in db.execute("select n from a where n like 'Scenes/BGb%Reduction' order by n"):
        stage=int(re.search(r'BGb(\d+)',name)[1])
        if str(stage) not in result:result[str(stage)]=dict(basis=basis(stage),scenes={})
        result[str(stage)]['scenes'][name]=generate(name,shader)
        print(name,flush=True)
    (root/'android_app/assets/stages.json').write_text(json.dumps(result,separators=(',',':')),'utf8')
