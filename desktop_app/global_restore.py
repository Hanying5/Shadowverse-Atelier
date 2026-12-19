"""Global restore uses the same profile and lock as applied edits."""
import json
import shutil
from pathlib import Path

import leader_assets
import leader_copy as lc
import master_edits as master


def journal_dir(data, client):
    return data / '全局还原' / lc.digest(str(client.resolve()).encode())[:24]


def recover(data, client):
    folder = journal_dir(data, client)
    journal = folder / 'pending.json'
    if not journal.exists():
        return False
    lc.require_game_closed(client)
    items = json.loads(journal.read_bytes())
    pending = []
    for i, (root, relative, before, after) in enumerate(items):
        base = {'dat': client / 'dat', 'data': data}[root].resolve()
        path = (base / relative).resolve()
        if not path.is_relative_to(base) or (root == 'data' and path.parts[len(base.parts)] not in
                ('主战者备份', '主战者框备份', 'master-edits', '背景编辑数据')):
            raise ValueError('全局还原记录路径异常')
        actual = lc.hash_file(path)
        if actual == before:
            continue
        old = folder / str(i)
        if actual != after or (before and lc.hash_file(old) != before):
            raise ValueError(f'全局还原中断后文件或备份已变化，保留现场：{relative}')
        pending.append((path, old if before else None))
    for path, old in reversed(pending):
        if old is None:
            path.unlink()
        else:
            lc.atomic_write(path, old.read_bytes())
    journal.unlink()
    shutil.rmtree(folder, ignore_errors=True)
    return True


def commit(w, tx, progress):
    folder = journal_dir(w.DATA, w.P)
    journal = folder / 'pending.json'
    if journal.exists():
        raise ValueError('存在未完成的全局还原，请重启工坊')
    lc.require_game_closed(w.P)
    folder.mkdir(parents=True, exist_ok=True)
    items = []
    for i, (path, (old, new)) in enumerate(tx.files.items()):
        root, base = ('dat', w.P / 'dat') if path.is_relative_to(w.P / 'dat') else ('data', w.DATA)
        relative = path.resolve().relative_to(base.resolve())
        if root == 'data' and relative.parts[0] not in ('主战者备份', '主战者框备份', 'master-edits', '背景编辑数据'):
            raise ValueError('还原范围异常：' + str(relative))
        before = lc.hash_file(old) if old else None
        if lc.hash_file(path) != before:
            raise ValueError('还原前文件已变化：' + str(relative))
        if old:
            lc.atomic_write(folder / str(i), old.read_bytes())
        items.append([root, str(relative), before, lc.hash_file(new)])
    lc.atomic_write(journal, lc.json_bytes(items))
    try:
        for i, (path, (_, new)) in enumerate(tx.files.items()):
            if lc.hash_file(path) != items[i][2]:
                raise ValueError('还原时文件已变化：' + str(path))
            lc.atomic_write(path, new.read_bytes())
            progress((i + 1) / len(items))
        journal.unlink()
    except Exception:
        recover(w.DATA, w.P)
        raise
    shutil.rmtree(folder, ignore_errors=True)


def leaders(w, tx, lines, errors):
    # Frame state is per client, independent of which character edited it.
    stores = [('公共框及专属框', 'frame', lc.frame_store(w.leader_game()))]
    for directory in sorted((w.DATA / '主战者备份').glob('*')):
        if not directory.name.isdecimal() or not directory.is_dir():
            continue
        identifier = int(directory.name)
        game = w.leader_game(identifier)
        if (game.root / '联合提交.json').exists():
            errors.append(f'{identifier} 联合提交未完成，请重启工坊')
        for kind, store in lc.joint_stores(game, w.leader_voice_game(identifier)).items():
            if kind != 'frame':
                stores.append((str(identifier), kind, store))
    for owner, kind, store in stores:
        try:
            if store.state_path.exists():
                store.check_index()
            if store.journal.exists():
                raise ValueError('存在未完成提交，请重启工坊')
            if not store.state_path.exists() and (store.root / '对象').exists():
                raise ValueError('缺少备份状态清单')
            state = store.state()
            updated = state.copy()
            for slot, entry in state.items():
                if entry['base'] == entry['current']:
                    continue
                try:
                    if store.identity(slot) != entry['resource']:
                        raise ValueError('游戏版本或资源标识已变化')
                    path = store.target(slot)
                    if lc.hash_file(path) != entry['current']:
                        raise ValueError('游戏文件缺失或已被外部修改')
                    if not store.blob(entry['base']).is_file():
                        raise ValueError('缺少首次备份')
                    original = store.read(entry['base'])
                    restored = dict(entry, current=entry['base'])
                    if kind == 'image':
                        label = owner + ' ' + lc.SCENES[slot]
                        if 'position' in entry:
                            label += '、位置'
                        restored.pop('position', None)
                        restored.pop('skin', None)
                        empty = lc.digest(b'{}')
                        if lc.hash_file(store.blob(empty)) != empty:
                            tx.put(store.blob(empty), b'{}')
                        restored['changes'] = empty
                    elif kind == 'voice':
                        label = owner + ' 对战配音'
                    elif kind == 'static':
                        label = owner + ' ' + lc.SCENES[leader_assets.STATIC_SLOTS[slot][0]] + '静态图 ' + slot
                    elif slot == 'common':
                        ids = [str(row['id']) for row in leader_assets.catalog(w.assets)
                               if leader_assets.frame_resource(w.assets, row['id'])[1]]
                        label = '公共框（共用角色：' + '、'.join(ids) + '）'
                    else:
                        label = slot + ' 专属框'
                    if path in tx.files:
                        if tx.current(path) != original:
                            raise ValueError('同一资源的首次备份不一致')
                    else:
                        tx.put(path, original)
                    updated[slot] = restored
                    lines.append(label)
                except (OSError, ValueError, KeyError, TypeError) as exc:
                    errors.append(f'{owner} {kind} {slot}：{exc}')
            if state != updated:
                tx.put(store.state_path, lc.json_bytes(updated))
        except (OSError, ValueError, KeyError, TypeError, AttributeError) as exc:
            errors.append(f'{owner} {kind}：{exc}')


def tracked_master(w, groups, tx, lines, errors):
    # Every owner restores only its own master records.
    kinds = {'cards': {'card-name', 'summon-name', 'field'}, 'homes': {'home-text'}, 'leaders': {'leader-text'}}
    selected = set().union(*(kinds.get(group, set()) for group in groups))
    if not selected:
        return set()
    state = master.read(w)
    entries = {k: e for k, e in state['entries'].items() if e['kind'] in selected}
    if not entries:
        return set()
    owners = {e['owner'] for e in entries.values()}
    baseline = master.baseline(w)
    if not baseline or not baseline.stem.endswith(master.digest(baseline.read_bytes())[:20]):
        errors.append('、'.join(sorted(owners)) + ' 主表版本不符或首次备份缺失、损坏')
        return owners
    path = w.assets[w.MASTER][0]
    raw = path.read_bytes()
    pending = {item['owner'] for item in state.get('pending', [])}
    for entry in entries.values():
        owner = entry['owner']
        try:
            if owner in pending or master.value(w, raw, entry) != entry['after']:
                raise ValueError('主表记录与已应用值不符')
            raw = master.apply(w, raw, entry, entry['before'])
            lines.append(owner + ' ' + {'home-text':'主界面台词','card-name':'卡名',
                         'leader-text':'动作字幕','field':'取景','summon-name':'召唤名称'}[entry['kind']])
        except (ValueError, KeyError, StopIteration) as exc:
            errors.append(f'{owner} {entry["kind"]}：{exc}')
    if not errors:
        tx.put(path, raw)
        tx.master_owners.update(owners)
    return owners
