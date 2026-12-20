"""Versioned leader edits and recoverable game file commits."""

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
    def __init__(self, data, client, server, cache, assets, key, identifier=1223):
        if not isinstance(identifier, int) or identifier < 1:
            raise ValueError("无效主战者编号")
        self.identifier = identifier
        self.client = str(client.resolve())
        scope = digest(json_bytes([server, os.path.normcase(self.client)]))[:24]
        self.root = data / '主战者副本' / str(identifier) / scope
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
            raise ValueError(f'资源文件已经变化：{target.name}')
        if updated is None:
            target.unlink(missing_ok=True)
        elif updated != expected:
            atomic_write(target, self.read(updated))
            if hash_file(target) != updated:
                raise ValueError(f'资源写入后摘要不匹配：{target.name}')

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
            raise ValueError('备份状态记录已变化，无法自动恢复')
        for scene in scenes:
            actual = hash_file(self.target(scene))
            allowed = (self.file_hash(new, scene),) if current == new else (
                self.file_hash(old, scene), self.file_hash(new, scene))
            if actual not in allowed:
                raise ValueError(f'{SCENES[scene]}资源内容已被外部修改，无法自动恢复')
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
            raise ValueError('备份状态已变化，请重新检查')
        for scene in scenes:
            if hash_file(self.target(scene)) != self.file_hash(old, scene):
                raise ValueError(f'{SCENES[scene]}资源内容已变化')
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
        name = leader_assets.resource_name(self.identifier, scene)
        if name not in self.assets or not self.assets[name][0].is_file():
            raise ValueError(f'{SCENES[scene]}的客户端资源缺失')
        return self.assets[name]

    def validate(self, scene, base):
        if hash_file(self.live(scene)[0]) != base:
            raise ValueError(f'{SCENES[scene]}的客户端资源已更新或改动，请重新读取')

    def validate_restore(self, scene, entry):
        self.validate(scene, entry['base'])

    def preview(self, scene, current):
        name = leader_assets.resource_name(self.identifier, scene)
        _, seed = self.live(scene)
        return leader_assets.open_scene({name: (self.blob(current), seed)}, self.key, self.cache, self.identifier, scene)

    def status(self):
        recovered = self.recover()
        values = {}
        for scene, entry in self.state().items():
            source = self.assets.get(leader_assets.resource_name(self.identifier, scene))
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
            _, layer, _, draft_hash = leader_parts.source_data(self.cache, revision, scene)
            if manifest['leader'] != self.identifier or manifest['server'] != self.server or manifest['bundleHash'] != draft_hash:
                raise ValueError('贴图草稿与当前主战者或服务器不符')
            source, seed = self.live(scene)
            old = previous.get(scene)
            base = old['base'] if old else draft_hash
            staged = json.loads((folder / 'drafts' / token / 'changes.json').read_bytes())
            if old:
                if hash_file(self.target(scene)) != old['current']:
                    raise ValueError(f'{SCENES[scene]}游戏文件与最后一次写入不一致，请重新读取客户端')
                if draft_hash == old['current']:
                    edits = staged
                elif draft_hash == base and not old.get('skin'):
                    edits = {**json.loads(self.read(old['changes'])), **staged}
                else:
                    raise ValueError(f'{SCENES[scene]}草稿对应旧图集，请重新打开主战者')
                payload = self.read(draft_hash)
            else:
                payload = source.read_bytes()
                edits = staged
            if digest(payload) != draft_hash:
                raise ValueError('贴图草稿对应的备份内容不一致')
            self.validate(scene, base)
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
            if old and draft_hash != old['current'] and old.get('position') is not None:
                import UnityPy,wbtool
                env=UnityPy.load(wbtool.decrypt_bytes(candidate,self.key,seed))
                obj,tree=leader_assets.position_node(env)
                tree['m_LocalPosition']['x'],tree['m_LocalPosition']['y']=old['position']
                obj.save_typetree(tree)
                candidate=wbtool.decrypt_bytes(env.file.save(packer='lz4'),self.key,seed)
            self.put(payload)
            entry = dict(old or {})
            accumulated = {}
            if not entry.get('skin'):
                accumulated = {**(json.loads(self.read(old['changes'])) if old else {}), **staged}
            entry.update(base=base, current=self.put(candidate), changes=self.put(json_bytes(accumulated)))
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
            new[scene].pop('position',None)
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
    """Use the same verified candidates and journal for installed leader resources."""

    def __init__(self, data, client, server, cache, assets, key, stamp, identifier=1223):
        super().__init__(data, client, server, cache, assets, key, identifier)
        self.root = data / '主战者备份' / str(identifier) / self.root.name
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
            _, manifest = leader_parts.part_manifest(self.cache, scene, draft['revision'])
            if manifest['leader'] != self.identifier:
                raise ValueError('草稿属于另一位主战者')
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
        name = leader_assets.resource_name(self.identifier, scene)
        source = self.assets.get(name)
        if entry and source and source[0].is_file() and entry['resource'] == self.identity(scene):
            _, seed = self.live(scene)
            return {name: (self.blob(entry['base']), seed)}
        return self.assets


def japanese_event_name(event, identifier):
    match = re.fullmatch(r'(?:(1_JP)/)?(dx_btl_'+str(identifier)+r'_[a-z0-9_]+)', event, re.I)
    if not match:
        return None
    prefix, name = match.groups()
    if name.lower().endswith('_jpn'):
        return name[:-4]
    if (prefix or identifier in (1005,100000,100001,100002,100003,100012)) and not name.lower().endswith('_eng'):
        return name
    return None


class LeaderVoiceGame(LeaderGame):
    """Installed Japanese battle voice with its own backup and journal."""

    def __init__(self, data, client, server, cache, assets, key, stamp, identifier=1223):
        super().__init__(data, client, server, cache, assets, key, stamp, identifier)
        self.root = self.root / '日语语音'
        self.state_path = self.root / 'state.json'
        self.journal = self.root / '提交记录.json'

    def live(self, scene):
        name = leader_assets.voice_resource_name(self.identifier)
        entry = self.assets.get(name)
        if entry is None or not entry[0].is_file():
            raise ValueError(f'本机缺少 {self.identifier} 日语战斗语音包')
        return entry

    def load(self, revision=None):
        self.recover()
        self.check_index()
        state = self.state()
        entry = state.get('battle')
        checked_identity = self.identity('battle')
        if entry and entry['resource'] != checked_identity:
            raise ValueError('游戏语音包位置已变化，已保留原备份')
        active = self.target('battle').read_bytes()
        current = digest(active)
        if entry and entry['current'] != current:
            raise ValueError('游戏语音包已变化，已保留原备份')
        base = entry['base'] if entry else current
        original = self.read(base) if entry else active
        version = digest(json_bytes([str(self.root), checked_identity, base, current]))
        if revision is not None and version != revision:
            raise ValueError('游戏语音已变化，请重新打开预览')
        return state, original, active, version

    def write(self, state, original, candidate):
        if 'battle' not in state:
            require_game_closed(Path(self.client))
            self.check_index()
            base = self.put(original)
            if hash_file(self.target('battle')) != base:
                raise ValueError('写入前游戏语音包已变化，请重新打开预览')
            state = {'battle': dict(base=base, current=base, resource=self.identity('battle'))}
            atomic_write(self.state_path, json_bytes(state))
        updated = {'battle': dict(state['battle'], current=self.put(candidate))}
        self.commit(state, updated, ['battle'])

    def list_events(self, events):
        from banks import event_media_keys, media_slots
        _, original, current, revision = self.load()
        names = {}
        for event in events:
            name = japanese_event_name(event,self.identifier)
            if name:
                names[event] = 'Play_' + name
        before, after = media_slots(original), media_slots(current)
        if not before:
            raise ValueError('本机日语语音包没有可编辑的音频媒体')
        try:
            mapped = event_media_keys(original, names.values())
        except ValueError:
            mapped = {}
        events = {
            event: dict(key=key, changed=before[key] != after[key])
            for event, name in names.items() if (key := mapped.get(name)) is not None
        }
        linked = {entry['key'] for entry in events.values()}
        unlinked = {':'.join(str(part) for part in key if part is not None):
                    dict(key=key, changed=payload != after[key])
                    for key, payload in before.items() if key not in linked}
        return dict(revision=revision, path=str(self.target('battle')), events=events, unlinked=unlinked)

    @staticmethod
    def decode(raw):
        from tempfile import TemporaryDirectory
        import subprocess
        with TemporaryDirectory(prefix='craft-leader-voice-') as folder:
            source, target = Path(folder) / 'voice.wem', Path(folder) / 'voice.wav'
            source.write_bytes(raw)
            command = Path(__file__).resolve().parent / 'audio' / 'vgmstream-cli.exe'
            result = subprocess.run([str(command), '-o', str(target), str(source)],
                                    capture_output=True, timeout=30, creationflags=0x08000000)
            if result.returncode or not target.is_file():
                raise ValueError('语音解码失败')
            return target.read_bytes()

    def operation(self, mode, req):
        from banks import media_slots, replace_media_keys
        state, original, current, _ = self.load(req['revision'])
        if mode == 'restore-all':
            if current != original:
                self.write(state, original, original)
            return {}
        key = tuple(req['key'])
        baseline, active = media_slots(original), media_slots(current)
        if key not in baseline or key not in active:
            raise ValueError('找不到语音媒体')
        if mode == 'original':
            return self.decode(baseline[key])
        if mode == 'current':
            return self.decode(active[key])
        if mode == 'encode':
            import base64
            from audio_encoder import convert
            raw = convert(base64.b64decode(req['wav'], validate=True), baseline[key])
            return dict(draft=self.put(json_bytes(dict(
                revision=req["revision"], key=key, template=digest(baseline[key]), media=self.put(raw)
            ))))
        if mode == 'restore':
            replacement = baseline[key]
        else:
            draft = json.loads(self.read(req['draft']))
            if tuple(draft['key']) != key or draft['template'] != digest(baseline[key]):
                raise ValueError('语音草稿与当前媒体版本不匹配')
            replacement = self.read(draft['media'])
        if mode == 'preview':
            return self.decode(replacement)
        if replacement == active[key]:
            return {}
        candidate = replace_media_keys(current, [(key, replacement)])
        self.decode(media_slots(candidate)[key])
        self.write(state, original, original if media_slots(candidate) == baseline else candidate)
        return {}

class LeaderStaticGame(LeaderGame):
    """Static UI pictures share the image/voice transaction and baseline lifetime."""

    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        self.root = self.root / '静态图片'
        self.state_path = self.root / 'state.json'
        self.journal = self.root / '提交记录.json'

    def live(self, scene):
        name = leader_assets.STATIC_SLOTS[scene][1].format(id=self.identifier)
        if not leader_assets.downloaded(self.assets, name):
            raise ValueError('本机缺少静态图片：' + name)
        return self.assets[name]

    def validate(self, scene, base):
        self.check_index()
        entry = self.state().get(scene, {})
        if entry.get('base') != base or entry.get('resource') != self.identity(scene) or hash_file(self.target(scene)) != entry.get('current'):
            raise ValueError('静态图片已变化，请重新读取：' + scene)

    def validate_restore(self, scene, entry):
        if hash_file(self.target(scene)) != entry['current']:
            raise ValueError('静态图片被外部修改，已保留备份：' + scene)


class LeaderFrameGame(LeaderStaticGame):
    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        # One common-frame baseline per client, shared by every leader.
        self.root = args[0] / '主战者框备份' / self.root.parent.name
        self.state_path = self.root / 'state.json'
        self.journal = self.root / '提交记录.json'

    def live(self, slot):
        if slot != 'common' and not re.fullmatch(r'[1-9][0-9]*',slot):raise ValueError('无效框体槽位')
        name = 'Atlas/BattleNormalMap' if slot == 'common' else f'UI/LeaderSkinFrame/utx_base_btl_leader_{slot}'
        if not leader_assets.downloaded(self.assets,name):raise ValueError('本机缺少框体资源')
        return self.assets[name]


def frame_store(game):
    return LeaderFrameGame(game.root.parents[2],Path(game.client),game.server,game.cache,
                           game.assets,game.key,game.stamp,game.identifier)


def frame_status(game):
    store = frame_store(game)
    _,common = leader_assets.frame_resource(game.assets,game.identifier)
    slot = 'common' if common else str(game.identifier)
    entry = store.state().get(slot)
    result = dict(common=common,slot=slot,restoreAllowed=False)
    if entry:
        result.update(entry)
        try:store.validate_restore(slot,entry);result['restoreAllowed']=True
        except ValueError as error:result.update(stale=True,reason=str(error))
    return result


def require_frame_idle(game):
    for journal in (game.root.parents[2]/'主战者备份').glob('*/'+game.root.name+'/联合提交.json'):
        if 'frame' in json.loads(journal.read_bytes()):
            raise ValueError('有未恢复的框体提交，请重新打开工坊恢复后重试')


def frame_source_png(game, source):
    if source < 0:raise ValueError('无效来源框体')
    store=frame_store(game)
    name,common=leader_assets.frame_resource(game.assets,source)
    if source and common:raise ValueError('来源没有专属框，请选择公共框')
    slot='common' if common else str(source)
    entry=store.state().get(slot)
    assets=game.assets
    if entry:
        store.validate(slot,entry['base'])
        _,seed=store.live(slot)
        assets={name:(store.blob(entry['base']),seed)}
    return leader_assets.frame_png(assets,game.key,game.cache,source)


def frame_stage(game, req):
    import io,base64,etcpak,UnityPy,wbtool
    from UnityPy.streams import EndianBinaryReader
    game.check_index();require_frame_idle(game);store = frame_store(game)
    name,common = leader_assets.frame_resource(game.assets,game.identifier)
    slot = 'common' if common else str(game.identifier)
    path,seed = store.live(slot);payload=path.read_bytes();current=store.put(payload)
    state=store.state()
    if slot in state:
        store.validate(slot,state[slot]['base'])
    else:
        state[slot]=dict(base=current,current=current,resource=store.identity(slot))
        atomic_write(store.state_path,json_bytes(state))
    if 'png' in req:
        raw=base64.b64decode(req['png'],validate=True)
        if len(raw)>8_000_000:raise ValueError('框体 PNG 超过 8 MB')
    else:
        raw=frame_source_png(game,int(req['sourceId']))
    env=UnityPy.load(wbtool.decrypt_bytes(payload,game.key,seed))
    obj,(x,y,width,height)=leader_assets.frame_layout(env,common);texture=obj.read()
    if int(texture.m_TextureFormat)!=25 or texture.m_MipCount!=1:raise ValueError('框体写回仅支持单级 BC7')
    if min(x,y)<0 or min(width,height)<=0 or x+width>texture.m_Width or y+height>texture.m_Height:raise ValueError('框体区域超出纹理')
    with Image.open(io.BytesIO(raw)) as source_image:
        if source_image.format!='PNG' or source_image.size!=(width,height):raise ValueError(f'框体需要 {width}×{height} 的 PNG')
        image=source_image.convert('RGBA')
    encoded=etcpak.compress_bc7(image.transpose(Image.Transpose.FLIP_TOP_BOTTOM).tobytes(),width,height,None)
    if len(encoded)!=width*height:raise ValueError('框体压缩长度不符')
    before=leader_bc7.object_digests(env)
    streams={n:f.bytes for n,f in env.file.files.items() if isinstance(f,EndianBinaryReader)}
    ref=texture.m_StreamData
    if ref and ref.path:
        stream_name=leader_bc7.stream_name(env.file,ref.path);original=streams[stream_name]
        if ref.offset<0 or ref.offset+ref.size>len(original) or ref.size!=texture.m_Width*texture.m_Height:raise ValueError('框体纹理流异常')
        changed=bytearray(original);stride=texture.m_Width//4*16;row_size=width//4*16
        spans=[]
        for row in range(height//4):
            start=ref.offset+(y//4+row)*stride+x//4*16
            changed[start:start+row_size]=encoded[row*row_size:(row+1)*row_size];spans.append((start,start+row_size))
        reader=EndianBinaryReader(bytes(changed));reader.flags=env.file.files[stream_name].flags;env.file.files[stream_name]=reader
    else:
        if common or (width,height)!=(texture.m_Width,texture.m_Height):raise ValueError('框体流布局不支持')
        texture.image_data=encoded;texture.save();stream_name=None
    candidate=wbtool.decrypt_bytes(env.file.save(packer='lz4'),game.key,seed)
    checked=UnityPy.load(wbtool.decrypt_bytes(candidate,game.key,seed));after=leader_bc7.object_digests(checked)
    allowed=set() if stream_name else {(obj.assets_file.name,obj.path_id)}
    if before.keys()!=after.keys() or any(before[k]!=after[k] for k in before if k not in allowed):raise ValueError('框体回读发现无关对象变化')
    for n,data in streams.items():
        expected=bytes(changed) if n==stream_name else data
        if checked.file.files[n].bytes!=expected:raise ValueError('框体回读纹理流不符')
    sha=store.put(candidate)
    preview=leader_assets.frame_png({name:(store.blob(sha),seed)},game.key,game.cache,game.identifier)
    token=uuid4().hex;updated=dict(state[slot],current=sha)
    plan=dict(before=state,after={**state,slot:updated},scenes=[slot])
    record=dict(target=game.identifier,slot=slot,common=common,plan=plan,png=store.put(preview))
    atomic_write(store.root/'候选'/(token+'.json'),json_bytes(record))
    return dict(token=token,common=common,width=width,height=height,scope='所有使用公共框的主战者' if common else '当前主战者',
                url='leader-frame-draft?id='+str(game.identifier)+'&token='+token)


def frame_record(game,token):
    if not re.fullmatch('[a-f0-9]{32}',token):raise ValueError('无效框体候选')
    record=json.loads((frame_store(game).root/'候选'/(token+'.json')).read_bytes())
    if record['target']!=game.identifier:raise ValueError('框体草稿不属于当前主战者')
    return record


def prepare_frame(game,plans,token):
    require_frame_idle(game)
    plans['frame']=frame_record(game,token)['plan']


def joint_stores(game, voice):
    pictures = LeaderStaticGame(game.root.parents[2], Path(game.client), game.server,
                                game.cache, game.assets, game.key, game.stamp, game.identifier)
    return {'image': game, 'voice': voice, 'static': pictures, 'frame': frame_store(game)}


def recover_joint(game, voice):
    journal = game.root / '联合提交.json'
    if not journal.exists():
        return False
    require_game_closed(Path(game.client))
    record = json.loads(journal.read_bytes())
    stores = joint_stores(game, voice)
    changes = []
    for kind, plan in record.items():
        store = stores[kind]
        if store.state() not in (plan['before'], plan['after']):
            raise ValueError('联合提交记录冲突，请检查备份')
        for scene in plan['scenes']:
            path = store.target(scene)
            old = plan['before'][scene]
            actual = hash_file(path)
            if actual not in (old['current'], plan['after'][scene]['current']):
                raise ValueError('联合提交文件已被外部修改，请检查备份')
            changes.append((store, path, actual, old['current']))
    for store, path, actual, prior in reversed(changes):
        store.use_blob(path, actual, prior)
    for kind, plan in record.items():
        atomic_write(stores[kind].state_path, json_bytes(plan['before']))
    journal.unlink()
    return True


def prepare_position(game, plans, request):
    import math
    revision, xy = request['revision'], request['xy']
    if len(xy) != 2 or any(isinstance(v, bool) or not isinstance(v, (int, float)) or not math.isfinite(v) or abs(v)>5 for v in xy):
        raise ValueError('位置须在 -5 到 5 个 Unity 单位内')
    folder = leader_assets.preview_folder(game.cache, revision)
    info = json.loads((folder/'preview.json').read_bytes())
    if info.get('externalResources'):
        raise ValueError('1505 外部演出包的位置写回尚未验证')
    if info['resource'] != leader_assets.resource_name(game.identifier, 'battle'):
        raise ValueError('位置草稿属于另一位主战者')
    scene = 'battle'
    state = game.state()
    live = game.target(scene).read_bytes()
    if scene not in state:
        if digest(live) != info['bundleHash']:raise ValueError('位置资源版本已变化')
        state[scene] = dict(base=game.put(live),current=game.put(live),changes=game.put(b'{}'),resource=game.identity(scene))
        atomic_write(game.state_path,json_bytes(state))
    if info['bundleHash'] not in (state[scene]['base'], state[scene]['current']):
        raise ValueError('位置草稿对应旧预览，请重新打开主战者')
    game.validate(scene,state[scene]['base'])
    plan = plans.setdefault('image',dict(before=state,after=state.copy(),scenes=[]))
    entry = plan['after'].get(scene,state[scene]).copy()
    from UnityPy import load
    import wbtool
    seed=game.live(scene)[1]
    env=load(wbtool.decrypt_bytes(game.read(entry['current']),game.key,seed))
    obj,tree=leader_assets.position_node(env)
    position=tree['m_LocalPosition']
    position['x'],position['y']=xy
    original=leader_bc7.object_digests(env)
    obj.save_typetree(tree)
    candidate=wbtool.decrypt_bytes(env.file.save(packer='lz4'),game.key,seed)
    checked=load(wbtool.decrypt_bytes(candidate,game.key,seed))
    other=leader_bc7.object_digests(checked)
    changed={k for k in original if original[k]!=other.get(k)}
    if changed-{(obj.assets_file.name,obj.path_id)}:raise ValueError('位置回读发现无关对象变化')
    _,back=leader_assets.position_node(checked)
    if any(abs(back['m_LocalPosition'][k]-v)>1e-5 for k,v in zip(('x','y'),xy)):raise ValueError('位置回读失败')
    entry.update(current=game.put(candidate),position=list(xy))
    plan['after'][scene]=entry
    if scene not in plan['scenes']:plan['scenes'].append(scene)


def apply_joint(game, voice, drafts, sounds, position=None, frame=None):
    """All candidates and both sets of backups must exist before the first write."""
    recover_joint(game, voice)
    require_game_closed(Path(game.client))
    game.check_index()
    plans = {}
    if drafts:
        token = game.prepare(drafts)['token']
        plans['image'] = json.loads((game.root / '候选' / (token + '.json')).read_bytes())
    if position:
        prepare_position(game, plans, position)
    if sounds:
        from banks import media_slots, replace_media_keys
        state, original, current, revision = voice.load(sounds['revision'])
        base, active = media_slots(original), media_slots(current)
        edits = {}
        for item in sounds['items']:
            key = tuple(item['key'])
            draft = json.loads(voice.read(item['draft']))
            if (key in edits or key not in active or tuple(draft['key']) != key
                    or draft['template'] != digest(base[key]) or draft.get('revision') != revision):
                raise ValueError('语音草稿重复或版本不符，请重新导入')
            edits[key] = voice.read(draft['media'])
        if edits:
            candidate = replace_media_keys(current, list(edits.items()))
            checked = media_slots(candidate)
            if checked != {**active, **edits}:
                raise ValueError('语音回读与提交清单不符')
            for key in edits:
                voice.decode(checked[key])
            if not state:
                sha = voice.put(original)
                state = {'battle': dict(base=sha, current=sha, resource=voice.identity('battle'))}
                atomic_write(voice.state_path, json_bytes(state))
            updated = {'battle': dict(state['battle'], current=voice.put(candidate))}
            plans['voice'] = dict(before=state, after=updated, scenes=['battle'])
    if frame:prepare_frame(game,plans,frame)
    return commit_plans(game,voice,plans)


def commit_plans(game,voice,plans,restoring=False):
    batch = getattr(game,'subtitle_batch',None)
    if batch and (restoring or batch[1]):
        from master_edits import subtitle_commit
        result=subtitle_commit(batch[0],game,voice,plans,batch[1],restoring)
        if result is not None:return result
    if not plans:
        raise ValueError('没有待应用的改动')
    stores = joint_stores(game, voice)
    require_game_closed(Path(game.client))
    if all(stores[kind].state()==plan['after'] and all(hash_file(stores[kind].target(scene))==plan['after'][scene]['current'] for scene in plan['scenes']) for kind,plan in plans.items()):return dict(applied=list(plans),alreadyApplied=True)
    for kind, plan in plans.items():
        store = stores[kind]
        if store.state() != plan['before'] or store.journal.exists():
            raise ValueError('备份已变化，请重新检查')
        for scene in plan['scenes']:
            if restoring:store.validate_restore(scene,plan['before'][scene])
            else:store.validate(scene, plan['before'][scene]['base'])
            store.read(plan['before'][scene]['current'])
            store.read(plan['after'][scene]['current'])
    journal = game.root / '联合提交.json'
    atomic_write(journal, json_bytes(plans))
    try:
        for kind, plan in plans.items():
            store = stores[kind]
            for scene in plan['scenes']:
                store.use_blob(store.target(scene), plan['before'][scene]['current'],
                               plan['after'][scene]['current'])
        for kind, plan in plans.items():
            atomic_write(stores[kind].state_path, json_bytes(plan['after']))
        journal.unlink()
    except Exception:
        recover_joint(game, voice)
        raise
    return dict(applied=list(plans))


def encode_spine_string(value):
    raw=value.encode('utf8');length=len(raw)+1;prefix=bytearray()
    while length>=128:prefix.append((length&127)|128);length>>=7
    return bytes(prefix)+bytes([length])+raw


def skin_bundle(game, scene, source, events):
    """Preserve target Unity bindings and replace the complete main Spine group."""
    import UnityPy,wbtool
    from UnityPy.streams import EndianBinaryReader
    from urllib.parse import urlsplit,parse_qs
    path,seed=game.live(scene);payload=path.read_bytes()
    env=UnityPy.load(wbtool.decrypt_bytes(payload,game.key,seed))
    before=leader_bc7.object_digests(env)
    target_info=leader_assets.open_scene(game.assets,game.key,game.cache,game.identifier,scene)
    if target_info.get('error'):raise ValueError(target_info['error'])
    if target_info.get('externalResources') or source.get('externalResources'):
        raise ValueError('1505 对战涉及多个外部演出包，整套写回尚未验证')
    target_layer=target_info['layers'][0];layer=source['layers'][0]
    if len(layer['pages'])!=len(target_layer['pages']):raise ValueError('图集页数量不同，扩容尚未适配')
    folder=leader_assets.preview_folder(game.cache,source['revision'])
    atlas=(folder/layer['atlas']).read_text('utf8')
    page_defs=leader_assets.atlas_pages(atlas)
    page_ids={p['id'] for p in target_layer['pages']}
    if len(page_defs)!=len(layer['pages']) or len(page_ids)!=len(target_layer['pages']):
        raise ValueError('图集页的纹理引用不唯一')
    if any(p['id'] in page_ids for bg in target_info['layers'][1:] for p in bg['pages']):
        raise ValueError('主体与背景使用同一纹理，整套替换会影响保留的背景')
    for name, part, _ in leader_parts.page_parts(atlas):
        x,y,width,height=part['rect']
        page=layer['pages'][part['page']]
        if min(x,y)<0 or x+width>page['width'] or y+height>page['height']:
            raise ValueError('图集部件超出页面：'+name)
    skeleton=(folder/layer['skeleton']).read_bytes()
    for event in events:
        match=re.fullmatch(r'((?:[^/]+/)?dx_btl_)\d+(_[a-z0-9_]+)',event,re.I)
        if not match:continue
        updated=match[1]+str(game.identifier)+match[2]
        if updated==event:continue
        old=encode_spine_string(event);new=encode_spine_string(updated)
        if skeleton.count(old)!=1:raise ValueError('语音事件在骨骼中不能唯一定位：'+event)
        skeleton=skeleton.replace(old,new)
        for suffix in ('.mp3','.wav','.ogg','.wem'):
            old_path=encode_spine_string(event+suffix)
            if skeleton.count(old_path)>1:raise ValueError('音频路径存在歧义')
            if old_path in skeleton:skeleton=skeleton.replace(old_path,encode_spine_string(updated+suffix))
    if not source.get('custom') and ('dx_btl_'+str(source['leaderId'])+'_').encode() in skeleton:raise ValueError('仍有来源语音事件未改为目标调用名')
    replacements={};streams={};ranges=[];texture_changes=set();adaptations=[];page_settings={}
    textures={str(o.path_id):o for o in env.objects if o.type.name=='Texture2D'}
    originals={n:f.bytes for n,f in env.file.files.items() if isinstance(f,EndianBinaryReader)}
    for number,(sp,tp) in enumerate(zip(layer['pages'],target_layer['pages'])):
        tex=textures[tp['id']].read();stream=tex.m_StreamData
        if tex.m_TextureFormat!=25 or tex.m_MipCount!=1 or not stream or not stream.path or stream.size!=tex.m_Width*tex.m_Height:
            raise ValueError('目标仅支持单级 BC7 包内纹理')
        name=leader_bc7.stream_name(env.file,stream.path);start,end=stream.offset,stream.offset+stream.size
        if start<0 or end>len(originals[name]):raise ValueError('纹理流范围异常')
        for other in textures.values():
            if str(other.path_id)==tp['id']:continue
            ref=other.read().m_StreamData
            if ref and ref.path and Path(ref.path).name==Path(stream.path).name and ref.offset<end and start<ref.offset+ref.size:raise ValueError('纹理流与其他对象重叠')
        width=(int(sp['width'])+3)//4*4;height=(int(sp['height'])+3)//4*4
        fast=(not source.get('custom') and sp.get('format')==25 and
              sp.get('actualWidth',sp['width'])==width and sp.get('actualHeight',sp['height'])==height and
              (sp['width'],sp['height'])==(width,height) and sp['pma']==tp['pma'])
        if fast:
            source_game=LeaderGame(Path(game.root).parents[2],Path(game.client),game.server,game.cache,game.assets,game.key,game.stamp,int(source['leaderId']))
            source_assets=source_game.original_assets(scene)
            source_path,source_seed=source_assets[leader_assets.resource_name(int(source['leaderId']),scene)]
            donor=UnityPy.load(wbtool.decrypt_bytes(source_path.read_bytes(),game.key,source_seed))
            obj=next(o for o in donor.objects if str(o.path_id)==sp['id'])
            texture=obj.read();ref=texture.m_StreamData
            if texture.m_MipCount!=1 or not ref or not ref.path:
                fast=False
            else:
                raw=donor.file.files[leader_bc7.stream_name(donor.file,ref.path)].bytes[ref.offset:ref.offset+ref.size]
        if not fast:
            import etcpak
            file=parse_qs(urlsplit(page_defs[number]['name']).query)['name'][0]
            with Image.open(folder/file) as image:
                rgba=image.convert('RGBA')
                if rgba.size!=(sp['width'],sp['height']):raise ValueError('来源页面与快照声明不符')
                if sp['pma']!=tp['pma']:
                    rgba=leader_parts.alpha_convert(rgba,bool(sp['pma']),True)
                    rgba=leader_parts.alpha_convert(rgba,bool(tp['pma']),False)
                if rgba.size!=(width,height):
                    padded=Image.new('RGBA',(width,height));padded.paste(rgba,(0,0));rgba=padded
                rgba=rgba.transpose(Image.Transpose.FLIP_TOP_BOTTOM)
                raw=etcpak.compress_bc7(rgba.tobytes(),width,height,None)
        if len(raw)!=width*height:raise ValueError('BC7 编码长度与页面不符')
        dest=streams.setdefault(name,bytearray(originals[name]))
        new_offset=start
        if len(raw)<=stream.size:
            dest[start:start+len(raw)]=raw
        else:
            dest.extend(bytes((-len(dest))%16));new_offset=len(dest);dest.extend(raw)
        tex.m_Width=width;tex.m_Height=height;tex.m_CompleteImageSize=len(raw)
        tex.m_StreamData.offset=new_offset;tex.m_StreamData.size=len(raw);tex.save()
        texture_changes.add((textures[tp['id']].assets_file.name,int(tp['id'])))
        page_settings[page_defs[number]['name']]=(tp['name'],width,height,bool(tp['pma']))
        adaptations.append(dict(page=number+1,sourceSize=[sp['width'],sp['height']],previousTargetSize=[tp['width'],tp['height']],candidateSize=[width,height],sourcePMA=sp['pma'],targetPMA=tp['pma'],encoded=not fast,appended=new_offset!=start))
    lines=[];in_header=False
    for line in atlas.splitlines():
        name=line.strip()
        if name in page_settings:
            target_name,width,height,pma=page_settings[name]
            lines.extend([target_name,f'size: {width},{height}','pma: '+str(pma).lower()]);in_header=True
        elif in_header and ':' in name:
            if name.split(':',1)[0].strip() not in ('size','pma'):lines.append(line)
        else:
            in_header=False;lines.append(line)
    atlas='\n'.join(lines)
    changed=set()
    for obj in env.objects:
        if obj.type.name!='TextAsset':continue
        if str(obj.path_id)==target_layer['skeletonId']:
            text=obj.read();text.m_Script=skeleton.decode('utf8','surrogateescape');text.save();changed.add((obj.assets_file.name,obj.path_id))
        elif str(obj.path_id)==target_layer['atlasId']:
            text=obj.read();text.m_Script=atlas;text.save();changed.add((obj.assets_file.name,obj.path_id))
    if len(changed)!=2:raise ValueError('目标骨骼或图集绑定不完整')
    for name,data in streams.items():
        reader=EndianBinaryReader(bytes(data));reader.flags=env.file.files[name].flags;env.file.files[name]=reader
    candidate=wbtool.decrypt_bytes(env.file.save(packer='lz4'),game.key,seed)
    checked=UnityPy.load(wbtool.decrypt_bytes(candidate,game.key,seed));after=leader_bc7.object_digests(checked)
    if set(before)!=set(after) or any(after[k]!=before[k] for k in before if k not in changed|texture_changes):raise ValueError('回读发现无关 Unity 对象变化')
    for name,raw in originals.items():
        if checked.file.files[name].bytes!=bytes(streams.get(name,raw)):raise ValueError('回读纹理流不符')
    token=game.put(candidate);preview=game.preview(scene,token)
    if preview.get('error'):raise ValueError(preview['error'])
    preview['adaptations']=adaptations
    return token,preview


def static_bundle(store, donor_store, slot):
    """Copy texture payload only; preserve the target's Sprite geometry and IDs."""
    import UnityPy, wbtool
    from UnityPy.streams import EndianBinaryReader
    path, seed = store.live(slot)
    source_path, source_seed = donor_store.live(slot)
    source_entry = donor_store.state().get(slot)
    source_raw = (donor_store.read(source_entry['base']) if source_entry and
                  source_entry['resource'] == donor_store.identity(slot) else source_path.read_bytes())
    env = UnityPy.load(wbtool.decrypt_bytes(path.read_bytes(), store.key, seed))
    donor = UnityPy.load(wbtool.decrypt_bytes(source_raw, store.key, source_seed))
    targets = [o for o in env.objects if o.type.name == 'Texture2D']
    sources = [o for o in donor.objects if o.type.name == 'Texture2D']
    if len(targets) != 1 or len(sources) != 1:
        raise ValueError('静态图片纹理不唯一：' + slot)
    obj = targets[0]; texture = obj.read(); source = sources[0].read()
    fields = ('m_Width', 'm_Height', 'm_TextureFormat', 'm_MipCount', 'm_ColorSpace')
    if any(getattr(texture, f) != getattr(source, f) for f in fields):
        raise ValueError('静态图片尺寸或编码不兼容：' + slot)
    def pixels(bundle, tex):
        ref = tex.m_StreamData
        if ref and ref.path:
            data = bundle.file.files[leader_bc7.stream_name(bundle.file, ref.path)].bytes
            if ref.offset < 0 or ref.offset + ref.size > len(data):
                raise ValueError('静态纹理流越界')
            return data[ref.offset:ref.offset + ref.size]
        return bytes(tex.image_data)
    replacement = pixels(donor, source)
    before = leader_bc7.object_digests(env)
    original_streams = {n:f.bytes for n,f in env.file.files.items() if isinstance(f, EndianBinaryReader)}
    expected_streams = original_streams.copy()
    ref = texture.m_StreamData
    if len(replacement) != len(pixels(env, texture)):
        raise ValueError('静态图片纹理长度不兼容：' + slot)
    if ref and ref.path:
        name = leader_bc7.stream_name(env.file, ref.path)
        data = original_streams[name]
        expected_streams[name] = data[:ref.offset] + replacement + data[ref.offset + ref.size:]
        reader = EndianBinaryReader(expected_streams[name]); reader.flags = env.file.files[name].flags
        env.file.files[name] = reader
    else:
        texture.image_data = replacement; texture.save()
    candidate = wbtool.decrypt_bytes(env.file.save(packer='lz4'), store.key, seed)
    checked = UnityPy.load(wbtool.decrypt_bytes(candidate, store.key, seed))
    after = leader_bc7.object_digests(checked)
    changed = (obj.assets_file.name, obj.path_id)
    if before.keys() != after.keys() or any(before[k] != after[k] for k in before if k != changed):
        raise ValueError('静态图片回读发现无关对象变化：' + slot)
    for name, data in expected_streams.items():
        if checked.file.files[name].bytes != data:raise ValueError('静态图片流回读不符')
    output = next(o.read() for o in checked.objects if o.type.name == 'Texture2D')
    if pixels(checked, output) != replacement:raise ValueError('静态图片回读不符：' + slot)
    return store.put(candidate)


def prepare_static(game, donor, modes):
    store = joint_stores(game, None)['static']
    source = LeaderStaticGame(game.root.parents[2], Path(game.client), game.server,
                             game.cache, game.assets, game.key, game.stamp, donor)
    if source.journal.exists():raise ValueError('来源静态图片有未完成提交')
    state = store.state(); after = state.copy(); scenes = []; report = []
    for slot, (mode, template) in leader_assets.STATIC_SLOTS.items():
        if mode not in modes:continue
        target_name = template.format(id=game.identifier); source_name = template.format(id=donor)
        if not leader_assets.downloaded(game.assets, target_name) or not leader_assets.downloaded(game.assets, source_name):
            report.append(dict(slot=slot, resource=target_name, handling='缺少对应资源，保留目标'))
            continue
        path, _ = store.live(slot); current = store.put(path.read_bytes())
        if slot not in state:
            state[slot] = dict(base=current, current=current, resource=store.identity(slot))
        elif current != state[slot]['current'] or state[slot]['resource'] != store.identity(slot):
            raise ValueError('静态图片已被外部修改：' + slot)
        after[slot] = dict(state[slot], current=static_bundle(store, source, slot))
        scenes.append(slot); report.append(dict(slot=slot, resource=target_name, handling='同步'))
    if not scenes:return None, report
    atomic_write(store.state_path, json_bytes(state))
    return dict(before=state, after=after, scenes=scenes), report


def skin_build(game,voice,req):
    recover_joint(game,voice);game.check_index()
    if req['targetVersion']!=leader_assets.resource_version(game.assets,game.identifier):raise ValueError('目标资源版本已变化')
    source=req['source'];modes=req['scenes']
    if not modes or set(modes)-SCENES.keys():raise ValueError('无效场景')
    installed=source['kind']=='installed'
    if installed:
        donor=int(source['leaderId'])
        if donor==game.identifier or source['version']!=leader_assets.resource_version(game.assets,donor):raise ValueError('来源资源版本已变化')
        data=game.root.parents[2]
        donor_game=LeaderGame(data,Path(game.client),game.server,game.cache,game.assets,game.key,game.stamp,donor)
        infos={mode:leader_assets.open_scene(donor_game.original_assets(mode),game.key,game.cache,donor,mode) for mode in modes}
        for info in infos.values():info['leaderId']=donor
    elif source['kind']=='custom':
        info=json.loads((leader_assets.preview_folder(game.cache,source['snapshotId'])/'preview.json').read_bytes())
        if info.get('targetId')!=game.identifier or info.get('server')!=game.server:raise ValueError('自制作品不属于当前目标')
        infos=info['scenes']
    else:raise ValueError('无效来源')
    state=game.state();previews={};plans={};after=state.copy();scenes=[]
    for mode in modes:
        if mode not in infos or infos[mode].get('error'):raise ValueError('来源场景缺失或损坏')
        path,_=game.live(mode);current=path.read_bytes();sha=game.put(current)
        if mode not in state:
            state[mode]=dict(base=sha,current=sha,changes=game.put(b'{}'),resource=game.identity(mode));after[mode]=state[mode]
        game.check_index()
        if hash_file(path)!=state[mode]['current']:raise ValueError('目标已被外部修改')
        sha,preview=skin_bundle(game,mode,infos[mode],req['events'].get(mode,[]))
        after[mode]=dict(state[mode],current=sha,changes=game.put(b'{}'),skin=source)
        scenes.append(mode);previews[mode]=preview
    atomic_write(game.state_path,json_bytes(state))
    plans['image']=dict(before=state,after=after,scenes=scenes)
    static_report=[]
    if installed:
        static_plan,static_report=prepare_static(game,donor,modes)
        if static_plan:plans['static']=static_plan
    voice_report=[]
    if installed and 'battle' in modes and leader_assets.downloaded(game.assets,leader_assets.voice_resource_name(donor)) and leader_assets.downloaded(game.assets,leader_assets.voice_resource_name(game.identifier)):
        from banks import media_slots,replace_media_keys
        events=req['events'].get('battle',[])
        donor_voice=LeaderVoiceGame(game.root.parents[2],Path(game.client),game.server,game.cache,game.assets,game.key,game.stamp,donor)
        if donor_voice.journal.exists() or (donor_voice.root.parent/'联合提交.json').exists():raise ValueError('来源有未完成提交，不能作为只读来源')
        _,donor_raw,_,_=donor_voice.load()
        own_state,original,active,_=voice.load()
        japanese_events=[e for e in events if japanese_event_name(e,donor)]
        target_events=[re.sub(r'dx_btl_\d+_',f'dx_btl_{game.identifier}_',e,flags=re.I) for e in japanese_events]
        target_info=voice.list_events(target_events);donor_info=donor_voice.list_events(japanese_events)
        source_media=media_slots(donor_raw);edits={}
        for event in dict.fromkeys(japanese_events):
            entry=donor_info['events'].get(event)
            if not entry:voice_report.append(dict(event=event,handling='保留目标，来源事件未映射'));continue
            target_event=re.sub(r'dx_btl_\d+_',f'dx_btl_{game.identifier}_',event)
            dest=target_info['events'].get(target_event)
            if not dest:voice_report.append(dict(event=event,handling='保留目标，未匹配'));continue
            key=tuple(dest['key']);raw=source_media[tuple(entry['key'])]
            if key in edits and edits[key]!=raw:raise ValueError('同一目标媒体对应不同来源音频，存在歧义')
            edits[key]=raw;voice_report.append(dict(event=event,target=target_event,handling='同步',key=list(key)))
        if edits:
            candidate=replace_media_keys(active,list(edits.items()))
            if media_slots(candidate)!={**media_slots(active),**edits}:raise ValueError('配音回读失败')
            if not own_state:
                sha=voice.put(original);own_state={'battle':dict(base=sha,current=sha,resource=voice.identity('battle'))};atomic_write(voice.state_path,json_bytes(own_state))
            plans['voice']=dict(before=own_state,after={'battle':dict(own_state['battle'],current=voice.put(candidate))},scenes=['battle'])
    if installed and 'battle' in modes and not voice_report:voice_report.append(dict(handling='语音包缺失或无可配对事件，保留目标配音'))
    token=uuid4().hex
    sourceHashes={}
    if installed:
        names=[leader_assets.resource_name(donor,mode) for mode in modes]+[leader_assets.voice_resource_name(donor)]
        names.extend(template.format(id=donor) for mode,template in leader_assets.STATIC_SLOTS.values() if mode in modes)
        sourceHashes={name:hash_file(game.assets[name][0]) for name in names if leader_assets.downloaded(game.assets,name)}
    record=dict(plans=plans,source=source,subtitleVersion=req.get('subtitleVersion'),sourceVersion=source.get('version'),sourceHashes=sourceHashes,events=req['events'],previews=previews,voiceReport=voice_report,staticReport=static_report)
    atomic_write(game.root/'整套候选'/(token+'.json'),json_bytes(record))
    return dict(token=token,previews=previews,voiceReport=voice_report,staticReport=static_report)


def skin_record(game,token):
    if not re.fullmatch('[a-f0-9]{32}',token):raise ValueError('无效整套候选编号')
    return json.loads((game.root/'整套候选'/(token+'.json')).read_bytes())


def skin_voice(game,voice,token,mode,req):
    from banks import media_slots
    record=skin_record(game,token)
    plan=record['plans'].get('voice')
    if mode in ('encode','preview','original'):return voice.operation(mode,req)
    if mode=='list':return voice.list_events(req['events'])
    if mode=='current':
        raw=voice.read(plan['after']['battle']['current']) if plan else voice.load()[2]
        return voice.decode(media_slots(raw)[tuple(req['key'])])
    raise ValueError('候选仅支持试听和导入草稿')


def skin_apply(game,voice,req):
    record=skin_record(game,req['token']);plans=record['plans']
    if record['source']['kind']=='installed' and 'battle' in record['events']:
        import master_edits
        pair=master_edits.subtitle_pair(game.subtitle_batch[0],game.identifier,int(record['source']['leaderId']))
        if record.get('subtitleVersion')!=pair['version']:
            raise ValueError('字幕版本冲突，请保留草稿并重新核对来源和目标')
    if any(not leader_assets.downloaded(game.assets,name) or hash_file(game.assets[name][0])!=sha for name,sha in record.get('sourceHashes',{}).items()):raise ValueError('来源内容已变化，请重建候选')
    if record['source']['kind']=='installed' and leader_assets.resource_version(game.assets,int(record['source']['leaderId']))!=record['sourceVersion']:raise ValueError('来源版本已变化，请重建候选')
    for scene,draft in req.get('drafts',{}).items():
        entry=plans['image']['after'].get(scene)
        if not entry:raise ValueError('编辑草稿不属于本次候选')
        folder,manifest=leader_parts.part_manifest(game.cache,scene,draft['revision'])
        if manifest['leader']!=game.identifier or manifest['bundleHash']!=entry['current']:raise ValueError('贴图编辑版本不符')
        _,layer,_,_=leader_parts.source_data(game.cache,draft['revision'],scene)
        token=draft['token']
        if not re.fullmatch('[a-f0-9]{32}',token):raise ValueError('无效贴图草稿')
        edits=json.loads((folder/'drafts'/token/'changes.json').read_bytes());prepared=[]
        for part in manifest['parts']:
            if part['file'] in edits:
                with Image.open(folder/'masks'/part['file']) as mask:
                    if leader_parts.pixels_digest(mask)!=part['maskHash']:raise ValueError('蒙版摘要不符')
                image=leader_parts.canonical_png(edits[part['file']],part['canvas'])
                if leader_parts.outside_pixels(folder,part,image).any():raise ValueError('贴图像素越界')
                prepared.append((part,*leader_parts.stage_part(folder,part,image)))
        if len(prepared)!=len(edits):raise ValueError('部件不符')
        raw=game.read(entry['current']);seed=game.live(scene)[1]
        candidate,_=leader_bc7.rebuild(raw,game.key,seed,layer,folder,manifest['parts'],prepared)
        entry['current']=game.put(candidate);entry['changes']=game.put(json_bytes(edits))
    sounds=req.get('sounds')
    if sounds:
        from banks import media_slots,replace_media_keys
        state,original,current,revision=voice.load(sounds['revision'])
        if 'voice' not in plans:
            if not state:
                sha=voice.put(original);state={'battle':dict(base=sha,current=sha,resource=voice.identity('battle'))};atomic_write(voice.state_path,json_bytes(state))
            plans['voice']=dict(before=state,after={'battle':state['battle'].copy()},scenes=['battle'])
        entry=plans['voice']['after']['battle'];raw=voice.read(entry['current']);edits={}
        for item in sounds['items']:
            draft=json.loads(voice.read(item['draft']));key=tuple(item['key'])
            if draft.get('revision')!=revision or tuple(draft['key'])!=key or draft['template']!=digest(media_slots(original)[key]):raise ValueError('语音草稿版本不符')
            if key in edits:raise ValueError('重复的语音媒体')
            edits[key]=voice.read(draft['media'])
        entry['current']=voice.put(replace_media_keys(raw,list(edits.items())))
    if req.get('frame'):prepare_frame(game,plans,req['frame'])
    return commit_plans(game,voice,plans)


def skin_restore(game,voice):
    recover_joint(game,voice);plans={}
    for kind,store in joint_stores(game,voice).items():
        state=store.state();after=state.copy();scenes=[]
        for scene,entry in state.items():
            if kind=='frame' and scene!=frame_status(game)['slot']:continue
            if entry['current']==entry['base']:continue
            store.validate_restore(scene,entry)
            updated=dict(entry,current=entry['base'])
            if kind=='image':
                updated['changes']=store.put(b'{}');updated.pop('skin',None);updated.pop('position',None)
            after[scene]=updated;scenes.append(scene)
        if scenes:plans[kind]=dict(before=state,after=after,scenes=scenes)
    return commit_plans(game,voice,plans,restoring=True)
