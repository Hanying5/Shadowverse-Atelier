"""Persist semantic master edits independently of replaceable game resources."""
import copy
import hashlib
import json
from datetime import datetime
from pathlib import Path


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def directory(w):
    return w.DATA/'master-edits'/digest(str(w.P.resolve()).encode())[:16]


def read(w):
    file=directory(w)/'state.json'
    if not file.is_file():return dict(schema=1,entries={})
    state=json.loads(file.read_bytes())
    if state.get('schema')!=1 or not isinstance(state.get('entries'),dict):
        raise ValueError('主数据编辑记录格式不受支持，请保留数据并导出错误日志')
    return state


def baseline(w):
    if w.P is None:return None
    state=read(w)
    if state.get('master')!=w.assets[w.MASTER][0].name:return None
    name=state.get('baseline','')
    if not name or Path(name).name!=name:return None
    file=directory(w)/'versions'/name
    return file if file.is_file() else None


def card_and_group(w, entry):
    card=next((card for card in w.cards if card['id']==int(entry['owner'])),None)
    if card is None:raise ValueError('当前版本缺少卡牌 '+entry['owner'])
    group=entry.get('group',0)
    if entry['kind']=='field':
        art=entry.get('art')
        face=next((f for f in w.variant_faces(card['art'],card['evo']) if f['state']==0 and f['art']==art),None)
        if face is None:raise ValueError('当前版本缺少取景对应卡面 '+str(art))
        group=face['variant']
    return card,group


def value(w, raw, entry):
    if entry['kind']=='leader-text':return subtitle_value(w,raw,entry['key'])
    kind=entry['kind']
    if kind=='home-text':
        from home_text import values
        values_=values(w,raw,int(entry['owner'][4:]))
        if any(key not in values_ for key in entry['after']):raise ValueError('主界面台词记录已变化')
        return {key:values_[key] for key in entry['after']}
    card,group=card_and_group(w,entry)
    if kind=='card-name':return w.game_data.card_name(raw,card['id'])
    if kind=='summon-name':return w.game_data.summon_name(raw)
    if kind=='field':return w.card_fields(raw,card,group)
    raise ValueError('未知主数据编辑类型')


def apply(w, raw, entry, after, *, guard=False):
    if entry['kind']=='leader-text':return patch_subtitles(w,raw,{entry['key']:after})
    kind=entry['kind']
    if kind=='home-text':
        from home_text import apply as patch
        return patch(w,raw,int(entry['owner'][4:]),after)
    card,group=card_and_group(w,entry)
    if kind=='card-name':return w.game_data.rename_card(raw,card['id'],after)
    if kind=='summon-name':return w.game_data.rename_summon(raw,after)
    if kind=='field':
        edit=dict(before=w.card_fields(raw,card,group),after=after)
        if guard and not group:edit["compatible"]=(entry["before"],entry["after"])
        return w.patch_card_fields(raw,card,{'variants':{str(group):edit}} if group else {'base':edit})
    raise ValueError('未知主数据编辑类型')


def stage(w, tx, owners):
    """Stage the journal in the same rollback transaction as the actual edit."""
    from config_pack import differences
    path=w.assets[w.MASTER][0]
    current=tx.current(path)
    original=baseline(w) or w.prior_backup(path)
    raw=tx.files[path][0].read_bytes() if path in tx.files and tx.files[path][0] else path.read_bytes()
    original_raw=original.read_bytes() if original else raw
    state=read(w);entries=state['entries']
    cards={str(card['id']):card for card in w.cards}
    for owner in sorted(owners):
        if owner.startswith('主战者-'):
            entries={key:item for key,item in entries.items() if item['owner']!=owner}
            continue
        if owner not in cards and not owner.startswith('主界面-'):continue
        entries={key:item for key,item in entries.items() if item['owner']!=owner}
        for meta,payload in differences(w,owner,w.MASTER,original_raw,current,cards):
            entry=dict(meta,owner=owner,after=json.loads(payload))
            if entry['kind']=='field':
                card=cards[owner]
                face=next(f for f in w.variant_faces(card['art'],card['evo']) if f['state']==0 and f['variant']==entry['group'])
                entry['art']=face['art']
                hint=getattr(tx,'master_sources',{}).get(owner)
                if hint is not None:entry['sourceVariant']=hint
            key=owner+'|'+entry['kind']+'|'+str(entry.get('group',''))
            entries[key]=entry
    pending=[item for item in state.get('pending',[]) if item.get('owner') not in owners]
    state.update(entries=entries,master=path.name,applied_sha=digest(current),server=w.SERVER,pending=pending,updated=datetime.now().astimezone().isoformat(timespec='milliseconds'))
    name=path.name+'-'+digest(original_raw)[:20]+'.bytes'
    state['baseline']=name
    file=directory(w)/'versions'/name
    if not file.exists():tx.put(file,original_raw)
    tx.put(directory(w)/'state.json',json.dumps(state,ensure_ascii=False,indent=2).encode())


def seed_legacy(w):
    """Capture still-present legacy edits; never guess an erased custom name."""
    from config_pack import Transaction
    import tempfile
    if (directory(w)/'state.json').exists():return 0
    path=w.assets[w.MASTER][0];original=w.prior_backup(path)
    owners=set()
    for root in w.backup_roots():
        for folder in Path(root).glob('*'):
            if folder.is_dir() and (folder.name.isdigit() or folder.name.startswith('主界面-')):
                owners.add(folder.name)
    if not owners:return 0
    raw=path.read_bytes();patched=raw;recovered=0
    for owner in owners:
        if not owner.startswith('主界面-'):continue
        try:
            import re
            from home_background import resource,load
            from home_text import values
            identifier=int(owner[4:]);name=resource(identifier)
            if name not in w.assets or not w.assets[name][0].is_file():continue
            file=w.assets[name][0];old=w.prior_backup(file)
            if old is None or old.read_bytes()==file.read_bytes():continue
            if original and values(w,raw,identifier)!=values(w,original.read_bytes(),identifier):continue
            env,_=load(w,identifier);sources=set()
            for obj in env.objects:
                if obj.type.name=='AssetBundle':
                    for _,entry in obj.read().m_Container:
                        match=re.fullmatch(r'hi_(\d+)',getattr(entry.asset.read(),'m_Name',''))
                        if match:sources.add(int(match.group(1)))
            if len(sources)!=1 or identifier in sources:continue
            donor=next(iter(sources))
            from home_text import apply as patch_home
            desired=values(w,raw,donor)
            patched=patch_home(w,patched,identifier,{key:desired.get(key,'') for key in values(w,raw,identifier)})
            recovered+=1
        except (ValueError,KeyError,StopIteration,OSError):
            continue
    with tempfile.TemporaryDirectory(dir=w.DATA) as temporary:
        tx=Transaction(Path(temporary));tx.track_master=False
        from legacy_recovery import recover
        patched,count=recover(w,patched,owners,tx);recovered+=count
        if patched!=raw:
            tx.put(path,patched)
            for owner in owners:
                if owner.startswith('主界面-'):tx.backups[Path(w.settings()['path'])/owner/path.name]=path
        stage(w,tx,owners);tx.commit(lambda p:None)
    return recovered


def synchronize(w, force=False, migrate=False):
    """Replay only compatible fields on the current master; keep new rows intact."""
    from config_pack import Transaction
    from error_report import record
    import tempfile
    # Texture matching/encoding is an explicit maintenance operation, never an
    # import-time prerequisite for creating the desktop window.
    recovered=seed_legacy(w) if migrate else 0
    state=read(w);entries=state['entries'];path=w.assets[w.MASTER][0];raw=path.read_bytes()
    if not entries:
        legacy=False
        if not (directory(w)/'state.json').is_file():
            legacy=any(folder.is_dir() and (folder.name.isdigit() or folder.name.startswith('主界面-'))
                       for root in w.backup_roots() for folder in Path(root).glob('*'))
        return dict(restored=recovered,pending=[],tracked=0,legacyAvailable=legacy)
    if state.get('master')==path.name and state.get('applied_sha')==digest(raw) and not force and (state.get('sharedFields') or not any(e['kind']=='field' and not e.get('group') for e in entries.values())):
        return dict(restored=recovered,pending=state.get('pending',[]),tracked=len(entries))
    patched=raw;official=raw;pending=[];restored=0
    updated=copy.deepcopy(entries)
    for key,entry in entries.items():
        try:
            actual=value(w,patched,entry)
            if actual==entry['after']:
                if entry['kind']=='field' and not entry.get('group'):
                    # Upgrade old journals where the primary already matches but siblings do not.
                    repaired=apply(w,patched,entry,entry['after'],guard=not force)
                    if repaired!=patched:patched=repaired;restored+=1
                # Exclude our already-present overlays from the new baseline.
                official=apply(w,official,entry,entry['before'])
                continue
            if actual!=entry['before'] and (not force or entry['kind']=='leader-text'):
                raise ValueError('官方值或其他工具的修改与旧基线不同，需确认后恢复')
            updated[key]['before']=actual
            patched=apply(w,patched,entry,entry['after'],guard=not force);restored+=1
        except (ValueError,KeyError,StopIteration) as error:
            pending.append(dict(owner=entry['owner'],kind=entry['kind'],reason=str(error)))
    name=path.name+'-'+digest(official)[:20]+'.bytes'
    state.update(sharedFields=True,entries=updated,master=path.name,applied_sha=digest(patched),baseline=name,pending=pending,server=w.SERVER)
    with tempfile.TemporaryDirectory(dir=w.DATA) as temporary:
        tx=Transaction(Path(temporary));tx.track_master=False
        original_file=directory(w)/'versions'/name
        if not original_file.exists():tx.put(original_file,official)
        if patched!=raw:
            # A per-version baseline is retained even if the game reuses a filename.
            for owner in {entry['owner'] for entry in entries.values()}:
                tx.backups[Path(w.settings()['path'])/owner/path.name]=path
            tx.put(path,patched)
        tx.put(directory(w)/'state.json',json.dumps(state,ensure_ascii=False,indent=2).encode())
        tx.commit(lambda p:None)
    if patched!=raw:w.refresh_card_names(patched)
    result=dict(restored=restored,pending=pending,tracked=len(entries))
    record(w.DATA,'检查游戏更新后的主数据编辑','INFO' if not pending else 'WARN','master-edits','I_MASTER_REPLAY',result)
    return result


def subtitle_value(w, raw, key):
    matches = [text for name, text in w.game_data.table(raw, 'MasterTextLabel') if name == key]
    if len(matches) != 1:
        raise ValueError('字幕键缺失或重复：' + key)
    return matches[0]


def patch_subtitles(w, raw, changes):
    rows = w.game_data.table(raw, 'MasterTextLabel')
    seen = set()
    for row in rows:
        if row[0] not in changes:
            continue
        if row[0] in seen:
            raise ValueError('字幕键重复：' + row[0])
        seen.add(row[0])
        row[1] = changes[row[0]]
    if seen != changes.keys():
        raise ValueError('字幕记录已变化')
    updated = w.game_data.write_text_labels(raw, rows)
    if w.game_data.table(updated, 'MasterTextLabel') != rows:
        raise ValueError('字幕回读不一致，已取消写入')
    return updated


def subtitle_commit(w, game, voice, plans, edits, restoring):
    """Include the master and its per-key records in the recoverable file batch."""
    import tempfile
    import config_pack
    import global_restore
    import leader_copy as lc
    game.check_index()
    identifier = game.identifier
    state = read(w)
    entries = state['entries']
    owner = '主战者-' + str(identifier)
    tracked = {e['key']:e for e in entries.values() if e['owner'] == owner and e['kind'] == 'leader-text'}
    if restoring:
        edits = {key:dict(before=e['after'], after=e['before']) for key,e in tracked.items()}
    if not edits:
        return None
    path = w.assets[w.MASTER][0]
    raw = path.read_bytes()
    if state.get('master', path.name) != path.name or any(e['owner']==owner for e in state.get('pending', [])):
        raise ValueError(owner + ' 主表版本变化或存在待处理记录，请重新读取')
    original = baseline(w)
    if state.get('baseline') and (not original or not original.stem.endswith(digest(original.read_bytes())[:20])):
        raise ValueError('主表基线丢失或损坏，请保留备份')
    scope = directory(w).name
    changes = {}
    for key, edit in edits.items():
        if not key.startswith('ET_') or not key.endswith('_'+str(identifier)):
            raise ValueError('字幕不属于当前主战者')
        before, after = edit['before'], edit['after']
        current = subtitle_value(w, raw, key)
        if not restoring and (edit['scope'] != scope or edit['master'] != path.name or edit['server'] != w.SERVER):
            raise ValueError('字幕草稿的服务器、目录或版本已变化：'+key)
        if not isinstance(after,str) or not after.strip() or after.strip()=='NONE' or '\x00' in after:
            raise ValueError('请填写有效台词')
        previous = tracked.get(key)
        if current == after and previous and previous['after'] == after:
            continue
        if current != before or (previous and previous['after'] != current):
            raise ValueError(f'{key} 原文：{before}；现值：{current}；草稿：{after}')
        if not current.strip() or current == 'NONE':
            raise ValueError('特殊字幕记录只读')
        if current == after:
            continue
        changes[key] = after
        first = previous['before'] if previous else current
        record = owner+'|leader-text|'+key
        if first == after:
            entries.pop(record,None)
        else:
            entries[record] = dict(owner=owner,kind='leader-text',key=key,before=first,after=after)
    if not changes:
        return None if plans else dict(alreadyApplied=True)
    updated = patch_subtitles(w, raw, changes)
    with tempfile.TemporaryDirectory(dir=w.DATA) as tmp:
        tx = config_pack.Transaction(Path(tmp))
        tx.track_master = False
        if not original:
            source = w.prior_backup(path)
            base = source.read_bytes() if source else raw
            name = path.name+'-'+digest(base)[:20]+'.bytes'
            state['baseline'] = name
            tx.put(directory(w)/'versions'/name, base)
        state.update(master=path.name,applied_sha=digest(updated),server=w.SERVER)
        tx.put(path, updated)
        if tx.files[path][0].read_bytes()!=raw:
            raise ValueError('提交期间主表发生变化，请重新读取')
        tx.put(directory(w)/'state.json', json.dumps(state,ensure_ascii=False,indent=2).encode())
        stores = lc.joint_stores(game,voice)
        for kind,plan in plans.items():
            store = stores[kind]
            if store.state()!=plan['before'] or store.journal.exists():
                raise ValueError('主战者备份已变化')
            for slot in plan['scenes']:
                entry = plan['before'][slot]
                store.validate(slot,entry['base'])
                store.read(entry['current'])
                tx.put(store.target(slot),store.read(plan['after'][slot]['current']))
            tx.put(store.state_path,lc.json_bytes(plan['after']))
        # Stage the master after the assets. The journal covers both and both state files.
        for target in (path,directory(w)/'state.json'):
            tx.files[target]=tx.files.pop(target)
        game.check_index()
        global_restore.commit(w,tx,lambda _:None)
    return dict(applied=[*plans,'subtitles'])


def subtitle_pair(w, target, donor):
    """Bind a replacement to the target's live rows and the donor's original rows."""
    path = w.assets[w.MASTER][0]
    def collect(raw):
        groups = {str(target): {}, str(donor): {}}
        for key, text in w.game_data.table(raw, 'MasterTextLabel'):
            if key.startswith('ET_'):
                group = groups.get(key.rsplit('_', 1)[-1])
                if group is not None:
                    group[key] = text if key not in group else None
        return groups[str(target)], groups[str(donor)]

    current, live = collect(path.read_bytes())
    source = live.copy()
    state = read(w)
    owner = '主战者-' + str(donor)
    records = [e for e in state['entries'].values() if e['owner']==owner and e['kind']=='leader-text']
    reason = f'{donor} 来源字幕原始版本无法确认，请核对备份和游戏更新'
    if any(p.get('owner')==owner for p in state.get('pending', [])):
        raise ValueError(reason)
    if records:
        file = baseline(w)
        if not file or state.get('server') != w.SERVER:
            raise ValueError(reason)
        raw = file.read_bytes()
        if not file.stem.endswith(digest(raw)[:20]):
            raise ValueError(reason)
        _, original = collect(raw)
        for e in records:
            key = e['key']
            if live.get(key)!=e['after'] or original.get(key)!=e['before']:
                raise ValueError(reason+'：'+key)
            source[key] = original[key]
    version = digest(json.dumps([w.SERVER, directory(w).name, path.name, target, donor,
                                 current, live, source], sort_keys=True).encode())
    return dict(version=version, target=current, source=source, originalCount=len(records))
