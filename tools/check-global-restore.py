"""Run from the source environment with a CN game path. Writes only to a temporary copy."""
import os
import shutil
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'desktop_app'))
if len(sys.argv) != 2:
    raise SystemExit('Usage: python tools/check-global-restore.py GAME_PATH')

with tempfile.TemporaryDirectory() as folder:
    root = Path(folder).resolve()
    os.environ['SZB_CRAFT_DATA'] = str(root / 'profile')
    import workshop as w,leader_copy as lc,leader_assets as la,config_pack as cp,global_restore as gr,home_text,master_edits as me
    source,assets,*_=w.game_data.connect(sys.argv[1],root/'cache',w.KEY)
    p=root/'Check_Data/Persistent'
    p.mkdir(parents=True)
    (root/'Check.exe').touch()
    shutil.copyfile(source/'meta',p/'meta')
    def copy(name):
        f=assets[name][0]
        dst=p/f.relative_to(source)
        dst.parent.mkdir(parents=True,exist_ok=True)
        shutil.copyfile(f,dst)
        return dst
    master=copy(w.MASTER)
    ids=[row['id'] for row in la.catalog(assets) if all(row['available'].values()) and la.frame_resource(assets,row['id'])[1]][:2]
    a,b=ids
    special=next(row['id'] for row in la.frame_catalog(assets) if row['id'])
    names=[la.resource_name(a,'battle'),la.resource_name(b,'vs'),la.voice_resource_name(a),la.STATIC_SLOTS['portrait'][1].format(id=a),'Atlas/BattleNormalMap',la.frame_resource(assets,special)[0]]
    files=[copy(name) for name in names]
    w.configure_game(str(p))
    assert w.P==p
    print((ids,special,len(w.cards)))
    card=next(c for c in w.cards if c['typ']!=1 and c['name'] and c['art'])
    cid=card['id']
    raw=master.read_bytes()
    new=w.game_data.rename_card(raw,cid,'测试卡名T9')
    key=next(iter(home_text.values(w,raw,1007)))
    new=home_text.apply(w,new,1007,{key:'测试主界面T9'})
    tx=cp.Transaction(root)
    tx.put(master,new)
    tx.master_owners.update([str(cid),'主界面-1007'])
    tx.commit(lambda x:None)
    assert len(me.read(w)['entries'])==2
    def setup():
        game=w.leader_game(a)
        stores=lc.joint_stores(game,w.leader_voice_game(a))
        for i,(store,slot) in enumerate([(game,'battle'),(w.leader_game(b),'vs'),(stores['voice'],'battle'),(stores['static'],'portrait'),(stores['frame'],'common'),(stores['frame'],str(special))]):
            path=files[i]
            assert store.live(slot)[0]==path
            orig=assets[names[i]][0].read_bytes()
            value=orig+b'T9-test'
            path.write_bytes(value)
            state=store.state()
            state[slot]=dict(base=store.put(orig),current=store.put(value),resource=store.identity(slot))
            if i==0:state[slot].update(position=[2,3],skin=9999,changes=store.put(b'{}'))
            lc.atomic_write(store.state_path,lc.json_bytes(state))
    def run(groups,action='preview',token=None,status=lambda *args:None):
        return cp.execute(w,action,groups,None,None,status,confirmation=token)
    leaders=['leaders']
    mixed=['leaders','cards','homes']
    setup()
    plan=run(leaders)
    print(plan)
    assert not plan['errors'] and len(plan['lines'])==6
    assert sum('公共框' in x for x in plan['lines'])==1
    files[0].write_bytes(b'external')
    assert run(leaders)['errors']
    setup()
    backup=w.leader_game(a).blob(w.leader_game(a).state()['battle']['base'])
    backup.unlink()
    assert run(leaders)['errors']
    setup()
    journal=w.leader_game(a).root/'联合提交.json'
    journal.touch()
    assert run(leaders)['errors']
    journal.unlink()
    old=w.assets[names[0]]
    w.assets[names[0]]=(old[0],old[1]+1)
    assert run(leaders)['errors']
    w.assets[names[0]]=old
    print('conflicts OK')
    print(run(leaders,'restore',plan['token']))
    assert master.read_bytes()==new and all(f.read_bytes()==assets[n][0].read_bytes() for f,n in zip(files,names))
    assert not run(leaders)['count']
    print('leaders only OK')
    setup()
    before=[lc.hash_file(f) for f in files+[master,me.directory(w)/'state.json']]
    plan=run(mixed)
    print(plan)
    assert not plan['errors']
    def interrupt(percent,label):
        if percent>=97:raise KeyboardInterrupt()
    try:run(mixed,'restore',plan['token'],interrupt)
    except KeyboardInterrupt:pass
    else:raise AssertionError()
    assert (gr.journal_dir(w.DATA,p)/'pending.json').exists()
    w.configure_game(str(p))
    assert before==[lc.hash_file(f) for f in files+[master,me.directory(w)/'state.json']]
    assert run(mixed)['token']==plan['token']
    print('restart rollback OK')
    print(run(mixed,'restore',plan['token']))
    assert not me.read(w)['entries']
    assert w.game_data.table(master.read_bytes(),'MasterTextLabel')==w.game_data.table(raw,'MasterTextLabel')
    assert not run(mixed)['count']
    print(run(mixed,'restore',run(mixed)['token']))
