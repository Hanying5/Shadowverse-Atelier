"""Read-only leader catalog and Spine preview assets."""

import hashlib
import io
import json
import re
from tempfile import NamedTemporaryFile
from pathlib import Path
from urllib.parse import urlencode

import UnityPy

import game_data
import wbtool


SCENES = {"battle": "class", "vs": "vs"}
CACHE_VERSION = "leader-t0-v2"
MIME = {"skel": "application/octet-stream", "atlas": "text/plain;charset=utf-8",
        "png": "image/png"}

# Static UI and quality fallbacks belong to the same installed skin replacement.
STATIC_SLOTS = {
    'portrait': ('battle', 'UI/ClassChar/utx_pict_leader_{id}_00'),
    'class_button': ('battle', 'UI/ClassChar/utx_btn_class_leader_{id}'),
    'skin_button': ('battle', 'UI/ClassChar/utx_btn_leader_skin_{id}'),
    'deck': ('battle', 'UI/Deck/utx_tex_deck_set_leader_{id}'),
    'deck_character': ('battle', 'UI/Deck/utx_tex_deck_set_leader_{id}_char'),
    'skin_thumbnail': ('battle', 'UI/LeaderSkinThumbnail/utx_base_leaderskin_thumbnail_{id}'),
    'battle_low': ('battle', 'Battle/Textures/LeaderSkinLow/class_{id}'),
    'vs_static': ('vs', 'Battle/Textures/LeaderSkinVs/vs_{id}_left'),
    'vs_low': ('vs', 'Battle/Textures/LeaderSkinVsLow/vs_{id}_left_low'),
}


def resource_name(identifier, scene):
    return f"Prefabs/LeaderSkin/{SCENES[scene]}_{identifier}"


def position_node(env):
    objects = {o.path_id: o for o in env.objects}
    matches = []
    for obj in env.objects:
        if obj.type.name != 'Transform':
            continue
        tree = obj.read_typetree()
        go = objects.get(tree['m_GameObject']['m_PathID'])
        if go and go.read().m_Name == 'Offset':
            parent = objects.get(tree['m_Father']['m_PathID'])
            if parent:
                pt = parent.read_typetree()
                pg = objects.get(pt['m_GameObject']['m_PathID'])
                if pg and pg.read().m_Name == 'Scale':
                    matches.append((obj, tree))
    if len(matches) != 1:
        raise ValueError('此角色没有可唯一识别的 Offset 位置节点')
    return matches[0]


def frame_resource(assets, identifier):
    name = f'UI/LeaderSkinFrame/utx_base_btl_leader_{identifier}'
    return (name, False) if downloaded(assets, name) else ('Atlas/BattleNormalMap', True)


def frame_layout(env, common):
    if common:
        sprites = [o for o in env.objects if o.type.name == 'Sprite' and o.read().m_Name == 'utx_base_btl_leader']
        if len(sprites) != 1:raise ValueError('公共框 Sprite 无法唯一匹配')
        tree = sprites[0].read_typetree()
        atlas = next(o.read_typetree() for o in env.objects if o.path_id == tree['m_SpriteAtlas']['m_PathID'])
        entries = [v for k,v in atlas['m_RenderDataMap'] if k == tree['m_RenderDataKey']]
        if len(entries) != 1:raise ValueError('公共框图集区域无法唯一匹配')
        entry = entries[0];rect = entry['textureRect']
        if (entry['settingsRaw'] >> 2) & 15:raise ValueError('旋转的公共框尚不支持写回')
        texture = next(o for o in env.objects if o.path_id == entry['texture']['m_PathID'])
        for k,v in atlas['m_RenderDataMap']:
            if k == tree['m_RenderDataKey'] or v['texture'] != entry['texture']:continue
            other = v['textureRect']
            if max(rect['x'],other['x']) < min(rect['x']+rect['width'],other['x']+other['width']) and max(rect['y'],other['y']) < min(rect['y']+rect['height'],other['y']+other['height']):
                raise ValueError('公共框区域与其他图片交叠，停止写入')
        values = [rect[k] for k in ('x','y','width','height')]
    else:
        textures = [o for o in env.objects if o.type.name == 'Texture2D']
        if len(textures) != 1:raise ValueError('专属框纹理无法唯一匹配')
        texture = textures[0];t = texture.read();values = [0,0,t.m_Width,t.m_Height]
    if any(v != int(v) or int(v)%4 for v in values):raise ValueError('框体区域未按压缩块对齐，停止写入')
    return texture, tuple(map(int,values))


def frame_catalog(assets):
    rows = [dict(id=0,name='公共框（所有共用角色）')]
    names = {row['id']:row['name'] for row in catalog(assets)}
    for name in sorted(assets):
        match = re.fullmatch(r'UI/LeaderSkinFrame/utx_base_btl_leader_(\d+)',name)
        if match and downloaded(assets,name):
            identifier=int(match[1]);rows.append(dict(id=identifier,name=names.get(identifier,'框体')+' · '+str(identifier)))
    return rows


def frame_png(assets, key, cache, identifier):
    name, common = frame_resource(assets, identifier)
    if not downloaded(assets, name):
        raise ValueError('本机缺少专属框和公共战斗图集，请补齐游戏资源')
    path, seed = assets[name]
    raw = path.read_bytes()
    target = cache / 'leader-frames' / (hashlib.sha256(raw).hexdigest()+('-common-v1' if common else '')+'.png')
    if not target.exists():
        env = UnityPy.load(wbtool.decrypt_bytes(raw, key, seed))
        if common:
            textures = [o.read() for o in env.objects if o.type.name == 'Sprite']
            textures = [s for s in textures if s.m_Name == 'utx_base_btl_leader']
        else:
            textures = [o.read() for o in env.objects if o.type.name == 'Texture2D']
        if len(textures) != 1:raise ValueError('主战者框无法唯一匹配')
        with textures[0].image as image, io.BytesIO() as output:
            image.save(output, 'PNG');write_cache(target, output.getvalue())
    return target.read_bytes()


def position_scale(env, identifier):
    objects = {o.path_id:o for o in env.objects}
    data = []
    renderers = []
    for obj in env.objects:
        if obj.type.name != 'MonoBehaviour':continue
        tree = obj.read_typetree()
        if tree.get('m_Name') == f'class_{identifier}_SkeletonData' and 'scale' in tree:
            data.append((obj.path_id,tree['scale']))
        if 'skeletonDataAsset' in tree:renderers.append(tree)
    if len(data)!=1:raise ValueError('无法确定角色的骨骼单位比例')
    renderers=[r for r in renderers if r['skeletonDataAsset']['m_PathID']==data[0][0]]
    if len(renderers)!=1:raise ValueError('无法唯一确定主体渲染节点')
    go=objects[renderers[0]['m_GameObject']['m_PathID']].read_typetree()
    transforms=[objects[c['component']['m_PathID']] for c in go['m_Component'] if objects[c['component']['m_PathID']].type.name=='Transform']
    if len(transforms)!=1:raise ValueError('无法确定主体变换')
    stop,_=position_node(env);obj=transforms[0];scale=data[0][1]
    seen=set()
    while obj.path_id!=stop.path_id:
        if obj.path_id in seen:raise ValueError('主体变换父节点循环')
        seen.add(obj.path_id);tree=obj.read_typetree();s=tree['m_LocalScale']
        if abs(s['x']-s['y'])>1e-6 or s['x']<=0:raise ValueError('主体使用非等比变换，尚未适配位置预览')
        scale*=s['x'];obj=objects[tree['m_Father']['m_PathID']]
    return scale


def voice_resource_name(identifier):
    return f"sound/Windows/d/Japanese(JP)/dx_btl_{identifier}.pck"


def downloaded(assets, name):
    entry = assets.get(name)
    return bool(entry and entry[0].is_file())


def catalog(assets):
    if not assets:
        return []
    master = assets["Master/mastermemory.bytes"][0].read_bytes()
    rows = game_data.table(master, "MasterTextLabel")
    labels = dict(rows)
    subtitles = {}
    for key, text in rows:
        if key.startswith('ET_'):
            group = subtitles.setdefault(key.rsplit('_', 1)[-1], {})
            group[key] = text if key not in group else None
    entries = []
    for identifier in sorted({int(row[0]) for row in game_data.table(master, "LeaderSkinMaster")}):
        available = {scene: downloaded(assets, resource_name(identifier, scene)) for scene in SCENES}
        available["voice"] = downloaded(assets, voice_resource_name(identifier))
        if not any(available.values()):
            continue
        entries.append(dict(id=identifier, name=labels.get(f"LSPT_N{identifier}", str(identifier)),
                            available=available, subtitles=subtitles.get(str(identifier), {}),
                            version=resource_version(assets, identifier)))
    return entries


def atlas_pages(atlas):
    pages = []
    page = None
    for raw in atlas.splitlines():
        line = raw.strip()
        if not line:
            page = None
        elif ":" not in line and page is None:
            page = dict(name=line, attributes={}, regions=[], details={})
            pages.append(page)
        elif ":" not in line:
            page["regions"].append(line)
            if line in page["details"]:
                raise ValueError(f"图集部件名称重复：{line}")
            page["details"][line] = {}
        elif page is not None:
            key, value = line.split(":", 1)
            target = page["details"][page["regions"][-1]] if page["regions"] else page["attributes"]
            target[key.strip()] = value.strip()
    if not pages or any(not page["regions"] for page in pages):
        raise ValueError("图集缺少有效页面或部件")
    return pages


def write_cache(target, data):
    target.parent.mkdir(parents=True, exist_ok=True)
    temporary = None
    try:
        with NamedTemporaryFile(dir=target.parent, prefix="", suffix=".tmp", delete=False) as stream:
            temporary = Path(stream.name)
            stream.write(data)
        temporary.replace(target)
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)


def texture_page(page, textures, materials):
    name = Path(page["name"]).stem
    width, height = map(int, page["attributes"]["size"].split(","))
    matches = [(obj, texture) for obj, texture in textures
               if texture.m_Name == name and (texture.m_Width, texture.m_Height) == (width, height)]
    if not matches:
        matches=[(obj,texture) for obj,texture in textures if texture.m_Name==name]
    if len(matches) > 1:
        matches = [(obj, texture) for obj, texture in matches
                   if any(material.m_Name == name and target is obj
                          for material, _, target in materials)]
    if len(matches) != 1:
        raise ValueError(f"无法唯一匹配图集纹理 {page['name']}")
    obj, texture = matches[0]
    refs = [dict(name=material.m_Name, id=str(path_id), property=str(prop))
            for material, (path_id, prop), target in materials if target is obj]
    if not refs:
        raise ValueError(f"找不到 {page['name']} 的材质引用")
    stream = texture.m_StreamData
    details = dict(name=page["name"], width=width, height=height, actualWidth=texture.m_Width, actualHeight=texture.m_Height,
                   id=str(obj.path_id), format=texture.m_TextureFormat,
                   mipCount=texture.m_MipCount, materials=refs,
                   stream=dict(path=stream.path, offset=stream.offset, size=stream.size)
                   if stream and stream.path else None,
                   pma=page["attributes"].get("pma") == "true")
    return texture, details


def material_textures(env):
    refs = []
    for obj in env.objects:
        if obj.type.name == "Material":
            material = obj.read()
            for prop, value in material.m_SavedProperties.m_TexEnvs:
                ref = value.m_Texture
                if ref.m_PathID:
                    try:
                        target = ref.deref()
                    except (FileNotFoundError, KeyError, ValueError):
                        continue
                    refs.append((material, (obj.path_id, prop), target))
    return refs


def preview_layer(stem, label, index, texts, textures, materials, folder, revision):
    skel, atlas = (texts.get(f"{stem}.{ext}", []) for ext in ("skel", "atlas"))
    if len(skel) != 1 or len(atlas) != 1:
        raise ValueError(f"{stem} 缺少可唯一识别的骨骼或图集")
    source = atlas[0][1].decode("utf-8-sig")
    pages = {}
    page_info = []
    for number, page in enumerate(atlas_pages(source)):
        texture, details = texture_page(page, textures, materials)
        filename = f"{index}-{number}.png"
        pages[page["name"]] = "leader-file?" + urlencode(dict(revision=revision, name=filename))
        page_info.append(details)
        target = folder / filename
        if not target.is_file():
            image = texture.image
            if image.size != (details['width'],details['height']):
                resized=image.resize((details['width'],details['height']))
                image.close();image=resized
            try:
                with io.BytesIO() as output:
                    image.save(output, format="PNG")
                    write_cache(target, output.getvalue())
            finally:
                image.close()
    skeleton = f"{index}.skel"
    atlas_file = f"{index}.atlas"
    write_cache(folder / skeleton, skel[0][1])
    write_cache(folder / atlas_file,
                "\n".join(pages.get(line.strip(), line) for line in source.splitlines()).encode())
    return dict(label=label, skeleton=skeleton, atlas=atlas_file, files=[skeleton, atlas_file,
                *(f"{index}-{number}.png" for number in range(len(page_info)))],
                skeletonId=str(skel[0][0]), atlasId=str(atlas[0][0]), pages=page_info,
                atlasHash=hashlib.sha256(atlas[0][1]).hexdigest())


def external_1505(assets, key, env):
    """Resolve both timeline packages referenced by the battle prefab."""
    references = {ref.name.lower() for file in env.assets for ref in file.externals}
    loaded = []
    signatures = []
    for mode in ('Excite', 'Evolve'):
        name = f'Battle/Timeline/{mode}_1505'
        if not downloaded(assets, name):
            raise ValueError(f'缺少 1505 外部演出包 {name}')
        path, seed = assets[name]
        raw = path.read_bytes()
        timeline = UnityPy.load(wbtool.decrypt_bytes(raw, key, seed))
        if not any(file.name.lower() in references for file in timeline.assets):
            raise ValueError(f'1505 本体未引用演出包 {name}')
        texts = {obj.m_Name: obj.m_Script
                 for reader in timeline.objects if reader.type.name == 'TextAsset'
                 for obj in [reader.read()]}
        try:
            signatures.append((texts['class_1505.skel'], texts['class_1505.atlas']))
        except KeyError as error:
            raise ValueError(f'1505 演出包缺少主体 {name}') from error
        loaded.append((name, raw, timeline))
    if signatures[0] != signatures[1]:
        raise ValueError('1505 两个外部演出包的骨骼或图集不同，无法选定统一预览')
    return loaded


def open_scene(assets, key, cache, identifier, scene):
    resource = resource_name(identifier, scene)
    entry = assets.get(resource)
    if entry is None or not entry[0].is_file():
        return dict(resource=resource, error="当前客户端未下载该场景的资源包")
    path, seed = entry
    payload = path.read_bytes()
    external = []
    env = None
    if identifier == 1505 and scene == 'battle':
        env = UnityPy.load(wbtool.decrypt_bytes(payload, key, seed))
        try:
            external = external_1505(assets, key, env)
        except ValueError as error:
            return dict(resource=resource,error=str(error))
        env = external[0][2]
    digest = hashlib.sha256(resource.encode() + (b"\0leader-special-v1\0" if external or identifier in (1105,100000,100001,100002,100003) else b"\0frame-position-v1\0"))
    digest.update(payload)
    for _, raw, _ in external:
        digest.update(hashlib.sha256(raw).digest())
    revision = digest.hexdigest()
    folder = cache / CACHE_VERSION / revision
    manifest = folder / "preview.json"
    if manifest.is_file():
        cached = json.loads(manifest.read_bytes())
        if all((folder / name).is_file() for layer in cached["layers"] for name in layer["files"]):
            if "bundleHash" not in cached:
                cached["bundleHash"] = hashlib.sha256(payload).hexdigest()
                write_cache(manifest, json.dumps(cached, ensure_ascii=False).encode())
            return cached

    if env is None:
        env = UnityPy.load(wbtool.decrypt_bytes(payload, key, seed))
    texts = {}
    textures = []
    for obj in env.objects:
        if obj.type.name == "TextAsset":
            item = obj.read()
            texts.setdefault(item.m_Name, []).append((obj.path_id, item.m_Script.encode("utf8", "surrogateescape")))
        if obj.type.name == "Texture2D":
            textures.append((obj, obj.read()))
    materials = material_textures(env)
    stem = resource.rsplit("/", 1)[-1]
    result = dict(resource=resource, revision=revision, bundleHash=hashlib.sha256(payload).hexdigest(),
                  layers=[], backgroundError=None)
    try:
        result["layers"].append(preview_layer(stem, "主体", 0, texts, textures, materials, folder, revision))
    except (ValueError, KeyError) as error:
        return dict(resource=resource, error=str(error))
    if any(p['width']!=p.get('actualWidth',p['width']) or p['height']!=p.get('actualHeight',p['height']) or p['format']!=25 for p in result['layers'][0]['pages']):
        pages = [f"{p['name']}：图集 {p['width']}×{p['height']}，实际纹理 "
                 f"{p['actualWidth']}×{p['actualHeight']}，编码 {p['format']}"
                 for p in result['layers'][0]['pages']]
        result['editError']='当前仅支持预览，逐部件贴图写回需要同尺寸 BC7。'+'；'.join(pages)
    if external:
        result['externalResources']=[name for name, _, _ in external]
        result['editError']='1505 对战读取已核对的外部演出包。对战主体仅供预览，外部演出包写回尚未验证。'
    background = stem + ("_beijing" if identifier == 100000 else "_bg")
    if scene == "battle" and any(f"{background}.{ext}" in texts for ext in ("skel", "atlas")):
        try:
            result["layers"].append(preview_layer(background, "背景", 1, texts, textures, materials, folder, revision))
        except (ValueError, KeyError) as error:
            result["backgroundError"] = str(error)
    write_cache(manifest, json.dumps(result, ensure_ascii=False).encode())
    return result


def preview_folder(cache, revision):
    if not re.fullmatch("[0-9a-f]{64}", revision):
        raise ValueError("无效主战者预览编号")
    return cache / CACHE_VERSION / revision


def preview_file(cache, revision, filename):
    folder = preview_folder(cache, revision)
    info = json.loads((folder / "preview.json").read_bytes())
    if not any(filename in layer["files"] for layer in info["layers"]):
        raise ValueError("无效主战者预览文件")
    return (folder / filename).read_bytes(), MIME[filename.rsplit(".", 1)[1]]

def portrait_name(identifier):
    return f'UI/ClassChar/utx_pict_leader_{identifier}_00'


def import_custom(cache, target, server, directory):
    """Snapshot only explicitly declared local Spine resources."""
    import shutil
    from PIL import Image
    from uuid import uuid4
    root = Path(directory).resolve(strict=True)
    temporary = cache / ('custom-import-' + uuid4().hex)
    temporary.mkdir(parents=True)
    result = dict(custom=True, targetId=int(target), server=server, scenes={}, notes=[])
    digest = hashlib.sha256(f'custom-v1:{server}:{target}'.encode())
    total = 0
    try:
        for mode in SCENES:
            folder = root / mode
            if not folder.exists():continue
            if not folder.resolve().is_relative_to(root):raise ValueError('场景目录超出作品文件夹')
            children = list(folder.iterdir())
            names = [p.name.casefold() for p in children]
            if len(names) != len(set(names)):raise ValueError('文件名存在大小写冲突')
            skeletons = [p for p in children if p.name.endswith(('.skel', '.skel.bytes'))]
            atlases = [p for p in children if p.name.endswith(('.atlas', '.atlas.txt'))]
            if len(skeletons)!=1 or len(atlases)!=1:raise ValueError(f'{mode} 需要唯一的一组同名 .skel/.skel.bytes 和 .atlas/.atlas.txt')
            stem=lambda p:p.name.removesuffix('.bytes').removesuffix('.txt').rsplit('.',1)[0]
            if stem(skeletons[0])!=stem(atlases[0]):raise ValueError(f'{mode} 骨骼和图集必须同名')
            def read(path):
                nonlocal total
                resolved=path.resolve(strict=True)
                if not resolved.is_relative_to(folder.resolve()) or not resolved.is_file():raise ValueError('引用超出作品场景目录')
                if resolved.stat().st_size>256_000_000:raise ValueError('单个资源超过 256 MB')
                raw=resolved.read_bytes();total+=len(raw)
                if total>512_000_000:raise ValueError('作品资源总量超过 512 MB')
                digest.update(mode.encode()+b'\0'+str(path.relative_to(folder)).encode()+b'\0'+raw)
                return raw
            skel=read(skeletons[0]);text=read(atlases[0]).decode('utf-8-sig')
            if len(skel)<10:raise ValueError('骨骼文件过短')
            length=skel[8]
            if not 2<=length<=64 or not skel[9:9+length-1].decode('ascii').startswith('4.2.'):
                raise ValueError('需要 Spine 4.2 二进制骨骼')
            pages=atlas_pages(text);metadata=[];rewrites={};files=[mode+'.skel',mode+'.atlas']
            page_names=set()
            for i,page in enumerate(pages):
                name=page['name'];relative=Path(name)
                if ('\\' in name or ':' in name or relative.is_absolute() or '..' in relative.parts or relative.suffix.lower()!='.png'):raise ValueError(f'无效图集页面引用 {name}')
                if name.casefold() in page_names:raise ValueError('页面名称重复或大小写冲突')
                page_names.add(name.casefold())
                raw=read(folder/relative)
                with Image.open(io.BytesIO(raw)) as image:
                    if image.format!='PNG':raise ValueError(f'{name} 不是 PNG')
                    width,height=map(int,page['attributes']['size'].split(','))
                    if not 0<width<=16384 or not 0<height<=16384 or image.size!=(width,height):raise ValueError(f'{name} 尺寸与图集声明不符')
                    image.verify()
                filename=f'{mode}-{i}.png';write_cache(temporary/filename,raw);files.append(filename);rewrites[name]=filename
                metadata.append(dict(name=name,width=width,height=height,pma=page['attributes'].get('pma')=='true',materials=[dict(name='custom',property='_MainTex')],format='PNG'))
            write_cache(temporary/(mode+'.skel'),skel)
            # Rewritten after the complete snapshot digest is known.
            result['scenes'][mode]=dict(text=text,rewrites=rewrites,layer=dict(label='自制主体',skeleton=mode+'.skel',atlas=mode+'.atlas',files=files,pages=metadata))
        if not result['scenes']:raise ValueError('没有找到 battle 或 vs 作品目录')
        revision=digest.hexdigest();layers=[]
        for mode,item in result['scenes'].items():
            urls={name:'leader-file?'+urlencode(dict(revision=revision,name=file)) for name,file in item['rewrites'].items()}
            write_cache(temporary/(mode+'.atlas'),'\n'.join(urls.get(line.strip(),line) for line in item['text'].splitlines()).encode())
            layers.append(item['layer'])
            item.clear();item.update(resource=f'custom/{target}/{mode}',revision=revision,layers=[layers[-1]],custom=True)
        manifest=dict(revision=revision,custom=True,targetId=int(target),server=server,layers=layers,scenes=result['scenes'])
        write_cache(temporary/'preview.json',json.dumps(manifest,ensure_ascii=False).encode())
        destination=preview_folder(cache,revision)
        destination.parent.mkdir(parents=True,exist_ok=True)
        if not destination.exists():temporary.replace(destination)
        result.update(revision=revision,name=root.name)
        return result
    except (OSError,KeyError,UnicodeError,ValueError) as error:
        raise ValueError('自制作品导入失败：'+str(error)) from error
    finally:
        if temporary.exists():shutil.rmtree(temporary)


def save_project(data, cache, server, req):
    import shutil
    from uuid import uuid4
    target=int(req['targetId'])
    source=req['source']
    if target<1 or source.get('kind') not in ('custom','installed','subtitles'):raise ValueError('无效项目')
    project=uuid4().hex;root=data/'主战者项目'/project
    record=dict(schema='leader-skin/v1',id=project,name=str(req.get('name','主战者项目'))[:120],server=server,targetId=target,targetVersion=req['targetVersion'],source=source,background='keepTarget',voice='keepTarget' if source['kind']=='custom' else 'syncSource')
    record['subtitles']=req.get('subtitles',{})
    record['subtitleVersion']=req.get('subtitleVersion')
    try:
        if source['kind']=='subtitles':
            record.update(scenes=[],voice='keepTarget')
        elif source['kind']=='custom':
            revision=source['snapshotId'];folder=preview_folder(cache,revision)
            info=json.loads((folder/'preview.json').read_bytes())
            if info.get('targetId')!=target or info.get('server')!=server or not info.get('custom'):raise ValueError('快照不属于当前目标和服务器')
            record['scenes']=list(info['scenes'])
            names=['preview.json',*(name for layer in info['layers'] for name in layer['files'])]
            record['hashes']={name:hashlib.sha256((folder/name).read_bytes()).hexdigest() for name in names}
            root.mkdir(parents=True)
            for name in names:write_cache(root/'snapshot'/name,(folder/name).read_bytes())
        else:
            if int(source['leaderId'])==target:raise ValueError('来源不能是目标自身')
            record['scenes']=[mode for mode in req.get('scenes',[]) if mode in SCENES]
        write_cache(root/'project.json',json.dumps(record,ensure_ascii=False,indent=2).encode())
    except Exception:
        if root.exists():shutil.rmtree(root)
        raise
    return record


def load_project(data, cache, server, project):
    if not re.fullmatch('[a-f0-9]{32}',project):raise ValueError('无效项目编号')
    root=data/'主战者项目'/project;record=json.loads((root/'project.json').read_bytes())
    if record.get('schema')!='leader-skin/v1' or record.get('server')!=server:raise ValueError('项目服务器或格式不符')
    if record['source']['kind']=='custom':
        revision=record['source']['snapshotId'];destination=preview_folder(cache,revision)
        contents={}
        for name,sha in record['hashes'].items():
            if Path(name).name!=name:raise ValueError('无效快照文件')
            raw=(root/'snapshot'/name).read_bytes()
            if hashlib.sha256(raw).hexdigest()!=sha:raise ValueError('项目快照摘要不符，请重新导入')
            contents[name]=raw
        for name,raw in contents.items():write_cache(destination/name,raw)
        info=json.loads(contents['preview.json'])
        record['snapshot']=dict(revision=revision,scenes=info['scenes'],name=record['name'])
    return record


def resource_version(assets, identifier):
    names = [resource_name(identifier, mode) for mode in SCENES]
    if identifier == 1505:
        names.extend(['Battle/Timeline/Excite_1505','Battle/Timeline/Evolve_1505'])
    names.extend([voice_resource_name(identifier), portrait_name(identifier)])
    names.extend(template.format(id=identifier) for _, template in STATIC_SLOTS.values())
    names.append(frame_resource(assets, identifier)[0])
    stamps = []
    for name in names:
        if downloaded(assets, name):
            path, seed = assets[name]
            stat = path.stat()
            stamps.append((name, str(path), seed, stat.st_size, stat.st_mtime_ns))
    return hashlib.sha256(repr(stamps).encode()).hexdigest()


def portrait(assets, key, cache, identifier):
    name = portrait_name(identifier)
    directory = cache / 'leader-portraits' / str(identifier)
    if downloaded(assets, name):
        path, seed = assets[name]
        raw = path.read_bytes()
        target = directory / (hashlib.sha256(raw).hexdigest() + '.png')
        if not target.exists():
            env = UnityPy.load(wbtool.decrypt_bytes(raw, key, seed))
            textures = [obj.read() for obj in env.objects if obj.type.name == 'Texture2D']
            texture = next((t for t in textures if t.m_Name == Path(name).name), textures[0])
            with texture.image as image, io.BytesIO() as output:
                image.thumbnail((320, 220))
                image.save(output, 'PNG')
                write_cache(target, output.getvalue())
        return target.read_bytes()
    static = max(directory.glob('*.png'), key=lambda p: p.stat().st_mtime_ns, default=None)
    if static:
        return static.read_bytes()
    return None
