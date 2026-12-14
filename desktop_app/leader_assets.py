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


def resource_name(identifier, scene):
    return f"Prefabs/LeaderSkin/{SCENES[scene]}_{identifier}"


def catalog(assets):
    if not assets:
        return []
    master = assets["Master/mastermemory.bytes"][0].read_bytes()
    labels = dict(game_data.table(master, "MasterTextLabel"))
    entries = []
    for identifier in sorted({int(row[0]) for row in game_data.table(master, "LeaderSkinMaster")}):
        available = {}
        for scene in SCENES:
            entry = assets.get(resource_name(identifier, scene))
            available[scene] = bool(entry and entry[0].is_file())
        entries.append(dict(id=identifier, name=labels.get(f"LSPT_N{identifier}", str(identifier)),
                            available=available))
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
    details = dict(name=page["name"], width=width, height=height,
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


def open_scene(assets, key, cache, identifier, scene):
    resource = resource_name(identifier, scene)
    entry = assets.get(resource)
    if entry is None or not entry[0].is_file():
        return dict(resource=resource, error="当前客户端未下载该场景的资源包")
    path, seed = entry
    payload = path.read_bytes()
    digest = hashlib.sha256(resource.encode() + b"\0")
    digest.update(payload)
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
    background = stem + "_bg"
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
