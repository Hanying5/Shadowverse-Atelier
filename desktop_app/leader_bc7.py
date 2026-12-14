"""Build and verify 1223 bundles with localized BC7 edits."""

import hashlib
from pathlib import Path

import cv2
import etcpak
import numpy as np
from PIL import Image
import UnityPy
from UnityPy.streams import EndianBinaryReader

import wbtool


def digest(data):
    return hashlib.sha256(data).hexdigest()


def object_digests(environment):
    return {(obj.assets_file.name, obj.path_id): (obj.type, digest(obj.get_raw_data()))
            for obj in environment.objects}


def stream_name(bundle, reference):
    leaf = reference.replace('\\', '/').rsplit('/', 1)[-1]
    matches = [name for name in bundle.files if name == leaf and name.lower().endswith('.ress')]
    if len(matches) != 1 or not isinstance(bundle.files[matches[0]], EndianBinaryReader):
        raise ValueError(f'找不到可写回的包内纹理流：{leaf}')
    return matches[0]


def patch_page(raw, width, height, folder, parts, edits):
    updates = []
    for part, pixels, mask in edits:
        left, top, _, _ = part['rect']
        y, x = np.nonzero(np.asarray(mask))
        stored_y = height - 1 - (y + top)
        stored_x = x + left
        blocks = (stored_y // 4) * (width // 4) + stored_x // 4
        updates.append((blocks, stored_y % 4, stored_x % 4, np.asarray(pixels)[y, x]))
    dirty = np.unique(np.concatenate([row[0] for row in updates]))
    if not dirty.size:
        return raw, 0
    encoded = np.frombuffer(raw, dtype=np.uint8).reshape(-1, 16)
    original = np.asarray(Image.frombytes('RGBA', (4, 4 * len(dirty)),
                                          encoded[dirty].tobytes(), 'bcn', 7)).reshape(-1, 4, 4, 4)
    target = original.copy()
    for blocks, y, x, colors in updates:
        target[np.searchsorted(dirty, blocks), y, x] = colors
    changed = np.any(target != original, axis=(1, 2, 3))
    target, original, dirty = target[changed], original[changed], dirty[changed]
    if not dirty.size:
        return raw, 0
    compressed = etcpak.compress_bc7(target.tobytes(), 4, 4 * len(dirty), None)
    decoded = np.asarray(Image.frombytes('RGBA', (4, 4 * len(dirty)), compressed,
                                         'bcn', 7)).reshape(-1, 4, 4, 4)
    if not np.any(decoded != original):
        raise ValueError('改动经 BC7 压缩后没有可见的像素变化')

    # Check untouched parts and the one-texel border reached by bilinear filtering.
    block_index, local_y, local_x = np.nonzero(np.any(decoded != original, axis=3))
    atlas_x = (dirty[block_index] % (width // 4)) * 4 + local_x
    atlas_y = height - 1 - ((dirty[block_index] // (width // 4)) * 4 + local_y)
    kernel = np.ones((3, 3), dtype=np.uint8)
    edited = {part['file'] for part, _, _ in edits}
    conflicts = []
    for part in parts:
        if part['file'] in edited:
            continue
        x, y, w, h = part['rect']
        hit = (atlas_x >= x-1) & (atlas_x <= x+w) & (atlas_y >= y-1) & (atlas_y <= y+h)
        if not hit.any():
            continue
        with Image.open(folder / 'masks' / part['file']) as mask:
            padded = np.pad(np.asarray(mask, dtype=np.uint8), 1)
        protected = cv2.dilate(padded, kernel)
        if protected[atlas_y[hit] - y + 1, atlas_x[hit] - x + 1].any():
            conflicts.extend(part['names'])
    if conflicts:
        raise ValueError('BC7 共用块可能影响相邻部件：' + ' / '.join(conflicts[:12]))

    result = encoded.copy()
    result[dirty] = np.frombuffer(compressed, dtype=np.uint8).reshape(-1, 16)
    return result.tobytes(), int(np.any(result[dirty] != encoded[dirty], axis=1).sum())


def rebuild(payload, key, seed, layer, folder, parts, edits):
    environment = UnityPy.load(wbtool.decrypt_bytes(payload, key, seed))
    bundle = environment.file
    original_objects = object_digests(environment)
    textures = {str(obj.path_id): obj for obj in environment.objects if obj.type.name == 'Texture2D'}
    original_streams = {name: file.bytes for name, file in bundle.files.items()
                        if isinstance(file, EndianBinaryReader)}
    changed_streams = {}
    blocks = 0
    for number, page in enumerate(layer['pages']):
        page_edits = [edit for edit in edits if edit[0]['page'] == number]
        if not page_edits:
            continue
        texture = textures[page['id']].read()
        stream = texture.m_StreamData
        width, height = texture.m_Width, texture.m_Height
        if (texture.m_TextureFormat != 25 or texture.m_MipCount != 1 or width % 4 or height % 4
                or not stream or not stream.path or stream.size != width * height
                or (width, height) != (page['width'], page['height'])
                or dict(path=stream.path, offset=stream.offset, size=stream.size) != page['stream']):
            raise ValueError('仅支持与源图集一致的单级 BC7 包内纹理')
        name = stream_name(bundle, stream.path)
        original = original_streams[name]
        start, end = stream.offset, stream.offset + stream.size
        if start < 0 or end > len(original):
            raise ValueError('图集纹理流超出包内范围')
        for other in textures.values():
            if str(other.path_id) == page['id']:
                continue
            ref = other.read().m_StreamData
            if (ref and ref.path and Path(ref.path).name == Path(stream.path).name
                    and ref.offset < end and start < ref.offset + ref.size):
                raise ValueError('图集纹理流与其他 Unity 对象重叠')
        new, count = patch_page(original[start:end], width, height, folder,
                                [part for part in parts if part['page'] == number], page_edits)
        modified = changed_streams.setdefault(name, bytearray(original))
        modified[start:end] = new
        blocks += count

    if not blocks:
        return payload, 0
    for name, data in changed_streams.items():
        reader = EndianBinaryReader(bytes(data))
        reader.flags = bundle.files[name].flags
        bundle.files[name] = reader
    candidate = wbtool.decrypt_bytes(bundle.save(packer='lz4'), key, seed)
    readback = UnityPy.load(wbtool.decrypt_bytes(candidate, key, seed))
    if object_digests(readback) != original_objects or set(readback.file.files) != set(bundle.files):
        raise ValueError('候选包回读时发现 Unity 对象变更')
    for name, original in original_streams.items():
        expected = changed_streams.get(name, original)
        if readback.file.files[name].bytes != expected:
            raise ValueError('候选包回读时发现纹理流不一致')
    return candidate, blocks
