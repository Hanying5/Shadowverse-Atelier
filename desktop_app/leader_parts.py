"""Extract and stage leader PNG parts without modifying the client."""

import base64
import hashlib
import io
import json
import re
import uuid
from urllib.parse import parse_qs, urlencode, urlsplit
from zipfile import ZipFile

import cv2
import numpy as np
from PIL import Image

from leader_assets import SCENES, atlas_pages, preview_folder, resource_name, write_cache


SCHEMA = 1
WORK = "leader-t1-v1"
ROTATE = {90: Image.Transpose.ROTATE_90, 180: Image.Transpose.ROTATE_180,
          270: Image.Transpose.ROTATE_270}


def editable_identifier(resource, scene):
    if scene in SCENES:
        match = re.fullmatch(r"Prefabs/LeaderSkin/\w+_([1-9][0-9]*)", resource)
        if match and resource == resource_name(int(match[1]), scene):
            return int(match[1])
    raise ValueError("此主战者或场景尚未开放贴图编辑")


def source_data(cache, revision, scene):
    folder = preview_folder(cache, revision)
    info = json.loads((folder / "preview.json").read_bytes())
    if info.get("externalResources"):
        raise ValueError("1505 外部演出包仅支持预览，无法导入或写入部件")
    editable_identifier(info["resource"], scene)
    layer = info["layers"][0]
    atlas = (folder / layer["atlas"]).read_text("utf8")
    return folder, layer, atlas, info.get("bundleHash")


def integers(value):
    return tuple(map(int, value.split(",")))


def page_parts(atlas):
    for page_number, page in enumerate(atlas_pages(atlas)):
        for name, attrs in page["details"].items():
            if "bounds" in attrs:
                x, y, width, height = integers(attrs["bounds"])
            else:
                x, y = integers(attrs["xy"])
                width, height = integers(attrs["size"])
            if "offsets" in attrs:
                left, bottom, original_width, original_height = integers(attrs["offsets"])
            else:
                left, bottom = integers(attrs.get("offset", "0,0"))
                original_width, original_height = integers(attrs.get("orig", f"{width},{height}"))
            rotation = {"true": "90", "false": "0"}.get(attrs.get("rotate"), attrs.get("rotate", "0"))
            degrees = int(rotation) % 360
            if degrees not in (0, 90, 180, 270):
                raise ValueError(f"{name} 的图集旋转不受支持")
            packed_width, packed_height = (height, width) if degrees in (90, 270) else (width, height)
            top = original_height - bottom - height
            if left < 0 or top < 0 or width <= 0 or height <= 0 or original_width > 8192 or original_height > 8192:
                raise ValueError(f"{name} 的图尺寸无效")
            if left + width > original_width or top + height > original_height:
                raise ValueError(f"{name} 超出原画布")
            yield name, dict(page=page_number, rect=(x, y, packed_width, packed_height),
                             canvas=(original_width, original_height), offset=(left, top), degrees=degrees,
                             trim=(width, height)), page["name"]


def pixels_digest(image):
    return hashlib.sha256(image.tobytes()).hexdigest()


def png_bytes(image):
    with io.BytesIO() as stream:
        image.save(stream, format="PNG")
        return stream.getvalue()


def rotate(image, degrees):
    return image.transpose(ROTATE[degrees]) if degrees else image


def alpha_convert(image, pma, to_straight):
    pixels = np.array(image.convert("RGBA"))
    alpha = pixels[:, :, 3:4].astype(np.uint16)
    rgb = pixels[:, :, :3].astype(np.uint16)
    if pma and to_straight:
        rgb = np.minimum(255, (rgb * 255 + alpha // 2) // np.maximum(alpha, 1))
    elif pma:
        rgb = (rgb * alpha + 127) // 255
    pixels[:, :, :3] = np.where(alpha, rgb, 0)
    return Image.fromarray(pixels)


def rasterize(rect, triangles):
    x, y, width, height = rect
    result = np.zeros((height, width), dtype=bool)
    for triangle in triangles:
        (ax, ay), (bx, by), (cx, cy) = triangle.reshape(3, 2) - (x, y)
        left, top = max(0, int(np.floor(min(ax, bx, cx)))), max(0, int(np.floor(min(ay, by, cy))))
        right, bottom = min(width, int(np.ceil(max(ax, bx, cx)))), min(height, int(np.ceil(max(ay, by, cy))))
        area = (bx-ax)*(cy-ay) - (by-ay)*(cx-ax)
        if left >= right or top >= bottom or abs(area) < 1e-9:
            continue
        xx = np.arange(left, right)[None, :] + .5
        yy = np.arange(top, bottom)[:, None] + .5
        ab = (bx-ax)*(yy-ay) - (by-ay)*(xx-ax)
        bc = (cx-bx)*(yy-by) - (cy-by)*(xx-bx)
        ca = (ax-cx)*(yy-cy) - (ay-cy)*(xx-cx)
        if area > 0:
            mask = (ab >= -1e-7) & (bc >= -1e-7) & (ca >= -1e-7)
        else:
            mask = (ab <= 1e-7) & (bc <= 1e-7) & (ca <= 1e-7)
        result[top:bottom, left:right] |= mask
    return result


def part_image(page, part, mask):
    x, y, width, height = part["rect"]
    rgba = alpha_convert(page.crop((x, y, x+width, y+height)), part["pma"], True)
    packed = Image.new("RGBA", rgba.size)
    packed.paste(rgba, mask=mask)
    canvas = Image.new("RGBA", part["canvas"])
    canvas.paste(rotate(packed, (-part["degrees"]) % 360), part["offset"])
    return canvas


def directory(cache, revision):
    return preview_folder(cache, revision).parent.parent / WORK / revision


def part_manifest(cache, scene, revision):
    source_data(cache, revision, scene)
    folder = directory(cache, revision)
    manifest = folder / "manifest.json"
    if not manifest.is_file():
        raise ValueError("请先生成这个场景的部件")
    return folder, json.loads(manifest.read_bytes())


def part_png(cache, scene, revision, name):
    folder, manifest = part_manifest(cache, scene, revision)
    if not any(part["file"] == name for part in manifest["parts"]):
        raise ValueError("部件不存在")
    return (folder / "parts" / name).read_bytes()


def prepare(cache, scene, revision, geometry, server):
    source, layer, atlas, bundle_hash = source_data(cache, revision, scene)
    folder = directory(cache, revision)
    if (folder / "manifest.json").is_file():
        return part_manifest(cache, scene, revision)[1]
    expected = list(page_parts(atlas))
    names = [name for name, _, _ in expected]
    if not isinstance(geometry, dict) or set(names) != set(geometry):
        raise ValueError("骨骼部件覆盖范围与原图集不一致")
    grouped = {}
    for name, part, page_url in expected:
        page = layer["pages"][part["page"]]
        key = (part["page"], part["rect"])
        x, y, width, height = part["rect"]
        if x < 0 or y < 0 or x+width > page["width"] or y+height > page["height"]:
            raise ValueError(f"{name} 超出图集")
        if key not in grouped:
            short_name = re.sub(r"[^a-zA-Z0-9_-]+", "_", name).strip("_")[:36] or "part"
            part.update(names=[], pageFile=parse_qs(urlsplit(page_url).query)["name"][0],
                        file=f"{len(grouped)+1:03d}-{short_name}.png", pma=page["pma"])
            grouped[key] = (part, np.zeros((height, width), dtype=bool))
        group, mask = grouped[key]
        if any(group[k] != part[k] for k in ("canvas", "offset", "degrees", "trim")):
            raise ValueError(f"{name} 共用图块的画布变换不一致")
        coords = np.asarray(geometry[name], dtype=np.float64)
        if coords.ndim != 1 or not coords.size or coords.size % 6 or coords.size > 600_000:
            raise ValueError(f"{name} 缺少有效网格")
        if not np.isfinite(coords).all() or np.max(np.abs(coords)) > 32768:
            raise ValueError(f"{name} 的网格坐标无效")
        mask |= rasterize(part["rect"], coords.reshape(-1, 6))
        group["names"].append(name)

    parts = []
    for page_number, page in enumerate(layer["pages"]):
        page_groups = [(part, mask) for part, mask in grouped.values() if part["page"] == page_number]
        if not page_groups:
            continue
        with Image.open(source / page_groups[0][0]["pageFile"]) as texture:
            ownership = np.zeros((page["height"], page["width"]), dtype=bool)
            for part, mask in page_groups:
                x, y, width, height = part["rect"]
                claimed = ownership[y:y+height, x:x+width]
                if not mask.any() or np.any(claimed & mask):
                    raise ValueError(f"{part['names'][0]} 的蒙版为空或与其他部件交叠")
                claimed |= mask
                packed_mask = Image.fromarray(mask)
                image = part_image(texture, part, packed_mask)
                part.update(maskHash=pixels_digest(packed_mask), pixelsHash=pixels_digest(image))
                write_cache(folder / "masks" / part["file"], png_bytes(packed_mask))
                write_cache(folder / "parts" / part["file"], png_bytes(image))
                parts.append(part)
    identifier = editable_identifier(json.loads((source / "preview.json").read_bytes())["resource"], scene)
    manifest = dict(version=SCHEMA, leader=identifier, scene=scene, revision=revision, server=server,
                    bundleHash=bundle_hash, parts=parts,
                    skeletonHash=hashlib.sha256((source / layer["skeleton"]).read_bytes()).hexdigest(),
                    atlasHash=layer.get("atlasHash", hashlib.sha256(atlas.encode()).hexdigest()))
    write_cache(folder / "manifest.json", json.dumps(manifest, ensure_ascii=False).encode())
    return manifest


def export_zip(cache, revisions, selected=None):
    output = io.BytesIO()
    selections = {}
    with ZipFile(output, "w") as archive:
        for scene, revision in revisions.items():
            folder, manifest = part_manifest(cache, scene, revision)
            parts = manifest["parts"]
            if selected is not None:
                parts = [part for part in parts if part["file"] == selected]
                if len(parts) != 1:
                    raise ValueError("部件不存在")
            for part in parts:
                archive.write(folder / "parts" / part["file"], f"{scene}/parts/{part['file']}")
            selections[scene] = dict(manifest, parts=parts)
        if not selections:
            raise ValueError("请选择需要导出的场景")
        identifiers = {manifest["leader"] for manifest in selections.values()}
        if len(identifiers) != 1:
            raise ValueError("请选择同一主战者的场景")
        archive.writestr("manifest.json", json.dumps(dict(version=SCHEMA, leader=identifiers.pop(), scenes=selections),
                                                    ensure_ascii=False, indent=2))
    return output.getvalue()


def read_png(encoded, size, scale_to_fit=False):
    raw = base64.b64decode(encoded, validate=True)
    with Image.open(io.BytesIO(raw), formats=["PNG"]) as image:
        if image.is_animated or (image.size != tuple(size) and not scale_to_fit):
            raise ValueError(f"须使用 {size[0]} × {size[1]} 的单帧 PNG")
        return alpha_convert(image, False, True)


def canonical_png(encoded, size):
    return read_png(encoded, size)


def fit_canvas(image, size):
    width, height = size
    scale = min(width / image.width, height / image.height)
    resized = image.resize((max(1, round(image.width * scale)), max(1, round(image.height * scale))),
                           Image.Resampling.LANCZOS)
    canvas = Image.new("RGBA", (width, height))
    canvas.paste(resized, ((width - resized.width) // 2, (height - resized.height) // 2))
    return alpha_convert(canvas, False, True)


def remove_black_background(image):
    pixels = np.asarray(image)
    alpha = pixels[:, :, 3]
    dark = (alpha == 255) & np.all(pixels[:, :, :3] <= 20, axis=2)
    edges = np.concatenate((dark[0], dark[-1], dark[1:-1, 0], dark[1:-1, -1]))
    corners = dark[np.ix_([0, -1], [0, -1])]
    if corners.sum() < 2 or edges.sum() * 2 < edges.size or not np.any((alpha > 0) & ~dark):
        return image, 0

    # The padded border joins all edge seeds while enclosed foreground stays intact.
    flood = np.pad(dark.astype(np.uint8), 1, constant_values=1)
    cv2.floodFill(flood, None, (0, 0), 2, flags=4)
    background = flood[1:-1, 1:-1] == 2
    cleaned = pixels.copy()
    cleaned[background] = 0
    return Image.fromarray(cleaned), int(background.sum())


def canvas_mask(folder, part):
    with Image.open(folder / "masks" / part["file"]) as mask:
        canvas = Image.new("1", part["canvas"])
        canvas.paste(rotate(mask, (-part["degrees"]) % 360), tuple(part["offset"]))
        return np.asarray(canvas)


def outside_pixels(folder, part, image):
    return (np.asarray(image.getchannel("A")) != 0) & ~canvas_mask(folder, part)


def highlight_bounds(image, outside):
    preview = np.array(image)
    preview[:, :, 3] //= 2
    preview[outside] = (255, 36, 70, 255)
    return base64.b64encode(png_bytes(Image.fromarray(preview))).decode("ascii")


def stage_part(folder, part, incoming):
    original_path = folder / "parts" / part["file"]
    with Image.open(original_path) as original, Image.open(folder / "masks" / part["file"]) as mask:
        x, y = part["offset"]
        width, height = part["trim"]
        box = (x, y, x+width, y+height)
        difference = np.any(np.asarray(incoming) != np.asarray(original), axis=2)
        changed = rotate(Image.fromarray(difference).crop(box), part["degrees"])
        changed = Image.fromarray(np.asarray(changed) & np.asarray(mask))
        packed = rotate(alpha_convert(incoming.crop(box), part["pma"], False), part["degrees"])
        return packed, changed


def inspect_import(folder, part, path, incoming, earlier, batch, resolution):
    identical = pixels_digest(incoming) == part["pixelsHash"]
    if batch and earlier:
        current = canonical_png(earlier, part["canvas"])
        if identical or resolution.get("conflict") == "keep":
            return current, identical, True, None, None
        if pixels_digest(current) == pixels_digest(incoming):
            return current, True, True, None, None
        if resolution.get("conflict") != "use":
            return None, False, False, None, dict(kind="conflict", path=path, names=part["names"])
    if identical:
        return None, True, False, None, None
    outside = outside_pixels(folder, part, incoming)
    if not outside.any():
        return incoming, False, False, None, None
    if not resolution.get("crop"):
        return None, False, False, None, dict(kind="bounds", path=path, names=part["names"],
                                              count=int(outside.sum()), image=highlight_bounds(incoming, outside))
    clipped = np.array(incoming)
    clipped[outside] = (0, 0, 0, 0)
    incoming = Image.fromarray(clipped)
    return incoming, False, False, base64.b64encode(png_bytes(incoming)).decode("ascii"), None


def stage(cache, revisions, files, manifest, previous=None, resolutions=None, remove=(),
          remove_black=False, scale_to_fit=False):
    if manifest is not None and manifest.get("version") != SCHEMA:
        raise ValueError("所选目录的清单版本或主战者不匹配")
    previous = previous or {}
    resolutions = resolutions or {}
    remove = set(remove)
    scenes = {}
    unknown = set(files)
    issues = []
    kept = []
    normalized = {}
    draft_sources = {}
    unchanged = 0
    cleaned = 0
    scaled = 0
    identifiers = set()
    for scene, revision in revisions.items():
        folder, current = part_manifest(cache, scene, revision)
        identifiers.add(current["leader"])
        if len(identifiers) > 1:
            raise ValueError("请选择同一主战者的场景")
        exported_parts = None
        if manifest is not None:
            if manifest.get("leader") != current["leader"]:
                raise ValueError("所选目录的主战者不匹配")
            saved = manifest.get("scenes", {}).get(scene)
            if not saved or any(saved.get(key) != current.get(key) for key in
                                ("server", "skeletonHash", "atlasHash")):
                raise ValueError("导出时的服务器、骨骼或图集与当前场景不符，请重新导出")
            if saved.get("bundleHash") != current.get("bundleHash"):
                exported_parts = {part["file"]: part for part in saved["parts"]}
        modified = []
        for part in current["parts"]:
            path = f"{scene}/parts/{part['file']}"
            try:
                if path in files:
                    if exported_parts is not None and part["file"] not in exported_parts:
                        continue
                    unknown.remove(path)
                    uploaded = read_png(files[path], part["canvas"], scale_to_fit)
                    if exported_parts is not None:
                        exported = exported_parts[part["file"]]
                        if any(exported.get(key) != part[key] for key in ("canvas", "maskHash")):
                            raise ValueError("部件画布或蒙版与导出时不同，请重新导出此部件")
                        if pixels_digest(uploaded) == exported["pixelsHash"]:
                            unchanged += 1
                            if path not in previous or path in remove:
                                continue
                            uploaded = canonical_png(previous[path], part["canvas"])
                    resized = uploaded.size != tuple(part["canvas"])
                    removed = 0
                    if remove_black and (resized or pixels_digest(uploaded) != part["pixelsHash"]):
                        uploaded, removed = remove_black_background(uploaded)
                    if resized:
                        uploaded = fit_canvas(uploaded, part["canvas"])
                    incoming, identical, preserved, replacement, issue = inspect_import(
                        folder, part, path, uploaded, previous.get(path), manifest is not None,
                        resolutions.get(path, {}))
                    if issue:
                        issues.append(issue)
                        continue
                    if identical:
                        unchanged += 1
                    if preserved:
                        kept.append(path)
                    else:
                        cleaned += bool(removed)
                        scaled += resized
                        if (removed or resized) and replacement is None and incoming is not None:
                            replacement = base64.b64encode(png_bytes(incoming)).decode("ascii")
                    if replacement is not None:
                        normalized[path] = replacement
                elif path in previous and path not in remove:
                    incoming = canonical_png(previous[path], part["canvas"])
                else:
                    continue
                if incoming is not None and pixels_digest(incoming) != part["pixelsHash"]:
                    modified.append((part, *stage_part(folder, part, incoming)))
                    draft_sources[path] = normalized.get(path) or (previous[path] if path in kept
                                                                  else files.get(path) or previous[path])
            except (OSError, ValueError) as error:
                issues.append(dict(kind="invalid", path=path, names=part["names"], message=str(error)))
        scenes[scene] = (revision, modified)
    if issues:
        return dict(issues=issues, drafts={}, unchanged=unchanged, unknown=sorted(unknown))
    drafts = {}
    for scene, (revision, modified) in scenes.items():
        if modified:
            draft = render_draft(cache, scene, revision, modified)
            source_pngs = {part["file"]: draft_sources[f"{scene}/parts/{part['file']}"]
                           for part, _, _ in modified}
            write_cache(directory(cache, revision) / "drafts" / draft / "changes.json",
                        json.dumps(source_pngs).encode())
            drafts[scene] = dict(token=draft, names=[part["names"] for part, _, _ in modified],
                                 files=[part["file"] for part, _, _ in modified])
    return dict(drafts=drafts, unchanged=unchanged, unknown=sorted(unknown),
                kept=kept, normalized=normalized, cleaned=cleaned, scaled=scaled, issues=[])


def render_draft(cache, scene, revision, modified):
    source, layer, atlas, _ = source_data(cache, revision, scene)
    draft = uuid.uuid4().hex
    folder = directory(cache, revision) / "drafts" / draft
    replacements = {}
    for page in {part["pageFile"] for part, _, _ in modified}:
        with Image.open(source / page) as original:
            output = original.convert("RGBA")
        for part, pixels, mask in modified:
            if part["pageFile"] == page:
                output.paste(pixels, tuple(part["rect"][:2]), mask)
        write_cache(folder / page, png_bytes(output))
        replacements[page] = "leader-draft?" + urlencode(dict(revision=revision, draft=draft, name=page))
    updated = []
    for line in atlas.splitlines():
        name = parse_qs(urlsplit(line).query).get("name", [""])[0] if line.startswith("leader-file?") else ""
        updated.append(replacements.get(name, line))
    write_cache(folder / layer["atlas"], "\n".join(updated).encode())
    return draft


def draft_file(cache, revision, draft, name):
    if not re.fullmatch("[a-f0-9]{32}", draft) or not re.fullmatch(r"0(?:-\d+\.png|\.atlas)", name):
        raise ValueError("无效预览文件")
    return (directory(cache, revision) / "drafts" / draft / name).read_bytes()
