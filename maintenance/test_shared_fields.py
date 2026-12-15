"""Run with a local original MasterMemory file. Never writes to game data."""
import sys
from pathlib import Path
app=Path(__file__).resolve().parents[1]/'desktop_app'
sys.path[:0]=[str(app),str(app/'lib')]
import battle_field as b
import master_edits
from types import SimpleNamespace

def rows(raw):
    u=b.reader(raw)
    p,l=next(u)['CardResourceMaster']
    p+=u.tell()
    return {r[0]:r for r in b.msgpack.unpackb(b.unpack(raw[p:p+l]))}

raw=Path(sys.argv[1]).read_bytes()
original=rows(raw)
for cid,token,alt in [(86261180,90061110,900611104),(86211190,90011110,900111104),(86231170,90031120,900311202)]:
    before=b.fields(raw,cid)
    after=b.fields(raw,resource_id=alt)
    keys={n*10 for n in (cid,cid+1,token,token+1)}
    for owner in (cid,token):
        data=b.fields(raw,owner,dict(before=before,after=after))
        out=rows(data)
        assert {k for k in out if out[k]!=original[k]}==keys
        assert all(out[k][26:38]==after for k in keys)
        assert rows(b.fields(data,owner,dict(before=after,after=before)))==original
    part=rows(b.fields(raw,cid,dict(before=before,after=after,states=[1])))
    assert all(part[k][26:38]==before[:4]+after[4:8]+before[8:] for k in keys)
    # Recreate v1.1's partial edit, then replay the old semantic journal.
    legacy=raw
    for n in (cid,cid+1):
        legacy=b.fields(legacy,resource_id=n*10,edit=dict(before=before,after=after))
    assert b.fields(legacy,token)==before
    art=str(token*10)
    w=SimpleNamespace(cards=[dict(id=cid,art=art,evo=None)],
        variant_faces=lambda *_:[dict(state=0,art=art,variant=0)],
        card_fields=lambda data,c,g:b.fields(data,c['id']),
        patch_card_fields=lambda data,c,e:b.fields(data,c['id'],e['base']))
    entry=dict(owner=str(cid),kind='field',group=0,art=art,before=before,after=after)
    repaired=master_edits.apply(w,legacy,entry,after,guard=True)
    assert rows(repaired)==out
    print('PASS',cid,token,round(after[0],4))
