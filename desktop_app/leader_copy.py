"""Versioned 1223 edits and recoverable commits to an isolated copy."""

import ctypes
from ctypes import wintypes
import hashlib
import json
import os
from pathlib import Path
import re
from tempfile import NamedTemporaryFile
from uuid import uuid4

import leader_assets
import leader_bc7
import leader_parts
from PIL import Image


SCENES = dict(battle='对战', vs='VS')
digest = leader_bc7.digest


def json_bytes(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(',', ':')).encode()


def atomic_write(target, data):
    target.parent.mkdir(parents=True, exist_ok=True)
    with NamedTemporaryFile(dir=target.parent, delete=False) as stream:
        pending = Path(stream.name)
        try:
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())
        except BaseException:
            stream.close()
            pending.unlink(missing_ok=True)
            raise
    try:
        pending.replace(target)
    finally:
        pending.unlink(missing_ok=True)


def hash_file(path):
    if not path.exists():
        return None
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


class LeaderCopy:
    def __init__(self, data, client, server, cache, assets, key):
        self.client = str(client.resolve())
        scope = digest(json_bytes([server, os.path.normcase(self.client)]))[:24]
        self.root = data / '主战者副本' / '1223' / scope
        if self.root.resolve().is_relative_to(client.resolve()):
            raise ValueError('副本目录必须位于客户端目录之外')
        self.server = server
        self.cache = cache
        self.assets = assets
        self.key = key
        self.state_path = self.root / 'state.json'
        self.journal = self.root / '提交记录.json'

    def blob(self, sha):
        if not re.fullmatch('[a-f0-9]{64}', sha):
            raise ValueError('副本文件摘要无效')
        return self.root / '对象' / sha

    def put(self, data):
        sha = digest(data)
        target = self.blob(sha)
        if not target.exists():
            atomic_write(target, data)
        elif hash_file(target) != sha:
            raise ValueError('副本备份摘要不一致')
        return sha

    def read(self, sha):
        raw = self.blob(sha).read_bytes()
        if digest(raw) != sha:
            raise ValueError('副本备份摘要不一致')
        return raw

    def target(self, scene):
        return self.root / '副本' / (SCENES[scene] + '.bundle')

    def state(self):
        return json.loads(self.state_path.read_bytes()) if self.state_path.exists() else {}

    def use_blob(self, target, expected, updated):
        if hash_file(target) != expected:
            raise ValueError(f'副本文件已经变化：{target.name}')
        if updated is None:
            target.unlink(missing_ok=True)
        elif updated != expected:
            atomic_write(target, self.read(updated))
            if hash_file(target) != updated:
                raise ValueError(f'副本写入后摘要不匹配：{target.name}')

    @staticmethod
    def file_hash(state, scene):
        return state.get(scene, {}).get('current')

    def recover(self):
        if not self.journal.exists():
            return False
        record = json.loads(self.journal.read_bytes())
        old, new, scenes = record['before'], record['after'], record['scenes']
        current = self.state()
        if current not in (old, new):
            raise ValueError('副本状态记录已变化，无法自动恢复')
        for scene in scenes:
            actual = hash_file(self.target(scene))
            allowed = (self.file_hash(new, scene),) if current == new else (
                self.file_hash(old, scene), self.file_hash(new, scene))
            if actual not in allowed:
                raise ValueError(f'{SCENES[scene]}副本内容已被外部修改，无法自动恢复')
        if current == old:
            for scene in reversed(scenes):
                actual = hash_file(self.target(scene))
                self.use_blob(self.target(scene), actual, self.file_hash(old, scene))
        self.journal.unlink()
        return True

    def commit(self, old, new, scenes, *, restoring=False):
        if old == new:
            return
        if self.state() != old or self.journal.exists():
            raise ValueError('副本状态已变化，请重新检查')
        for scene in scenes:
            if hash_file(self.target(scene)) != self.file_hash(old, scene):
                raise ValueError(f'{SCENES[scene]}副本内容已变化')
        atomic_write(self.journal, json_bytes(dict(before=old, after=new, scenes=scenes)))
        try:
            for scene in scenes:
                self.use_blob(self.target(scene), self.file_hash(old, scene), self.file_hash(new, scene))
            atomic_write(self.state_path, json_bytes(new))
        except Exception:
            self.recover()
            raise
        self.journal.unlink()

    def live(self, scene):
        name = leader_assets.resource_name(1223, scene)
        if name not in self.assets or not self.assets[name][0].is_file():
            raise ValueError(f'{SCENES[scene]}的客户端资源缺失')
        return self.assets[name]

    def validate(self, scene, base):
        if hash_file(self.live(scene)[0]) != base:
            raise ValueError(f'{SCENES[scene]}的客户端资源已更新或改动，请重新读取')

    def validate_restore(self, scene, entry):
        self.validate(scene, entry['base'])

    def preview(self, scene, current):
        name = leader_assets.resource_name(1223, scene)
        _, seed = self.live(scene)
        return leader_assets.open_scene({name: (self.blob(current), seed)}, self.key, self.cache, 1223, scene)

    def status(self):
        recovered = self.recover()
        values = {}
        for scene, entry in self.state().items():
            source = self.assets.get(leader_assets.resource_name(1223, scene))
            valid = source is not None and hash_file(source[0]) == entry['base']
            if valid and hash_file(self.target(scene)) == entry['current']:
                values[scene] = dict(**entry, path=str(self.target(scene)),
                                     preview=self.preview(scene, entry['current']))
            else:
                values[scene] = dict(**entry, path=str(self.target(scene)), stale=True)
        return dict(root=str(self.root), scenes=values, recovered=recovered)

    def prepare(self, drafts):
        self.recover()
        if not isinstance(drafts, dict) or not drafts or drafts.keys() - SCENES.keys():
            raise ValueError('请选择要检查的场景草稿')
        previous = self.state()
        next_state = previous.copy()
        previews = {}
        for scene, draft in drafts.items():
            revision, token = draft['revision'], draft['token']
            if not re.fullmatch('[a-f0-9]{32}', token):
                raise ValueError('草稿编号无效')
            folder, manifest = leader_parts.part_manifest(self.cache, scene, revision)
            _, layer, _, base = leader_parts.source_data(self.cache, revision, scene)
            if manifest['server'] != self.server or manifest['bundleHash'] != base:
                raise ValueError('草稿的客户端版本已变化')
            source, seed = self.live(scene)
            if scene in previous:
                old = previous[scene]
                if old['base'] != base or hash_file(self.target(scene)) != old['current']:
                    raise ValueError(f'{SCENES[scene]}副本或源版本已变化')
                payload = self.read(base)
                edits = json.loads(self.read(old['changes']))
            else:
                payload = source.read_bytes()
                edits = {}
            if digest(payload) != base:
                raise ValueError('候选包源版本已变化')
            self.validate(scene, base)
            staged = json.loads((folder / 'drafts' / token / 'changes.json').read_bytes())
            edits.update(staged)
            prepared = []
            for part in manifest['parts']:
                if part['file'] not in edits:
                    continue
                mask_path = folder / 'masks' / part['file']
                with Image.open(mask_path) as mask:
                    if leader_parts.pixels_digest(mask) != part['maskHash']:
                        raise ValueError(f'{part["names"][0]} 蒙版摘要变化')
                image = leader_parts.canonical_png(edits[part['file']], part['canvas'])
                if leader_parts.outside_pixels(folder, part, image).any():
                    raise ValueError(f'{part["names"][0]} 有越界像素')
                prepared.append((part, *leader_parts.stage_part(folder, part, image)))
            if not prepared or len(prepared) != len(edits):
                raise ValueError('草稿部件与原图集不一致')
            candidate, blocks = leader_bc7.rebuild(payload, self.key, seed, layer, folder,
                                                   manifest['parts'], prepared)
            self.put(payload)
            entry = previous.get(scene, {}).copy()
            entry.update(base=base, current=self.put(candidate), changes=self.put(json_bytes(edits)))
            next_state[scene] = entry
            preview = self.preview(scene, entry['current'])
            if preview.get('error'):
                raise ValueError(preview['error'])
            previews[scene] = dict(preview=preview, blocks=blocks, current=entry['current'])
        token = uuid4().hex
        atomic_write(self.root / '候选' / (token + '.json'),
                     json_bytes(dict(before=previous, after=next_state, scenes=list(drafts))))
        return dict(token=token, scenes=previews)

    def apply(self, token):
        self.recover()
        if not isinstance(token, str) or not re.fullmatch('[a-f0-9]{32}', token):
            raise ValueError('候选编号无效')
        plan = json.loads((self.root / '候选' / (token + '.json')).read_bytes())
        for scene in plan['scenes']:
            self.validate(scene, plan['after'][scene]['base'])
        already_written = self.state() == plan['after'] and all(
            hash_file(self.target(scene)) == self.file_hash(plan['after'], scene) for scene in plan['scenes'])
        if already_written:
            return self.status()
        self.commit(plan['before'], plan['after'], plan['scenes'])
        return self.status()

    def restore(self, scenes):
        self.recover()
        if (not isinstance(scenes, list) or not scenes or len(set(scenes)) != len(scenes)
                or any(scene not in SCENES for scene in scenes)):
            raise ValueError('请选择要还原的场景')
        previous = self.state()
        new = previous.copy()
        for scene in scenes:
            if scene not in previous:
                raise ValueError(f'{SCENES[scene]}没有可还原的副本')
            old = previous[scene]
            self.validate_restore(scene, old)
            new[scene] = dict(old, current=old['base'], changes=self.put(b'{}'))
        self.commit(previous, new, scenes, restoring=True)
        return self.status()


def index_stamp(client):
    meta = (client / 'meta').stat()
    return meta.st_size, meta.st_mtime_ns, meta.st_ino


def require_game_closed(client):
    data_folder = client.parent
    executable = data_folder.name.removesuffix('_Data') + '.exe'
    if not data_folder.name.endswith('_Data') or not (data_folder.parent / executable).is_file():
        raise ValueError('未能识别游戏 EXE，请在设置里重新选择游戏安装目录')
    class ProcessEntry(ctypes.Structure):
        _fields_ = [('size', wintypes.DWORD), ('usage', wintypes.DWORD),
                    ('pid', wintypes.DWORD), ('heap', ctypes.c_size_t), ('module', wintypes.DWORD),
                    ('threads', wintypes.DWORD), ('parent', wintypes.DWORD), ('priority', wintypes.LONG),
                    ('flags', wintypes.DWORD), ('name', wintypes.WCHAR * 260)]

    kernel = ctypes.WinDLL('kernel32', use_last_error=True)
    snapshot = kernel.CreateToolhelp32Snapshot
    snapshot.argtypes = [wintypes.DWORD, wintypes.DWORD]
    snapshot.restype = wintypes.HANDLE
    close = kernel.CloseHandle
    close.argtypes = [wintypes.HANDLE]
    first, next_process = kernel.Process32FirstW, kernel.Process32NextW
    for call in (first, next_process):
        call.argtypes = [wintypes.HANDLE, ctypes.POINTER(ProcessEntry)]
        call.restype = wintypes.BOOL
    handle = snapshot(2, 0)  # TH32CS_SNAPPROCESS
    if handle == ctypes.c_void_p(-1).value:
        raise ctypes.WinError(ctypes.get_last_error())
    try:
        entry = ProcessEntry()
        entry.size = ctypes.sizeof(entry)
        found = first(handle, ctypes.byref(entry))
        while found:
            if entry.name.casefold() == executable.casefold():
                raise ValueError('请完全退出游戏，再应用、还原或恢复上次中断的修改')
            found = next_process(handle, ctypes.byref(entry))
        if ctypes.get_last_error() != 18:  # ERROR_NO_MORE_FILES
            raise ctypes.WinError(ctypes.get_last_error())
    finally:
        close(handle)


class LeaderGame(LeaderCopy):
    """Use the same verified candidates and journal for installed 1223 resources."""

    def __init__(self, data, client, server, cache, assets, key, stamp):
        super().__init__(data, client, server, cache, assets, key)
        self.root = data / '主战者备份' / '1223' / self.root.name
        self.state_path = self.root / 'state.json'
        self.journal = self.root / '提交记录.json'
        self.stamp = stamp

    def check_index(self):
        if index_stamp(Path(self.client)) != self.stamp:
            raise ValueError('游戏资源索引已更新，请在设置中重新读取游戏后再应用')

    def target(self, scene):
        entry = self.state().get(scene)
        target = Path(self.client) / entry['resource'][0] if entry else self.live(scene)[0]
        if target.resolve() != target or not target.is_relative_to(Path(self.client) / 'dat'):
            raise ValueError('主战者资源位置不在当前客户端 dat 目录内')
        return target

    def identity(self, scene):
        path, seed = self.live(scene)
        return [str(path.relative_to(self.client)), seed]

    def validate(self, scene, base):
        self.check_index()
        current = self.state().get(scene, {})
        if (current.get('base') != base or current.get('resource') != self.identity(scene)
                or hash_file(self.target(scene)) != current.get('current')):
            raise ValueError(f'{SCENES[scene]}的游戏文件已变化，请检查游戏更新或其他修改')

    def recover(self):
        if self.journal.exists():
            require_game_closed(Path(self.client))
        return super().recover()

    def validate_restore(self, scene, entry):
        if hash_file(self.target(scene)) != entry['current']:
            raise ValueError(f'{SCENES[scene]}原写入文件已被修改或删除，已保留备份')

    def commit(self, old, new, scenes, *, restoring=False):
        if not restoring:
            self.check_index()
        require_game_closed(Path(self.client))
        super().commit(old, new, scenes, restoring=restoring)

    def prepare(self, drafts):
        self.recover()
        self.check_index()
        if not isinstance(drafts, dict) or not drafts or drafts.keys() - SCENES.keys():
            raise ValueError('请选择要检查的场景草稿')
        old = self.state()
        initialized = old.copy()
        for scene, draft in drafts.items():
            if scene not in old:
                _, _, _, base = leader_parts.source_data(self.cache, draft['revision'], scene)
                payload = self.target(scene).read_bytes()
                if digest(payload) != base:
                    raise ValueError(f'{SCENES[scene]}的游戏文件已变化，请重新打开场景')
                self.put(payload)
                initialized[scene] = dict(base=base, current=base, changes=self.put(b'{}'),
                                          resource=self.identity(scene))
        if initialized != old:
            atomic_write(self.state_path, json_bytes(initialized))
        return super().prepare(drafts)

    def status(self):
        recovered = self.recover()
        scenes = {}
        for scene, entry in self.state().items():
            result = scenes[scene] = dict(entry, restoreAllowed=False)
            try:
                self.validate_restore(scene, entry)
                result.update(path=str(self.target(scene)), restoreAllowed=True)
                self.validate(scene, entry['base'])
                current = entry['current']
                if current != entry['base']:
                    result['preview'] = self.preview(scene, current)
            except (OSError, ValueError) as error:
                result.update(stale=True, reason=str(error))
        return dict(root=str(self.root), scenes=scenes, recovered=recovered)

    def original_assets(self, scene):
        entry = self.state().get(scene)
        name = leader_assets.resource_name(1223, scene)
        source = self.assets.get(name)
        if entry and source and source[0].is_file() and entry['resource'] == self.identity(scene):
            _, seed = self.live(scene)
            return {name: (self.blob(entry['base']), seed)}
        return self.assets
