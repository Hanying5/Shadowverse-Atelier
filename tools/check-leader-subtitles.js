// Run with Node. Pass a directory of nine exported <id>.json files for the CN checks.
const fs=require('node:fs'),path=require('node:path'),vm=require('node:vm');
const assert=require('node:assert/strict');
const src=fs.readFileSync(path.join(__dirname,'../desktop_app/leader.js'),'utf8');
const make=vm.runInNewContext(src.slice(src.indexOf('function leaderSubtitleMap'),src.indexOf('function leaderActionRecord'))+';leaderSubtitleMap');
const labels={ET_hello_1:'原文',ET_hello_2_1:'另一句',ET_hello_2:'其他角色',ET_AI00_1:'孤立'};
const map=make(1,labels,['03_hello','03_hello_2']);
assert.equal(map.lookup('battle','03_hello').candidates.length,1);
assert.equal(map.lookup('battle','03_hello_2').candidates[0].key,'ET_hello_2_1');
const secondary=make(1,{ET_hello_1:'原文'},['03_hello','03_hello_2']);
assert.equal(secondary.lookup('battle','03_hello_2').candidates[0].unconfirmedAlias,true);
assert.match(secondary.lookup('battle','03_hello_2').status,/同义待查/);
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

// T12 uses a single candidate per target key, even for shared animations.
const {leaderSubtitlePlan:plan,leaderSubtitleDrafts:drafts}=vm.runInNewContext(
 src.slice(src.indexOf('function leaderSubtitlePlan'),src.indexOf('async function leaderInspect'))+
 ' ;({leaderSubtitlePlan,leaderSubtitleDrafts})',{leaderSubtitleMap:make});
async function checkReplacement(){
 const data={animations:['09_excite','09_excite_b','10_extra_a1','10_extra_b1'].map(name=>({name}))};
 const scene={targetData:data,sourceData:data};
 const target={id:1007,subtitles:{ET_excite_1007:'甲',ET_extra1_1007:'乙',ET_hello_1007:'丙'}};
 const source={id:1006};
 const pair={target:target.subtitles,source:{ET_excite_1006:'新',ET_extra1_1006:'NONE',ET_hello_1006:'',ET_AI00_1006:'独立'}};
 const normal=plan(target,source,pair,scene);
 assert.equal(normal.skipped[0],'ET_AI00_1006');
 assert.equal(normal.rows[0].actions.length,2);
 assert.equal(normal.rows[1].actions.length,2);
 const selected=await drafts(target,normal,assert.fail);
 assert.equal(selected.size,1);
 assert.equal(selected.get('ET_excite_1007').after,'新');
 assert.equal((await drafts(target,null,assert.fail)).size,0);
 pair.source.ET_excite_b_1006='分支';
 const conflict=plan(target,source,pair,scene);
 const answers=[false,true];
 assert.equal((await drafts(target,conflict,()=>answers.shift())).get('ET_excite_1007').after,'分支');
 assert.equal((await drafts(target,conflict,()=>false)),null);
 const keep=[false,false,true];
 assert.equal((await drafts(target,conflict,()=>keep.shift())).size,0);
 if(process.argv[3]){
  const pairs=JSON.parse(fs.readFileSync(process.argv[3],'utf8'));
  for(const [key,pair] of Object.entries(pairs)){
   const [id,donor]=key.split('-').map(Number);
   const t={id,subtitles:pair.target};
   const result=plan(t,{id:donor},pair,scene);
   const changes=await drafts(t,result,assert.fail);
   const exceptional=[1005,9043].some(x=>x===id||x===donor);
   if(exceptional)assert.equal(changes.size,0);
   if(key==='1001-1006')assert.equal(changes.size,12);
   if(key==='1211-1223')assert.equal(result.rows.filter(r=>r.reason).length,2);
   if(key==='1223-1211')assert.equal(result.skipped.length,2);
   for(const [k,v] of changes)assert.equal(v.after,pair.source[k.replace(/_\d+$/,'_'+donor)]);
   console.log(key,changes.size,'changes',result.skipped.length,'skipped');
  }
 }
}
checkReplacement().then(()=>console.log('PASS replacement')).catch(e=>{console.error(e);process.exitCode=1});
