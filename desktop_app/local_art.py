"""Local game artwork, cached by the manifest's content hash."""
from pathlib import Path
import hashlib
import threading
import uuid

from PIL import Image, ImageDraw
import UnityPy
import wbtool

_lock = threading.Lock()
HERO = "Prefabs/LeaderSkin/class_1223"


def image_file(cache, assets, key, filename, bundle):
    path, seed = assets[bundle]
    folder = cache / ("covers-v3" if filename in ("tile0.webp", "tile1.webp") else "art-v1") / path.name
    if bundle == HERO:
        version = path.stat()
        stamp = f'{version.st_size}:{version.st_mtime_ns}:{version.st_ino}'
        folder /= hashlib.sha256(stamp.encode()).hexdigest()[:20]
    result = folder / filename
    with _lock:
        if result.is_file():
            return result
        folder.mkdir(parents=True, exist_ok=True)
        env = UnityPy.load(wbtool.decrypt_bytes(path.read_bytes(), key, seed))
        if bundle == HERO:
            outputs = {}
            for obj in env.objects:
                if obj.type.name not in ("TextAsset", "Texture2D"):
                    continue
                item = obj.read()
                if item.m_Name == "class_1223" and obj.type.name == "Texture2D":
                    outputs["hero.png"] = item.image
                elif item.m_Name in ("class_1223.skel", "class_1223.atlas"):
                    raw = item.m_Script.encode("utf8", "surrogateescape")
                    if item.m_Name.endswith(".atlas"):
                        outputs["hero.atlas"] = raw.replace(b"class_1223.png", b"hero.png")
                    else:
                        outputs[item.m_Name] = raw
            if len(outputs) != 3:
                raise ValueError("游戏立绘资源不完整")
        else:
            image = next(o.read().image for o in env.objects if o.type.name == "Texture2D").convert("RGBA")
            if filename == "tile0.webp":
                image = image.resize((848, 1024), Image.Resampling.LANCZOS)
            outputs = {filename: image}
            if filename.startswith("mask_"):
                alpha = image.getchannel("A").point(lambda x: 255 if x > 8 else 0)
                ImageDraw.floodfill(alpha, (alpha.width//2, alpha.height//2), 128)
                mask = Image.new("RGBA", image.size, "white")
                mask.putalpha(alpha.point(lambda x: 255 if x == 128 else 0))
                outputs[filename] = mask
        for name, value in outputs.items():
            target = folder / name
            temp = folder / (uuid.uuid4().hex + target.suffix)
            try:
                if isinstance(value, bytes):
                    temp.write_bytes(value)
                else:
                    value.save(temp)
                temp.replace(target)
            finally:
                temp.unlink(missing_ok=True)
        return result
