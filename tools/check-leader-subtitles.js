// Run with Node. Pass a directory of nine exported <id>.json files for the CN checks.
const fs=require('node:fs'),path=require('node:path'),vm=require('node:vm');
const assert=require('node:assert/strict');
const src=fs.readFileSync(path.join(__dirname,'../desktop_app/leader.js'),'utf8');
const make=vm.runInNewContext(src.slice(src.indexOf('function leaderSubtitleMap'),src.indexOf('function leaderActionRecord'))+';leaderSubtitleMap');
const labels={ET_hello_1:'原文',ET_hello_2_1:'另一句',ET_hello_2:'其他角色',ET_AI00_1:'孤立'};
const map=make(1,labels,['03_hello','03_hello_2']);
assert.equal(map.lookup('battle','03_hello').candidates.length,1);
assert.match(map.lookup('battle','03_hello_2').status,/多个候选/);
assert.equal(map.lookup('vs','03_hello').candidates.length,0);
assert.equal(map.lookup('battle','03_hello',1).candidates.length,0);
assert.equal(map.orphans.length,1);
assert.equal(map.orphans[0].key,'ET_AI00_1');
if(process.argv[2]){
 const counts={1223:12,1007:12,1005:12,1212:13,1222:13,1307:13,1334:15,1605:16,9043:2};
 for(const [id,count] of Object.entries(counts)){
  const data=JSON.parse(fs.readFileSync(path.join(process.argv[2],id+'.json'),'utf8'));
  assert.equal(data.targetId,Number(id));
  const actions=data.scenes.battle.actions;
  const sub=name=>actions.find(a=>a.name===name).subtitle;
  const keys=new Set(data.orphanSubtitles.map(c=>c.key));
  for(const [scene,group] of Object.entries(data.scenes)){
   for(const a of group.actions){
    assert.equal(a.scene,scene);
    assert.ok(Array.isArray(a.voiceEvents));
    if(scene==='vs'||/idle|damage|result/.test(a.name))assert.equal(a.subtitle.candidates.length,0);
    for(const c of a.subtitle.candidates){
     assert.ok(c.key.endsWith('_'+id));
     assert.match(a.subtitle.status,/待实机确认/);
     keys.add(c.key);
    }
   }
  }
  assert.equal(keys.size,count);
  if(id==='1223'){
   assert.equal(actions.length,24);
   assert.equal(sub('03_hello').candidates[0].key,'ET_hello_1223');
   assert.ok(sub('10_extra_a1').sharedActions.includes('10_extra_b1'));
   assert.notEqual(sub('02_lose_1').candidates[0].key,sub('02_lose_2').candidates[0].key);
  }
  if(id==='1007')assert.ok(sub('09_excite_b').sharedActions.includes('09_excite'));
  if(id==='1005'){
   assert.match(sub('03_hello').status,/NONE/);
   assert.ok(actions.find(a=>a.name==='03_hello').voiceEvents.length);
  }
  if(id==='1212')assert.equal(sub('02_lose_boss').candidates[0].key,'ET_lose_boss_1212');
  if(id==='1222'){
   assert.equal(sub('02_lose_boss').candidates.length,0);
   assert.equal(sub('02_lose_extra').candidates.length,1);
  }
  if(id==='1307')assert.ok(data.orphanSubtitles.some(c=>c.key==='ET_AI00_1307'));
  if(id==='1334')assert.equal(sub('42_AI02').candidates[0].key,'ET_AI02_1334');
  if(id==='1605')assert.ok(sub('03_hello_2').sharedActions.includes('03_hello'));
  if(id==='9043')assert.match(sub('10_extra_b1').status,/空串/);
  console.log(id,actions.length,keys.size);
 }
}
console.log('PASS');
