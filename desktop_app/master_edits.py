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
            if actual!=entry['before'] and not force:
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
