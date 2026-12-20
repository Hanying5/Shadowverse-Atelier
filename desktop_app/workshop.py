from pathlib import Path
import sys,sqlite3,json,base64,os,io,struct,uuid,threading,webbrowser,hashlib,shutil,warnings
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from urllib.parse import urlsplit,parse_qs
ROOT=Path(__file__).resolve().parent
DATA=Path(os.environ.get('SZB_CRAFT_DATA',str(Path(sys.executable).parent/'影之工坊数据') if getattr(sys,'frozen',False) else str(ROOT/'用户数据')))
DATA.mkdir(parents=True,exist_ok=True)
import server_profiles
BASE_DATA=DATA
SERVER=server_profiles.active(BASE_DATA)
DATA=server_profiles.folder(BASE_DATA,SERVER)
DATA.mkdir(parents=True,exist_ok=True)
sys.path.insert(0,str(ROOT/'lib'))
from banks import replace_media,media_slots as voice_payloads
import UnityPy,wbtool
from PIL import Image
warnings.filterwarnings('ignore');UnityPy.config.FALLBACK_UNITY_VERSION='2022.3.62f1'
P=None
MASTER_RECOVERY=dict(restored=0,pending=[],tracked=0)
OUT=DATA/'cache'/'empty'
cards=[]
assets={}
deps={}
game_resources={}
game_cards={}
style_faces={}
KEY=(ROOT/'candidate.bin').read_bytes()
from functools import lru_cache
import copy
import local_art
import game_data
import leader_assets
import leader_copy
import leader_parts
import foil

def configure_game(value, loaded=None):
 global P,OUT,cards,assets,deps,stages,game_resources,game_cards,style_faces,MASTER_RECOVERY,LEADER_INDEX_STAMP
 if value.strip():
  import global_restore
  if global_restore.recover(DATA,game_data.find_persistent(value)):
   loaded=None
  state=loaded if loaded is not None else game_data.connect(value,DATA/'cache',KEY)
  P,assets,deps,cards,OUT,game_resources,game_cards=state
 else:
  P=None;assets={};deps={};cards=[];OUT=DATA/'cache'/'empty'
  game_resources={};game_cards={}
 LEADER_INDEX_STAMP=leader_copy.index_stamp(P) if P is not None else None
 style_faces={}
 if P is not None:
  master=assets[MASTER][0].read_bytes()
  styles={}
  for row in game_data.table(master,'CardStyleResource'):
   styles.setdefault(row[1],{})[row[0]]=row[2]
  for card in cards:
   pair=game_cards[card['id']][7];groups={}
   for state,cid in [(0,card['id']),(1,pair)]:
    if state and (card['typ']!=1 or cid==card['id']):continue
    for sid,rid in styles.get(cid,{}).items():
     record=game_resources.get(rid)
     if record is None:continue
     art=str(record[1])
     if 'Assets/_Wizard2Resources/Card/Textures/'+art not in assets and 'Card/Materials/'+art+'_M' not in assets:continue
     groups.setdefault(sid,[]).append(dict(art=art,state=state,resource=rid))
   if groups:style_faces.setdefault((card['art'],card['evo']),{}).update(groups)
 foil.PREMIUM_ART.clear()
 for key,groups in style_faces.items():
  for sid,faces in list(groups.items()):
   before=next((f for f in faces if f['state']==0),None)
   premium=next((f for f in faces if f['state']==1),None)
   if before is None:continue
   if premium:
    foil.PREMIUM_ART[before['art']]=premium['art']
    foil.PREMIUM_ART[str(int(before['art'])+1)]=str(int(premium['art'])+1)
   normal=[before]
   art=str(int(before['art'])+1)
   if 'Card/Header/log_'+art in assets and ('Assets/_Wizard2Resources/Card/Textures/'+art in assets or 'Card/Materials/'+art+'_M' in assets):
    normal.append(dict(art=art,state=1,resource=int(art)))
   groups[sid]=normal
 header_art={name.removeprefix('Card/Header/log_') for name in assets if name.startswith('Card/Header/log_')}
 alternate_bases=set()
 def has_face(art):
  return 'Assets/_Wizard2Resources/Card/Textures/'+art in assets or 'Card/Materials/'+art+'_M' in assets
 for art in header_art:
  if len(art)<3 or not art[-2:].isdigit():continue
  suffix=int(art[-2:])
  if suffix<2 or suffix%2:continue
  after=art[:-2]+str(suffix+1).zfill(2)
  if has_face(art) and (art[:-2]+"01" not in header_art or (after in header_art and has_face(after))):alternate_bases.add(art[:-2]+'00')
 for card in cards:card['hasVariants']=card['art'] in alternate_bases or any(f['state']==0 and f['art']!=card['art'] for fs in style_faces.get((card['art'],card['evo']),{}).values() for f in fs)
 card_resource_changed.cache_clear()
 material_png.cache_clear()
 variant_faces.cache_clear()
 card_hover_png.cache_clear()
 if 'reduced_stage' in sys.modules:sys.modules['reduced_stage'].sky_shader.cache_clear()
 stages=BattleStages(assets,OUT)
 MASTER_RECOVERY=dict(restored=0,pending=[],tracked=0)
 configured=settings().get('gamePath','')
 managed=False
 if P is not None and configured:
  try:managed=game_data.find_persistent(configured)==P
  except ValueError:pass
 if managed:
  import master_edits
  try:MASTER_RECOVERY=master_edits.synchronize(sys.modules[__name__])
  except OSError as error:
   from error_report import record
   record(DATA,str(error),'WARN','master-edits','E_MASTER_REPLAY',error=error)
   MASTER_RECOVERY=dict(restored=0,pending=[dict(reason=str(error))],tracked=len(master_edits.read(sys.modules[__name__])['entries']))
 if P is not None:
  # The legacy fixed cache name must follow the current master generation too.
  source=prior_backup(assets[MASTER][0]) or assets[MASTER][0]
  snapshot=source.read_bytes();cache=OUT/'master-original.bytes'
  if not cache.exists() or cache.read_bytes()!=snapshot:cache.write_bytes(snapshot)

def refresh_card_names(data):
 names=dict(game_data.table(data,'MasterTextLabel'))
 keys={row[0]:row[1] for row in game_data.table(data,'CardText')}
 for entry in cards:
  cid=entry['id'];entry['name']=names.get(keys.get(cid),names.get('CN_'+str(cid),str(cid)))

 game_data.update_catalog(cards)

def material_info(env):
 mat=next(o.read() for o in env.objects if o.type.name=='Material')
 ptr=dict(mat.m_SavedProperties.m_TexEnvs)['_MainTex'].m_Texture
 return mat,ptr

def load_bundle(name):
 path,key=assets[name]
 return UnityPy.load(wbtool.decrypt_bytes(path.read_bytes(),KEY,key))

def load_original_bundle(name):
 path,key=assets[name]
 source=prior_backup(path) or path
 return UnityPy.load(wbtool.decrypt_bytes(source.read_bytes(),KEY,key))

def original_png(name,file):
 env=load_original_bundle(name)
 if name.startswith('Card/Materials/'):
  texture=main_texture(name,env,original=True)
 else:
  texture=next(o.read() for o in env.objects if o.type.name=='Texture2D' and o.read().m_Name==file.stem)
 buffer=io.BytesIO();texture.image.save(buffer,'PNG')
 return buffer.getvalue()

def main_texture(n,env,original=False):
 mat,ptr=material_info(env)
 if ptr.m_FileID==0:return mat.object_reader.assets_file.objects[ptr.m_PathID].read()
 cab=mat.object_reader.assets_file.externals[ptr.m_FileID-1].path.split('/')[-1].lower()
 for dep in deps.get(n,[]):
  for obj in (load_original_bundle(dep) if original else load_bundle(dep)).objects:
   if obj.path_id==ptr.m_PathID and obj.assets_file.name.lower()==cab:return obj.read()
 raise ValueError('未定位到进化材质引用的主贴图')

@lru_cache(maxsize=20)
def material_png(n,stamp):
 t=main_texture(n,load_bundle(n));buf=io.BytesIO();t.image.save(buf,'PNG',compress_level=1)
 return buf.getvalue(),(t.m_Width,t.m_Height)

def preview(n):
 return material_png(n,assets[n][0].stat().st_mtime_ns)

def dimensions(n,f):
 if n.startswith('Card/Materials/'):return preview(n)[1]
 with Image.open(f) as im:return im.size

@lru_cache(maxsize=2048)
def variant_faces(art,evo):
 def available(number):
  return ('Assets/_Wizard2Resources/Card/Textures/'+number in assets or 'Card/Materials/'+number+'_M' in assets)
 result=[dict(label='进化前',art=art,variant=0,state=0)]
 evolved=art[:-2]+'01' if art.endswith('00') else evo
 if evolved and evolved!=art and available(evolved):
  result.append(dict(label='进化后',art=evolved,variant=0,state=1))
 if art.endswith('00'):
  prefix=art[:-2]
  numbers=set()
  for name in assets:
   if name.startswith('Card/Header/log_'+prefix):
    suffix=name.removeprefix('Card/Header/log_'+prefix)
    if len(suffix)==2 and suffix.isdigit():numbers.add(int(suffix))
  for before in sorted(n for n in numbers if n>=2 and n%2==0 and (1 not in numbers or n+1 in numbers)):
   group=before//2
   for state in (0,1):
    number=prefix+str(before+state).zfill(2)
    if before+state in numbers and available(number):
     result.append(dict(label='异画 '+str(group)+'（'+['进化前','进化后'][state]+'）',art=number,variant=group,state=state))
 known={face['art'] for face in result if face['state']==0}
 group=max(face['variant'] for face in result)
 for sid,faces in sorted(style_faces.get((art,evo),{}).items()):
  before=next((f for f in faces if f['state']==0),None)
  if before is None or before['art'] in known:continue
  group+=1;known.add(before['art'])
  for face in sorted(faces,key=lambda f:f['state']):
   result.append(dict(face,variant=group,label='异画 '+str(group)+'（'+['进化前','进化后'][face['state']]+'）'))
 return result

def variant_resource(card,group):
 face=next((f for f in variant_faces(card['art'],card['evo']) if f['variant']==group and f['state']==0),None)
 if face is None or group<=0:raise ValueError('无效的异画分组')
 return int(face.get('resource',face['art']))

def card_fields(data,card,group=0):
 if group:return fields(data,resource_id=variant_resource(card,group))
 return fields(data,card['id'])

def patch_card_fields(data,card,edits):
 if edits.get('base'):data=fields(data,card['id'],edits['base'])
 for group,edit in edits.get('variants',{}).items():
  data=fields(data,edit=edit,resource_id=variant_resource(card,int(group)))
 return data

def describe_slots(card,items):
 faces=variant_faces(card['art'],card['evo'])
 lookup={face['label']:face for face in faces}
 crests={face['art']:face['variant'] for face in faces if face['state']==0}
 descriptors=[]
 for label,name,file in items:
  metadata=dict(label=label,audio=file.suffix=='.wem',size=None if file.suffix=='.wem' else dimensions(name,file))
  base=label.split(' · ')[0]
  if base in lookup:
   face=lookup[base]
   layer='front' if name.endswith('_front') else 'back' if name.endswith('_back') else None
   metadata.update(kind='layer' if layer else 'header' if '横幅' in label else 'face',art=face['art'],variant=face['variant'],state=face['state'])
   if layer:metadata['layer']=layer
   metadata['foil']=metadata['kind']=='face' and foil.name(face['art']) in assets and assets[foil.name(face['art'])][0].is_file()
  elif name.startswith('Card/IconCrest/'):
   art=name.rsplit('CRT_',1)[1]
   metadata.update(kind='crest',art=art,variant=crests.get(art,0),state=0)
  descriptors.append(metadata)
 return descriptors

def slots(c):
 game_data.prepare_card(sys.modules[__name__],c)
 result=[]
 def add(label,n,img):
  if n in assets and img.is_file():result.append((label,n,img))
 art=c['art']
 variants=[(face['label'],face['art']) for face in variant_faces(art,c['evo'])]
 for label,num in variants:
  source='Assets/_Wizard2Resources/Card/Textures/'+num
  material='Card/Materials/'+num+'_M'
  img=OUT/'卡面'/(num+'.png')
  if source in assets:
   add(label,source,img)
  elif material in assets:
   result.append((label,material,img))
  from card_layers import layers
  for role,name in layers(sys.modules[__name__],num):
   add(label+' · '+('后景图层' if role=='back' else '前景图层（透明）'),name,OUT/'卡面'/(Path(name).name+'.png'))
  header='log_'+num
  add(label+' · 预览横幅 / 记牌器小图','Card/Header/'+header,
      OUT/'卡牌横幅与记牌器小图'/(header+'.png'))
 for cid,num in c['links']:
  n='Card/IconCrest/CRT_'+num
  if any(x[1]==n for x in result):continue
  add(('信仰' if (OUT/'信仰图标'/f'{cid}.png').exists() else '纹章')+' '+str(cid),n,OUT/'纹章图标'/'IconCrest'/('CRT_'+num+'.png'))
 for face in variant_faces(art,c['evo']):
  if face['variant']==0 or face['state']!=0:continue
  name='Card/IconCrest/CRT_'+face['art']
  add('异画 '+str(face['variant'])+' · 纹章',name,OUT/'纹章图标'/'IconCrest'/('CRT_'+face['art']+'.png'))
 voice=c['voice'] or 'dx_'+str(c['id'])
 for img in sorted((OUT/'卡牌语音'/'Japanese(JP)'/voice).glob('*.wem')):
  add(c.get('actions',{}).get(str(int(img.stem)),'语音')+' · '+img.stem,'sound/Windows/d/Japanese(JP)/'+voice+'.pck',img)
 return result
def voice_pack(voice):
 name='sound/Windows/d/Japanese(JP)/'+voice+'.pck'
 if name not in assets or not assets[name][0].is_file():raise ValueError('缺少该语音包')
 return assets[name][0].read_bytes()

def variant_voice_face(card,group):
 face=next((f for f in variant_faces(card['art'],card['evo']) if f['variant']==group and f['state']==0),None)
 if face is None:raise ValueError('无效的异画分组')
 return face

def variant_voice_plan(card,group):
 from banks import event_media
 face=variant_voice_face(card,group)
 voice=card['voice'] or 'dx_'+str(card['id'])
 record=game_resources.get(int(face.get('resource',face['art'])))
 variant_voice=(record[38] if record else '') or 'dx_'+face['art']
 if 'sound/Windows/d/Japanese(JP)/'+variant_voice+'.pck' not in assets:raise ValueError('这组异画没有独立语音，只能替换卡图与横幅')
 if 'sound/Windows/d/Japanese(JP)/'+voice+'.pck' not in assets:raise ValueError('这张卡在游戏里没有语音包，只能替换卡图与横幅')
 base=voice_pack(voice);variant=voice_pack(variant_voice)
 resource=game_resources.get(game_cards[card['id']][2])
 if not resource:raise ValueError('缺少该卡牌的资源数据')
 prefix='Play_'+voice+'_'
 suffixes={event[len(prefix):] for j in (39,41,42,43,45,46,47,48,49,50) for event in resource[j].split(',') if event.startswith(prefix)}
 base_map=event_media(base,['Play_'+voice+'_'+suffix for suffix in suffixes])
 variant_map=event_media(variant,['Play_'+variant_voice+'_'+suffix for suffix in suffixes])
 media_of=lambda table,name:table.get(name)
 by_suffix={}
 for suffix in suffixes:
  index=media_of(base_map,'Play_'+voice+'_'+suffix)
  if index is not None:by_suffix.setdefault(int(index),suffix)
 variant_of={}
 for suffix in suffixes:
  index=media_of(variant_map,'Play_'+variant_voice+'_'+suffix)
  if index is not None:variant_of.setdefault(suffix,int(index))
 rows=[]
 for j,(label,name,file) in enumerate(slots(card)):
  if file.suffix!='.wem':continue
  suffix=by_suffix.get(int(file.stem))
  if suffix is None:continue
  media=variant_of.get(suffix)
  if media is None:
   head=suffix.split('_')[0]
   media=variant_of.get('1') if head in ('1','7','8','9','11') else variant_of.get(head)
  if media is None:continue
  rows.append(dict(slot=j,media=media,label=label))
 return dict(voice=voice,variant=variant_voice,slots=rows)

def encode(n,b,items,stage_options=None,donor_name=None):
 from error_report import record
 record(DATA,'生成替换资源','DEBUG','resources','I_ENCODE',
        dict(resource=n,base_sha256=hashlib.sha256(b).hexdigest(),base_bytes=len(b),
             inputs=[dict(file=str(file),bytes=len(raw),sha256=hashlib.sha256(raw).hexdigest()) for file,raw in items]))
 if n.startswith('Scenes/BGb') and n.endswith('_Reduction'):
  from reduced_stage import rebuild
  options=stage_options or {}
  return rebuild(n,b,items[0][1],compatibility=options.get('compatibility',False),compatibility_size=options.get('compatibilitySize',1024))
 if n.endswith('.pck'):
  path=assets[n][0];backup=prior_backup(path)
  return replace_media(b,items,backup.read_bytes() if backup else b)
 if len(items)==1 and n.startswith(('Card/Materials/','Assets/_Wizard2Resources/Card/Textures/','Card/Header/','Card/IconCrest/','UI/Emblem/')):
  backup=prior_backup(assets[n][0])
  if backup:
   file,raw=items[0]
   with Image.open(io.BytesIO(raw)) as incoming,Image.open(io.BytesIO(original_png(n,file))) as original:
    if incoming.size==original.size and incoming.convert('RGBA').tobytes()==original.convert('RGBA').tobytes():
     return backup.read_bytes()
 key=assets[n][1];crypt=lambda data:wbtool.decrypt_bytes(data,KEY,key)
 env=UnityPy.load(crypt(b))
 for img,raw in items:
  if n.startswith('Card/Materials/'):
   mat,ptr=material_info(env);t=main_texture(n,env)
   if ptr.m_FileID:
    af=mat.object_reader.assets_file
    template=next((o for o in af.objects.values() if o.type.name=='Texture2D'),None)
    if template is None:raise ValueError('此材质包缺少可用的本地贴图类型')
    cloned=copy.copy(template);cloned.path_id=next(i for i in range(1,len(af.objects)+2) if i not in af.objects)
    af.objects[cloned.path_id]=cloned;t.object_reader=cloned;t.m_Name='Craft_MainTex'
    ptr.m_FileID=0;ptr.m_PathID=cloned.path_id;mat.save()
  else:t=next(o.read() for o in env.objects if o.type.name=='Texture2D' and o.read().m_Name==img.stem)
  im=Image.open(io.BytesIO(raw)).convert('RGBA')
  if im.size!=(t.m_Width,t.m_Height):raise ValueError('裁切尺寸不匹配')
  if n.startswith(('Assets/_Wizard2Resources/Card/Textures/','Card/Materials/')):
   from card_texture import set_image
   donor=None
   if donor_name and donor_name.startswith(('Assets/_Wizard2Resources/Card/Textures/','Card/Materials/')):
    source_env=load_bundle(donor_name)
    donor=main_texture(donor_name,source_env) if donor_name.startswith('Card/Materials/') else next(o.read() for o in source_env.objects if o.type.name=='Texture2D')
   strategy=set_image(t,im,donor)
   record(DATA,'卡面纹理编码','DEBUG','resources','I_CARD_TEXTURE',dict(resource=n,strategy=strategy,format=int(t.m_TextureFormat),mips=t.m_MipCount))
  else:t.set_image(im,mipmap_count=t.m_MipCount or 1)
  t.save()
 result=env.file.save(packer='lz4');check=UnityPy.load(result)
 if n.startswith('Card/Materials/'):main_texture(n,check).image.load()
 else:
  for img,_ in items:next(o.read().image.load() for o in check.objects if o.type.name=='Texture2D' and o.read().m_Name==img.stem)
 return crypt(result)
def settings():
 return server_profiles.settings(BASE_DATA,SERVER)

def backup_roots():
 cfg=settings()
 return list(dict.fromkeys([cfg['path'],*cfg['previous'],*([str(ROOT/'备份')] if SERVER=='cn' else [])]))

def configure_profile(server, persist=False):
 global DATA,SERVER
 cfg=server_profiles.settings(BASE_DATA,server)
 server_profiles.validate(BASE_DATA,server,cfg.get('gamePath',''),cfg['path'])
 data=server_profiles.folder(BASE_DATA,server);data.mkdir(parents=True,exist_ok=True)
 loaded=game_data.connect(cfg['gamePath'],data/'cache',KEY) if cfg.get('gamePath') else None
 old=SERVER;old_data=DATA;old_path=settings().get('gamePath','')
 try:
  SERVER=server;DATA=data;configure_game(cfg.get('gamePath',''),loaded)
  if persist:server_profiles.save(BASE_DATA/'server-mode.json',dict(server=server))
 except Exception:
  SERVER=old;DATA=old_data;configure_game(old_path);raise

def set_folder(value, game_path):
 path=Path(value.strip())
 if not path.is_absolute():raise ValueError('请输入绝对目录路径')
 path=path.resolve()
 server_profiles.validate(BASE_DATA,SERVER,game_path,str(path))
 if P is not None and path.is_relative_to(P.parents[1]):raise ValueError('请选择游戏安装目录以外的位置')
 path.mkdir(parents=True,exist_ok=True)
 cfg=settings()
 from backup_migration import BackupMigration
 migration=BackupMigration(cfg['path'],path)
 old_path=cfg['path']
 cfg['previous']=list(dict.fromkeys([*cfg.get('previous',[]),old_path]))
 cfg['path']=str(path);cfg['gamePath']=game_path
 tmp=DATA/('settings-'+uuid.uuid4().hex+'.tmp')
 try:
  tmp.write_text(json.dumps(cfg,ensure_ascii=False),'utf8')
  os.replace(tmp,DATA/'settings.json')
 except Exception:
  migration.rollback()
  raise
 finally:
  tmp.unlink(missing_ok=True)
 migration.finish()
 return str(path)

@lru_cache(maxsize=24)
def card_hover_png(name,art,stamp):
 with Image.open(io.BytesIO(current_png(name,Path(art+'.png')))) as image:
  # Card textures can be square in storage; the in-game face is 848:1024.
  image=image.convert('RGBA').resize((424,512),Image.Resampling.LANCZOS)
  stream=io.BytesIO();image.save(stream,'WEBP',quality=88);return stream.getvalue()

def prior_backup(f):
 if P is not None and f==assets[MASTER][0]:
  from master_edits import baseline
  current=baseline(sys.modules[__name__])
  if current:return current
 cfg=settings()
 candidates=[]
 for root in backup_roots():
  candidates.extend(x for x in Path(root).glob('*/'+f.name) if x.is_file())
 return min(candidates,key=lambda x:x.stat().st_mtime_ns,default=None)

def current_png(n,f):
 if n.startswith('Card/Materials/'):return preview(n)[0]
 env=load_bundle(n)
 tex=next(o.read() for o in env.objects if o.type.name=='Texture2D' and o.read().m_Name==f.stem)
 stream=io.BytesIO();tex.image.save(stream,'PNG',compress_level=1);return stream.getvalue()

def trim_png(raw):
 try:
  with Image.open(io.BytesIO(raw)) as source:im=source.convert('RGBA')
 except Exception:return raw
 width,height=im.size
 px=im.load()
 def blank(y):
  for x in range(width):
   r,g,b,a=px[x,y]
   if a>16 and not (r>238 and g>238 and b>238):return False
  return True
 top=0
 while top<height-1 and blank(top):top+=1
 bottom=height
 while bottom-1>top and blank(bottom-1):bottom-=1
 if (top,bottom)==(0,height):return raw
 if bottom-top<8:return raw
 stream=io.BytesIO();im.crop((0,top,width,bottom)).save(stream,'PNG',compress_level=1);return stream.getvalue()
from battle_field import MASTER,fields
from battle_stages import BattleStages
stages=BattleStages(assets,OUT)
@lru_cache(maxsize=4096)
def card_resource_changed(name,path,backup,stamp,cid,art,evo):
 current=path.read_bytes()
 original=backup.read_bytes()
 if current==original:return False
 if name==MASTER:
  if cid==10734120 and game_data.summon_name(original)!=game_data.summon_name(current):return True
  if game_data.card_name(original,cid)!=game_data.card_name(current,cid):return True
  if not evo:return False
  if fields(original,cid)!=fields(current,cid):return True
  for face in variant_faces(art,evo):
   if face['variant'] and not face['state']:
    resource=int(face['art'])
    if fields(original,resource_id=resource)!=fields(current,resource_id=resource):return True
  return False
 if any(name==foil.name(face['art']) for face in variant_faces(art,evo)):return True
 if name.endswith('.pck'):return voice_payloads(original)!=voice_payloads(current)
 if not name.startswith(('Card/Materials/','Assets/_Wizard2Resources/Card/Textures/','Card/Header/','Card/IconCrest/','UI/Emblem/')):return False
 def texture_from(data,original):
  env=UnityPy.load(wbtool.decrypt_bytes(data,KEY,assets[name][1]))
  if name.startswith('Card/Materials/'):return main_texture(name,env,original=original)
  stem=name.rsplit('/',1)[-1]
  return next(o.read() for o in env.objects if o.type.name=='Texture2D' and o.read().m_Name==stem)
 texture=texture_from(original,True)
 before=texture.image.convert('RGBA')
 after=texture_from(current,False).image.convert('RGBA')
 if before.size!=after.size:return True
 if before.tobytes()==after.tobytes():return False
 # Older versions restored PNGs by passing them through the texture compressor again.
 texture.set_image(before,mipmap_count=texture.m_MipCount or 1)
 return texture.image.convert('RGBA').tobytes()!=after.tobytes()

def stage_recipe(stage,layer):
 layers=stages.layers(stage,include_scene=layer>=2)
 if not 0<=layer<len(layers):raise ValueError('无效的背景图层')
 return DATA/'背景编辑数据'/str(stage)/(str(layer)+'.json'),assets[f'Scenes/BGb{stage:05}_Reduction'][0] if layer==0 else assets[layers[layer][0]][0]

def stage_originals(stage):
 if stage not in stages.ids:raise ValueError('未知场地')
 field=f'Field{stage:02}'
 names={f'Battle/Textures/{quality}/{field}' for quality in ('FieldLow','FieldSuperLow')}
 names.add(f'Assets/_Wizard2Resources/3d/Env/Battle/BGb{stage:05}')
 names.update(f'Scenes/BGb{stage:05}{suffix}' for suffix in ('_Reduction','_FullBake_Reduction'))
 cfg=settings();found={}
 for n in names:
  if n not in assets:continue
  file=assets[n][0]
  copies=[Path(root)/('战场-'+str(stage))/file.name for root in backup_roots()]
  original=min((f for f in copies if f.is_file()),key=lambda f:f.stat().st_mtime_ns,default=None)
  if original:found[n]=original
 if not found:raise ValueError('此场地没有可用的原始备份')
 return found
TOKEN=uuid.uuid4().hex
lock=threading.RLock()
class Handler(BaseHTTPRequestHandler):
 def log_message(self,*args):pass
 def handle_one_request(self):
  import time
  from error_report import OPERATION,record
  token=OPERATION.set(uuid.uuid4().hex[:12]);started=time.monotonic()
  self.diagnostic_status=None
  try:
   return super().handle_one_request()
  finally:
   if getattr(self,'command',None):
    op=urlsplit(getattr(self,'path','')).path.rsplit('/',1)[-1]
    record(DATA,'本地接口请求完成','INFO' if self.command=='POST' else 'DEBUG','http','I_REQUEST',
           dict(method=self.command,endpoint=op,status=self.diagnostic_status,
                elapsed_ms=round((time.monotonic()-started)*1000),retries=0))
   OPERATION.reset(token)
 def send_response(self,code,message=None):
  self.diagnostic_status=code
  from error_report import OPERATION
  super().send_response(code,message)
  self.send_header('X-Craft-Operation',OPERATION.get())

 def send(self,data,kind):
  self.send_response(200);self.send_header('Cache-Control','no-store');self.send_header('Content-Type',kind);self.send_header('Content-Length',str(len(data)));self.end_headers();self.wfile.write(data)
 def route(self):
  path=urlsplit(self.path)
  if not path.path.startswith('/'+TOKEN+'/'):raise ValueError('无效请求')
  return path.path.split('/')[-1],parse_qs(path.query)
 def do_GET(self):
  try:
   op,q=self.route()
   from error_report import OPERATION
   requested=self.headers.get('X-Craft-Operation','')
   if len(requested)<=64 and requested.replace('-','').isalnum():OPERATION.set(requested)
   if not op:return self.send((ROOT/'index.html').read_bytes(),'text/html;charset=utf-8')
   if op=='tile2.webp':
    import home_background as h
    source='UI/ArtCollection/Textures/BG/bg_artcollection_home_illustration_992512'
    if P is None:
     empty=io.BytesIO();Image.new('RGBA',(1,1),(0,0,0,0)).save(empty,'WEBP')
     return self.send(empty.getvalue(),'image/webp')
    if source not in assets or not assets[source][0].is_file():
     return self.send((ROOT/'home_entry.webp').read_bytes(),'image/webp')
    return self.send(h.home_tile(sys.modules[__name__]).read_bytes(),'image/webp')
   hero_files={'tile0.webp': 'image/webp', 'tile1.webp': 'image/webp', 'hero.png': 'image/png', 'hero.atlas': 'text/plain', 'class_1223.skel': 'application/octet-stream', 'spine-player.min.js': 'text/javascript', 'spine-player.min.css': 'text/css'}
   if op in hero_files:
    if op.startswith('spine-player'):
     source=ROOT/'hero1223'/op
    else:
     if op=='tile0.webp':
      bundle='Assets/_Wizard2Resources/Card/Textures/108441203'
     elif op=='tile1.webp':
      bundle='Battle/Textures/FieldLow/Field03'
     else:bundle=local_art.HERO
     art_assets=assets
     if op in ('tile0.webp','tile1.webp'):
      path,seed=assets[bundle]
      art_assets={bundle:(prior_backup(path) or path,seed)}
     source=local_art.image_file(OUT,art_assets,KEY,op,bundle)
    return self.send(source.read_bytes(),hero_files[op])
   if op=='wall-layout':return self.send(json.dumps(settings().get('wallLayout',dict(x=50,y=50,transparency=90))).encode(),'application/json')
   if op=='wallpaper':
    value=settings().get('wallpaper')
    if value:return self.send(base64.b64decode(value),'image/jpeg')
    return self.send(bytes.fromhex('47494638396101000100800000000000ffffff21f90401000000002c00000000010001000002024401003b'),'image/gif')
   if op=='settings':return self.send(json.dumps(dict(path=settings()['path'],gamePath=settings().get('gamePath',''),connected=P is not None,server=SERVER,serverName=server_profiles.LABELS[SERVER])).encode(),'application/json')
   if op=='app-status':return self.send(json.dumps(dict(connected=P is not None,error=STARTUP_ERROR,masterRecovery=MASTER_RECOVERY)).encode(),'application/json')
   if op=='modified-cards':
    cfg=settings();known={str(c['id']):c['id'] for c in cards};backups={}
    for root in backup_roots():
     for folder in Path(root).glob('*'):
      if folder.is_dir() and folder.name in known:
       for backup in folder.iterdir():
        if backup.is_file() and not backup.name.endswith('.tmp'):
         key=(folder.name,backup.name)
         if key not in backups or backup.stat().st_mtime_ns<backups[key].stat().st_mtime_ns:backups[key]=backup
    paths={path.name:(name,path) for name,(path,key) in assets.items()};modified=set()
    card_map={str(card['id']):card for card in cards}
    for (cid,filename),backup in backups.items():
     if cid in modified or filename not in paths:continue
     name,path=paths[filename]
     if not path.is_file():continue
     card=card_map[cid]
     stamp=(path.stat().st_mtime_ns,backup.stat().st_mtime_ns)
     if card_resource_changed(name,path,backup,stamp,card['id'],card['art'],card['evo']):
      modified.add(cid)
    return self.send(json.dumps(sorted(modified)).encode(),'application/json')
   if op=='cards':return self.send(json.dumps(cards).encode(),'application/json')
   if op=='foil.js':return self.send((ROOT/'foil.js').read_bytes(),'text/javascript;charset=utf-8')
   if op=='voice.js':return self.send((ROOT/'voice.js').read_bytes(),'text/javascript;charset=utf-8')
   if op=='field.js':return self.send((ROOT/'field.js').read_bytes(),'text/javascript;charset=utf-8')
   if op=='fieldpic':
    import re
    name=q['file'][0]
    if not re.fullmatch(r'(mask_)?frame2d_field_follower_(evol_|super_evol_)?(bronze|silver|gold|legend)\.png',name):raise ValueError()
    return self.send(local_art.image_file(OUT,assets,KEY,name,'Card/Frame/000/TexturesLow/'+name.removeprefix('mask_')[:-4]).read_bytes(),'image/png')
   if op=='home-list':
    import home_background as h
    return self.send(json.dumps(h.entries(sys.modules[__name__]),ensure_ascii=False).encode(),'application/json;charset=utf-8')
   if op in ('leader.js','leader_pick.js'):return self.send((ROOT/op).read_bytes(),'text/javascript;charset=utf-8')
   if op=='leader-list':
    rows=leader_assets.catalog(assets)
    import master_edits
    w=sys.modules[__name__]
    owners={e['owner'] for e in master_edits.read(w)['entries'].values() if e['kind']=='leader-text'} if rows else set()
    for row in rows:
     row.update(server=SERVER,scope=master_edits.directory(w).name,master=assets[MASTER][0].name,
                subtitleApplied='主战者-'+str(row['id']) in owners)
    return self.send(json.dumps(rows,ensure_ascii=False).encode(),'application/json;charset=utf-8')
   if op=='leader-portrait':
    png=leader_assets.portrait(assets,KEY,OUT,int(q['id'][0]))
    return self.send(png or b'','image/png')
   if op=='leader-skin-inspect':
    target,donor=int(q['target'][0]),int(q['source'][0])
    if target==donor or min(target,donor)<1:raise ValueError('请选择不同的目标和来源')
    result=dict(target=target,source=donor,targetVersion=leader_assets.resource_version(assets,target),sourceVersion=leader_assets.resource_version(assets,donor),scenes={},notes=[])
    for mode in ('vs','battle'):
     tn,sn=leader_assets.resource_name(target,mode),leader_assets.resource_name(donor,mode)
     ta,sa=leader_assets.downloaded(assets,tn),leader_assets.downloaded(assets,sn)
     item=dict(targetAvailable=ta,sourceAvailable=sa)
     if ta and sa:
      item['target']=leader_assets.open_scene(assets,KEY,OUT,target,mode)
      item['source']=leader_assets.open_scene(leader_game(donor).original_assets(mode),KEY,OUT,donor,mode)
     item['handling']='替换' if ta and sa else '保留目标' if ta else '跳过来源'
     result['scenes'][mode]=item
    battle=result['scenes']['battle']
    if battle['targetAvailable'] and battle['sourceAvailable']:
     import master_edits
     result['subtitles']=master_edits.subtitle_pair(sys.modules[__name__],target,donor)
    return self.send(json.dumps(result,ensure_ascii=False).encode(),'application/json;charset=utf-8')
   if op=='leader-frame':
    return self.send(leader_assets.frame_png(assets,KEY,OUT,int(q['id'][0])),'image/png')
   if op=='leader-frame-list':
    return self.send(json.dumps(leader_assets.frame_catalog(assets),ensure_ascii=False).encode(),'application/json;charset=utf-8')
   if op=='leader-frame-source':
    return self.send(leader_copy.frame_source_png(leader_game(int(q['id'][0])),int(q['source'][0])),'image/png')
   if op=='leader-frame-draft':
    game=leader_game(int(q['id'][0]));record=leader_copy.frame_record(game,q['token'][0])
    return self.send(leader_copy.frame_store(game).read(record['png']),'image/png')
   if op=='leader-open':
    identifier,scene=int(q['id'][0]),q['scene'][0]
    if identifier < 1 or scene not in leader_assets.SCENES:raise ValueError('无效主战者或场景')
    source=leader_game(identifier).original_assets(scene) if P is not None else assets
    info=leader_assets.open_scene(source,KEY,OUT,identifier,scene)
    if scene=='battle' and not info.get('error') and not info.get('externalResources'):
     path,seed=source[leader_assets.resource_name(identifier,scene)]
     try:
      env=UnityPy.load(wbtool.decrypt_bytes(path.read_bytes(),KEY,seed))
      _,tree=leader_assets.position_node(env)
      info['positionScale']=leader_assets.position_scale(env,identifier)
      info['position']=[tree['m_LocalPosition'][k] for k in ('x','y')]
      info['appliedPosition']=leader_game(identifier).state().get(scene,{}).get('position',info['position'])
     except ValueError as error:info['positionError']=str(error)
    return self.send(json.dumps(info,ensure_ascii=False).encode(),'application/json;charset=utf-8')
   if op=='leader-file':
    return self.send(*leader_assets.preview_file(OUT,q['revision'][0],q['name'][0]))
   if op=='leader-draft':
    name=q['name'][0]
    return self.send(leader_parts.draft_file(OUT,q['revision'][0],q['draft'][0],name),
                     leader_assets.MIME[name.rsplit('.',1)[1]])
   if op=='leader-png':
    return self.send(leader_parts.part_png(OUT,q['scene'][0],q['revision'][0],q['name'][0]),'image/png')
   if op=='leader-export':
    revisions={scene:q[scene][0] for scene in leader_assets.SCENES if scene in q}
    return self.send(leader_parts.export_zip(OUT,revisions,q.get('name',[None])[0]),'application/zip')
   if op in ('home-cover','home-preview','home-file'):
    import home_background as h
    w=sys.modules[__name__];identifier=int(q['id'][0])
    if op=='home-cover':return self.send(h.cover(w,identifier).read_bytes(),'image/webp')
    original=q.get('original')==['1']
    folder,info=h.preview(w,identifier,original)
    if op=='home-preview':return self.send(json.dumps(info).encode(),'application/json')
    filename=q['name'][0]
    allowed={info['skeleton'],info['atlas'],info.get('background'),*info['pages']}
    if filename not in allowed or Path(filename).name!=filename:raise ValueError('无效预览文件')
    payload=(folder/filename).read_bytes()
    if filename==info['atlas']:
     from urllib.parse import quote
     lines=payload.decode('utf8').splitlines()
     payload='\n'.join('home-file?id='+str(identifier)+'&name='+quote(line)+('&original=1' if original else '') if line in info['pages'] else line for line in lines).encode()
    return self.send(payload,'image/webp' if filename.endswith('.webp') else 'image/png' if filename.endswith('.png') else 'application/octet-stream')
   if op=='card_hover.js':return self.send((ROOT/'card_hover.js').read_bytes(),'text/javascript;charset=utf-8')
   if op=='home_background.js':return self.send((ROOT/'home_background.js').read_bytes(),'text/javascript;charset=utf-8')
   if op=='background.js':return self.send((ROOT/'background.js').read_bytes(),'text/javascript;charset=utf-8')
   if op=='server_profiles.js':return self.send((ROOT/'server_profiles.js').read_bytes(),'text/javascript;charset=utf-8')
   if op=='stage-recipe':
    path,target=stage_recipe(int(q['stage'][0]),int(q['layer'][0]))
    recipe=json.loads(path.read_text('utf8')) if path.is_file() else {}
    if recipe.get('stamp')!=str(target.stat().st_mtime_ns) and not (recipe.get('sceneHash') and recipe['sceneHash']==hashlib.sha256(target.read_bytes()).hexdigest()):recipe={}
    return self.send(json.dumps(recipe).encode(),'application/json')
   if op=='stage-capabilities':return self.send(b'{"restore":true}','application/json')
   if op=='stages':return self.send(json.dumps(stages.ids).encode(),'application/json')
   if op in ('stage-cover','stage-layers','stage-image'):
    stage=int(q['stage'][0])
    if op=='stage-cover':return self.send(stages.cover(stage),'image/png')
    detailed=q.get('detail',['0'])[0]=='1' if op=='stage-layers' else int(q['layer'][0])>=2
    layers=stages.layers(stage,include_scene=detailed)
    if op=='stage-layers':return self.send(json.dumps([f.stem for n,f in layers]).encode(),'application/json')
    n,f=layers[int(q['layer'][0])]
    if int(q['layer'][0])>=2:game_data.export_texture(sys.modules[__name__],n,f.parent,texture_name=f.stem)
    return self.send(current_png(n,f),'image/png')
   if P is None:raise ValueError('请先在设置中填写游戏路径')
   c=cards[int(q['i'][0])]
   if op in ('card-hover','card-hover-image'):
    choices=[]
    for face in variant_faces(c['art'],c['evo']):
     if face['variant'] or (c['typ']!=1 and face['state']):continue
     art=face['art'];name='Assets/_Wizard2Resources/Card/Textures/'+art
     if name not in assets:name='Card/Materials/'+art+'_M'
     if name not in assets or not assets[name][0].is_file():continue
     stamp=tuple((str(assets[n][0]),assets[n][0].stat().st_mtime_ns,assets[n][0].stat().st_ctime_ns,assets[n][0].stat().st_size)
                 for n in [name,*deps.get(name,[])] if n in assets and assets[n][0].is_file())
     revision=hashlib.sha256(('portrait-v2'+repr(stamp)).encode()).hexdigest()[:16]
     choices.append((face,name,stamp,revision))
    if op=='card-hover':
     return self.send(json.dumps(dict(name=c['name'],faces=[dict(label=face['label'],url='card-hover-image?i='+q['i'][0]+'&art='+face['art']+'&v='+revision) for face,name,stamp,revision in choices]),ensure_ascii=False).encode(),'application/json;charset=utf-8')
    chosen=next((item for item in choices if item[0]['art']==q.get('art',[''])[0]),None)
    if chosen is None:raise ValueError('无效的卡图预览')
    face,name,stamp,revision=chosen
    with lock:payload=card_hover_png(name,face['art'],stamp)
    return self.send(payload,'image/webp')
   if op=='foil-check':
    art=q['art'][0];action=q['action'][0];valid={v['art'] for v in variant_faces(c['art'],c['evo'])}
    if art not in valid or action not in valid|foil.PRESETS.keys()|{'original'}:raise ValueError('无效的闪卡替换')
    return self.send(json.dumps(dict(requiresCommon=foil.effective_action(sys.modules[__name__],art,action)!=action)).encode(),'application/json')
   if op=='variant-voice':return self.send(json.dumps(variant_voice_plan(c,int(q['group'][0]))).encode(),'application/json')
   if op=='variant-audio':
    from banks import clip_media
    plan=variant_voice_plan(c,int(q['group'][0]))
    slot=int(q['slot'][0])
    entry=next((row for row in plan['slots'] if row['slot']==slot),None)
    if entry is None:raise ValueError('这组异画没有对应的语音')
    payload=clip_media(voice_pack(plan['variant'])).get(int(entry['media']))
    if payload is None:raise ValueError('异画语音读取失败')
    return self.send(payload,'application/octet-stream')
   if op=='foil-preview':
    art=q['art'][0];action=q['action'][0];valid={v['art'] for v in variant_faces(c['art'],c['evo'])}
    if art not in valid or action not in valid|foil.PRESETS.keys()|{'current','original'}:raise ValueError('无效的闪卡资源')
    return self.send(json.dumps(foil.preview(sys.modules[__name__],art,action)).encode(),'application/json')
   if op=='field-default':
    source=prior_backup(assets[MASTER][0]) or OUT/'master-original.bytes'
    return self.send(json.dumps(card_fields(source.read_bytes(),c,int(q.get('variant',['0'])[0]))).encode(),'application/json')
   if op=='field':
    return self.send(json.dumps(card_fields(assets[MASTER][0].read_bytes(),c,int(q.get('variant',['0'])[0]))).encode(),'application/json')
   if op=='variant-field':
    data=assets[MASTER][0].read_bytes()
    group=int(q['variant'][0])
    return self.send(json.dumps(dict(before=card_fields(data,c),after=card_fields(data,c,group))).encode(),'application/json')
   if op=='art':
    game_data.export_texture(sys.modules[__name__],'Card/Header/log_'+c['art'],OUT/'卡牌横幅与记牌器小图')
    f=OUT/'卡牌横幅与记牌器小图'/('log_'+c['art']+'.png')
    if not f.exists():f=OUT/'卡面'/(c['art']+'.png')
    name='Card/Header/'+f.stem if f.stem.startswith('log_') else 'Assets/_Wizard2Resources/Card/Textures/'+f.stem
    return self.send(trim_png(current_png(name,f) if name in assets else f.read_bytes()),'image/png')
   s=slots(c)
   if op=='alignment':
    from header_render import header_transform
    label,_,header=s[int(q['s'][0])]
    base_label=label.split(' · ')[0]
    if '横幅' not in label:raise ValueError('请选择横幅')
    _,n,f=next(item for item in s if item[0]==base_label)
    source=io.BytesIO(preview(n)[0]) if n.startswith('Card/Materials/') else f
    with Image.open(source) as original,Image.open(header) as mask:
     return self.send(json.dumps(header_transform(original,mask).tolist()).encode(),'application/json')
   if op=='slots':return self.send(json.dumps(describe_slots(c,s)).encode(),'application/json')
   if op=='voice-original':
    _,name,f=s[int(q['s'][0])]
    if f.suffix!='.wem':raise ValueError('无效语音槽')
    from banks import media_key,media_slots
    path=assets[name][0];original=(prior_backup(path) or path).read_bytes()
    return self.send(media_slots(original)[media_key(f,original)],'application/octet-stream')
   if op=='listen':
    import tempfile,subprocess
    _,name,f=s[int(q['s'][0])]
    from banks import media_slots,media_key
    path=assets[name][0];backup=prior_backup(path)
    original=(backup or path).read_bytes();current=path.read_bytes()
    payload=media_slots(current)[media_key(f,original,current)]
    with tempfile.TemporaryDirectory() as d:
     wav=Path(d)/'sample.wav'
     f=Path(d)/'current.wem';f.write_bytes(payload)
     subprocess.run([str(ROOT/'audio'/'vgmstream-cli.exe'),'-o',str(wav),str(f)],check=True,stdout=subprocess.DEVNULL,creationflags=0x08000000)
     return self.send(wav.read_bytes(),'audio/wav')
   if op=='current':
    _,n,f=s[int(q['s'][0])];return self.send(current_png(n,f),'image/png')
   if op=='image':
    _,name,file=s[int(q['s'][0])]
    return self.send(original_png(name,file),'image/png')
   raise ValueError()
  except Exception as error:
   import traceback
   from error_report import record
   reference=record(DATA,str(error),'ERROR','http.get','E_RESOURCE',dict(endpoint=locals().get('op'),query=locals().get('q')),error)

   self.send_response(400);self.send_header('Content-Type','application/json;charset=utf-8');self.end_headers()
   self.wfile.write(json.dumps({'error':(str(error) or type(error).__name__)+'（错误编号 '+reference+'）'},ensure_ascii=False).encode('utf8'))
 def do_POST(self):
  global MASTER_RECOVERY
  try:
   op,q=self.route()
   from error_report import OPERATION
   requested=self.headers.get('X-Craft-Operation','')
   if len(requested)<=64 and requested.replace('-','').isalnum():OPERATION.set(requested)
   leader_copy_ops=('leader-frame-stage','leader-skin-build','leader-skin-apply','leader-skin-restore','leader-copy-submit','leader-copy-status','leader-copy-check','leader-copy-apply','leader-copy-restore')
   if op not in ('apply','header','settings','master-replay','server-switch','cross-import','stage-apply','stage-restore','audio-convert','audio-preview','foil-native','card-rename','home-apply','home-restore','leader-geometry','leader-import','leader-voice',*leader_copy_ops):raise ValueError('当前后台不支持此操作，请从桌面重新打开影之工坊')
   if self.headers.get('Origin')!='http://127.0.0.1:'+str(self.server.server_port):raise ValueError('请求来源错误')
   if self.headers.get('X-Craft-Server',SERVER)!=SERVER:raise ValueError('服务器模式已切换，请刷新界面后重试')
   length=int(self.headers['Content-Length'])
   if length>100_000_000:raise ValueError('单批文件过大')
   req=json.loads(self.rfile.read(length))
   if op=='leader-voice':
    mode=req['mode']
    if mode not in ('list','original','current','encode','preview','apply','restore','restore-all'):
     raise ValueError('不支持的语音操作')
    with lock:
     if P is None:raise ValueError('请先设置客户端目录')
     voice=leader_voice_game(int(req.get('id',1223)))
     leader_copy.recover_joint(leader_game(voice.identifier),voice)
     result=leader_copy.skin_voice(leader_game(voice.identifier),voice,req['skinToken'],mode,req) if req.get('skinToken') else voice.list_events(req['events']) if mode=='list' else voice.operation(mode,req)
    if isinstance(result,bytes):return self.send(result,'audio/wav')
    return self.send(json.dumps(result,ensure_ascii=False).encode(),'application/json;charset=utf-8')
   if op in leader_copy_ops:
    with lock:
     if P is None:raise ValueError('请先设置客户端目录')
     if req.get('destination','game')!='game':raise ValueError('请重新打开最新版主战者编辑器')
     copy_session=leader_game(int(req.get('id',1223)))
     if op in ('leader-copy-submit','leader-skin-apply','leader-skin-restore'):
      copy_session.subtitle_batch=(sys.modules[__name__],req.get('subtitles') or {})
     leader_copy.recover_joint(copy_session,leader_voice_game(copy_session.identifier))
     if op=='leader-frame-stage':result=leader_copy.frame_stage(copy_session,req)
     elif op=='leader-skin-build':
      source=req['source']
      if source['kind']=='installed' and 'battle' in req['scenes']:
       import master_edits
       pair=master_edits.subtitle_pair(sys.modules[__name__],copy_session.identifier,int(source['leaderId']))
       if req.get('subtitleVersion')!=pair['version']:raise ValueError('来源或目标字幕已变化，请重新选择来源')
      result=leader_copy.skin_build(copy_session,leader_voice_game(copy_session.identifier),req)
     elif op=='leader-skin-apply':result=leader_copy.skin_apply(copy_session,leader_voice_game(copy_session.identifier),req)
     elif op=='leader-skin-restore':result=leader_copy.skin_restore(copy_session,leader_voice_game(copy_session.identifier))
     elif op=='leader-copy-submit':
      identifier=int(req['id'])
      if req['server']!=SERVER or req['version']!=leader_assets.resource_version(assets,identifier):
       raise ValueError('客户端资源已变化，请重新打开主战者')
      result=leader_copy.apply_joint(copy_session,leader_voice_game(identifier),req['drafts'],req.get('sounds'),req.get('position'),req.get('frame'))
     elif op=='leader-copy-check':result=copy_session.prepare(req['drafts'])
     elif op=='leader-copy-apply':result=copy_session.apply(req['token'])
     elif op=='leader-copy-restore':result=copy_session.restore(req['scenes'])
     else:
      result=copy_session.status();result['frame']=leader_copy.frame_status(copy_session)
    return self.send(json.dumps(result,ensure_ascii=False).encode(),'application/json;charset=utf-8')
   if op in ('leader-geometry','leader-import'):
    if op=='leader-geometry':
     result=leader_parts.prepare(OUT,req['scene'],req['revision'],req['geometry'],SERVER)
    else:
     result=leader_parts.stage(OUT,req['revisions'],req['files'],req.get('manifest'),
                               req.get('previous'),req.get('resolutions'),req.get('remove',()),
                               remove_black=req.get('removeBlack') is True, scale_to_fit=req.get('scaleToFit') is True)
    return self.send(json.dumps(result,ensure_ascii=False).encode(),'application/json;charset=utf-8')
   from error_report import record
   context={k:req[k] for k in ('i','id','kind','server','stage','index','restore','path','gamePath','target','donor') if k in req}
   context['server_mode']=SERVER
   if isinstance(req.get('i'),int) and 0<=req['i']<len(cards):context['card_id']=cards[req['i']]['id']
   context['changed_slots']=list(req.get('changes',{}))[:100]
   context['input_bytes']=length
   if isinstance(req.get('recipe'),dict):
    recipe=req['recipe']
    context['recipe']={key:recipe[key] for key in ('zoom','x','y','white','postExposure','neutralPost','compatibility','compatibilitySize') if key in recipe}
    if isinstance(recipe.get('src'),str):context['source_sha256']=hashlib.sha256(recipe['src'].encode()).hexdigest()
   record(DATA,'执行操作','INFO','http.post','I_ACTION',dict(endpoint=op,parameters=context))
   if op=='server-switch':
    with lock:configure_profile(req['server'],persist=True)
    return self.send(json.dumps(dict(server=SERVER)).encode(),'application/json')
   if op=='master-replay':
    if P is None:raise ValueError('请先在设置中保存游戏路径')
    import master_edits
    result=master_edits.synchronize(sys.modules[__name__],force=req.get('force') is True,migrate=req.get('migrate') is True)
    MASTER_RECOVERY=result
    return self.send(json.dumps(result,ensure_ascii=False).encode(),'application/json;charset=utf-8')
   if op=='cross-import':
    from cross_server import execute
    with lock:message=execute(sys.modules[__name__],req)
    return self.send(message.encode(),'text/plain;charset=utf-8')
   if op in ('home-apply','home-restore'):
    import home_background as h
    with lock:
     target=int(req['target'])
     raw=h.replacement(sys.modules[__name__],target,int(req['donor'])) if op=='home-apply' else None
     message=h.commit(sys.modules[__name__],target,raw,int(req['donor']) if op=='home-apply' else None)
    return self.send(('主界面资源已更新，请重启游戏查看。'+message).encode(),'text/plain;charset=utf-8')
   if op=='card-rename':
    if P is None:raise ValueError('请先设置游戏目录')
    card=cards[int(req['i'])]
    target=assets[MASTER][0];data=target.read_bytes()
    base=prior_backup(target)
    original_name=game_data.card_name(base.read_bytes(),card['id']) if base else None
    restore=req.get('restore') is True
    title=(original_name or game_data.card_name(data,card['id'])) if restore else req['name']
    patched=game_data.rename_card(data,card['id'],title,original_name)
    if card['id']==10734120:
     patched=game_data.rename_summon(patched,game_data.summon_name(base.read_bytes() if base else data) if restore else title)
    backup=Path(settings()['path'])/str(card['id'])/target.name
    backup.parent.mkdir(parents=True,exist_ok=True)
    from config_pack import Transaction
    import tempfile
    with tempfile.TemporaryDirectory(dir=DATA) as folder:
     tx=Transaction(Path(folder));tx.backups[backup]=prior_backup(target) or target
     tx.put(target,patched);tx.commit(lambda p:None)
    refresh_card_names(patched)
    return self.send(json.dumps(card['name'],ensure_ascii=False).encode(),'application/json;charset=utf-8')
   if op=='foil-native':
    c=cards[int(req['i'])]
    art,action=req['art'],req['action']
    valid={v['art'] for v in variant_faces(c['art'],c['evo'])}
    if art not in valid or action not in valid|foil.PRESETS.keys()|{'current','original'}:
     raise ValueError('无效的闪卡资源')
    label,name,file=slots(c)[int(req['slot'])]
    if art not in {v['art'] for v in variant_faces(c['art'],c['evo']) if v['label']==label}:
     raise ValueError('卡面与闪卡资源不匹配')
    raw=base64.b64decode(req['image'],validate=True) if req.get('image') else current_png(name,file)
    with Image.open(io.BytesIO(raw)) as picture:
     return self.send(foil.native_preview(sys.modules[__name__],art,action,picture),'image/webp')
   if op=='audio-preview':
    import tempfile,subprocess
    with tempfile.TemporaryDirectory() as folder:
     source=Path(folder)/'preview.wem';target=Path(folder)/'preview.wav'
     source.write_bytes(base64.b64decode(req['audio'],validate=True))
     subprocess.run([str(ROOT/'audio'/'vgmstream-cli.exe'),'-o',str(target),str(source)],check=True,capture_output=True,timeout=30,creationflags=0x08000000)
     return self.send(target.read_bytes(),'audio/wav')
   if op=='audio-convert':
    from audio_encoder import convert
    label,name,source=slots(cards[int(req['i'])])[int(req['slot'])]
    if source.suffix!='.wem':raise ValueError('无效语音槽')
    converted=convert(base64.b64decode(req['audio'],validate=True),source.read_bytes())
    return self.send(json.dumps({'wem':base64.b64encode(converted).decode()}).encode(),'application/json')
   if op=='settings':
    with lock:
     game_path=req.get('gamePath','').strip()
     loaded=None
     if game_path:
      new_p=game_data.find_persistent(game_path)
      if Path(req['path']).resolve().is_relative_to(new_p.parents[1]):raise ValueError('请选择游戏目录之外的备份路径')
      loaded=game_data.connect(game_path,DATA/'cache',KEY)
     folder=set_folder(req['path'],game_path)
     configure_game(game_path,loaded)
     if P is not None:
      original=prior_backup(assets[MASTER][0])
      if original:(OUT/'master-original.bytes').write_bytes(original.read_bytes())

    return self.send(folder.encode(),'text/plain;charset=utf-8')
   if op=='stage-restore':
    stage=int(req['stage']);groups=stage_originals(stage);backup_id='战场-'+str(stage)
   elif op=='stage-apply':
    stage=int(req['stage']);groups=stages.groups(stage,int(req['layer']),base64.b64decode(req['image'],validate=True),req.get('recipe'))
    backup_id='战场-'+str(stage)
   else:
    s=slots(cards[req['i']]);groups={};backup_id=str(cards[req['i']]['id'])
   if op=='header':
    from header_render import make_header
    j=int(req['slot']);label,n,f=s[j]
    if label not in {face['label'] for face in variant_faces(cards[req['i']]['art'],cards[req['i']]['evo'])}:raise ValueError('无效的卡面')
    header=next(item[2] for item in s if item[0]==label+' · 预览横幅 / 记牌器小图')
    source=io.BytesIO(preview(n)[0]) if n.startswith('Card/Materials/') else f
    with Image.open(source) as original,Image.open(header) as mask,Image.open(io.BytesIO(base64.b64decode(req['image'],validate=True))) as replacement:
     return self.send(make_header(original,mask,replacement),'image/png')
   for k,v in ({} if op.startswith('stage-') else req['changes']).items():
    _,n,f=s[int(k)];groups.setdefault(n,[]).append((f,base64.b64decode(v,validate=True)))
   if op=='apply':
    for name,items in list(groups.items()):
     if not name.startswith('Card/IconCrest/CRT_'):continue
     emblem='utx_tex_em_'+name.rsplit('CRT_',1)[1]
     target='UI/Emblem/'+emblem
     if target not in assets or not assets[target][0].is_file():continue
     file,raw=items[-1]
     icon=Path(emblem+'.png')
     original=original_png(target,icon)
     if raw==original_png(name,file):
      converted=original
     else:
      with Image.open(io.BytesIO(original)) as template,Image.open(io.BytesIO(raw)) as art:
       output=io.BytesIO()
       art.convert('RGBA').resize(template.size,Image.Resampling.LANCZOS).save(output,'PNG')
       converted=output.getvalue()
     groups[target]=[(icon,converted)]
   if op=='apply' and req.get('foils'):
    card=cards[req['i']];valid={v['art'] for v in variant_faces(card['art'],card['evo'])}
    for art,action in req['foils'].items():
     if art not in valid or action not in valid|foil.PRESETS.keys()|{'original'}:raise ValueError('无效的闪卡替换')
     groups[foil.name(art)]=foil.replacement(sys.modules[__name__],art,action)
   if op=='apply' and (req.get('field') or req.get('variantFields')) and cards[req['i']]['typ']==1:groups[MASTER]=dict(base=req.get('field'),variants=req.get('variantFields',{}))
   if op=='apply':
    from card_layers import expand
    expand(sys.modules[__name__],groups)
   with lock:
    from config_pack import Transaction
    import tempfile
    batch=Path(settings()['path'])/backup_id
    with tempfile.TemporaryDirectory(dir=DATA) as folder:
     tx=Transaction(Path(folder))
     tx.master_sources={backup_id:req.get('field',{}).get('sourceVariant')} if isinstance(req.get('field'),dict) else {}
     for n,items in groups.items():
      f,e=assets[n];b=f.read_bytes()
      donor=None
      if op=='apply' and len(items)==1 and isinstance(items,list):
       for target_slot,source_slot in req.get('sources',{}).items():
        if s[int(target_slot)][1]==n:donor=s[int(source_slot)][1]
      patched=items if isinstance(items,bytes) else items.read_bytes() if op=='stage-restore' else patch_card_fields(b,cards[req['i']],items) if n==MASTER else encode(n,b,items,stage_options=req.get('recipe') if op=='stage-apply' else None,donor_name=donor)
      if op!='stage-restore':tx.backups[batch/f.name]=prior_backup(f) or f
      tx.put(f,patched)
     if op=='stage-restore':
      for recipe_file in (DATA/'背景编辑数据'/str(stage)).glob('*.json'):tx.put(recipe_file,b'{}')
     if op=='stage-apply' and 'recipe' in req:
      path,target=stage_recipe(int(req['stage']),int(req['layer']))
      recipe=dict(req['recipe'],sceneHash=hashlib.sha256(tx.current(target)).hexdigest());recipe.pop('stamp',None)
      tx.put(path,json.dumps(recipe).encode())
     tx.commit(lambda p:None)
   self.send(str(batch).encode(),'text/plain;charset=utf-8')
  except Exception as ex:
   import traceback
   from error_report import record
   reference=record(DATA,str(ex),'ERROR','http.post','E_WRITE' if isinstance(ex,PermissionError) else 'E_OPERATION',dict(endpoint=locals().get('op')),ex)
   self.send_response(400);self.send_header('Content-Type','text/plain; charset=utf-8');self.end_headers()
   self.wfile.write(((str(ex) or ('操作失败（'+type(ex).__name__+'）'))+'（错误编号 '+reference+'）').encode('utf8'))
def leader_game(identifier=1223):
 return leader_copy.LeaderGame(DATA,P,SERVER,OUT,assets,KEY,LEADER_INDEX_STAMP,identifier)

def leader_voice_game(identifier=1223):
 return leader_copy.LeaderVoiceGame(DATA,P,SERVER,OUT,assets,KEY,LEADER_INDEX_STAMP,identifier)

STARTUP_ERROR=''
try:
 configure_game(settings().get('gamePath',''))
except Exception as error:
 configure_game('')
 from error_report import record
 record(DATA,str(error),'ERROR','startup','E_GAME_LOAD',error=error)
 STARTUP_ERROR=str(error)
if P is not None:
 for backup in (DATA/'主战者备份').glob('[0-9]*'):
  if not backup.is_dir() or not backup.name.isascii() or not backup.name.isdecimal():continue
  identifier=int(backup.name)
  try:leader_copy.recover_joint(leader_game(identifier),leader_voice_game(identifier))
  except (OSError,ValueError) as error:
   from error_report import record
   record(DATA,str(error),'WARN','leader-game','E_LEADER_RECOVERY',error=error)
   continue
  for editor in (leader_game,leader_voice_game):
   try:editor(identifier).recover()
   except (OSError,ValueError) as error:
    from error_report import record
    record(DATA,str(error),'WARN','leader-game','E_LEADER_RECOVERY',error=error)

# Keep client selection and resource reads/writes in the same session.
def synchronized(method):
 def run(self):
  with lock:return method(self)
 return run
Handler.do_GET=synchronized(Handler.do_GET)
Handler.do_POST=synchronized(Handler.do_POST)
