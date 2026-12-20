async function leaderReadSkeleton(info,index=0){
 if(info.error)throw Error(info.error);
 const layer=info.layers[index];
 info=layer.origin||info;
 const [text,bytes]=await Promise.all([fetch(leaderAssetURL(info,layer.atlas)).then(r=>{if(!r.ok)throw Error('缺少图集');return r.text()}),fetch(leaderAssetURL(info,layer.skeleton)).then(r=>{if(!r.ok)throw Error('缺少骨骼');return r.arrayBuffer()})]);
 const atlas=new spine.TextureAtlas(text),reader=new spine.SkeletonBinary(new spine.AtlasAttachmentLoader(atlas));
 const data=reader.readSkeletonData(new Uint8Array(bytes));
 return {atlas,data};
}
function isJapaneseLeaderEvent(name,id){
 const match=/^(?:(1_JP)\/)?dx_btl_(\d+)_([a-z0-9_]+)$/i.exec(name);
 if(!match||(id&&Number(match[2])!==Number(id))||/_eng$/i.test(name))return false;
 const legacy=[1005,100000,100001,100002,100003,100012].includes(Number(match[2]));
 return /_jpn$/i.test(name)||!!match[1]||legacy;
}
function leaderEventKey(name){return name.replace(/dx_btl_\d+_/,'dx_btl_ID_')}
function leaderSubtitlePlan(target,source,pair,scene){
 const names=scene.targetData.animations.map(a=>a.name);
 const targetMap=leaderSubtitleMap(target.id,pair.target,names);
 const sourceMap=leaderSubtitleMap(source.id,pair.source,scene.sourceData.animations.map(a=>a.name));
 const rows=[],skipped=[],used=new Set();
 const usable=value=>typeof value==='string'&&value.trim()&&value.trim()!=='NONE';
 for(const [key,before] of Object.entries(pair.target)){
  if(target.subtitles[key]!==before)throw Error('目标字幕已变化，请重新打开主战者');
  const sourceKey=key.slice(0,-String(target.id).length)+source.id;
  const actions=names.filter(name=>targetMap.lookup('battle',name).candidates.some(c=>c.key===key&&!c.unconfirmedAlias));
  const choices=new Set();
  const row={key,sourceKey,before,actions,choices:[]};
  rows.push(row);
  const value=pair.source[sourceKey];
  if(Object.hasOwn(pair.source,sourceKey))used.add(sourceKey);
  if(!usable(before)){row.reason='目标为空、占位或重复键';continue}
  if(!usable(value)){
   row.reason=value===undefined?'来源缺少台词':value===null?'来源重复键':value==='NONE'?'来源为 NONE':'来源为空串';
   continue;
  }
  choices.add(value);
  for(const name of actions){
   for(const c of sourceMap.lookup('battle',name).candidates){
    if(!c.unconfirmedAlias&&usable(c.text)){choices.add(c.text);used.add(c.key)}
   }
  }
  row.choices=[...choices];
  if(choices.size===1)row.source=value;
 }
 for(const key of Object.keys(pair.source))if(!used.has(key))skipped.push(key);
 return {rows,skipped,version:pair.version,originalCount:pair.originalCount};
}

async function leaderSubtitleDrafts(target,plan,ask){
 const drafts=new Map();
 for(const row of plan?.rows||[]){
  let after=row.source;
  if(row.choices.length>1){
   for(const text of row.choices){
    if(await ask(row.actions.join('、')+' 对应多句来源台词。使用「'+text+'」？取消可查看下一句。')){after=text;break}
   }
   if(!after&&!await ask('保留 '+row.key+' 的目标原文「'+row.before+'」？'))return null;
  }
  if(after&&after!==row.before)drafts.set(row.key,{before:row.before,after,scope:target.scope,master:target.master,server:target.server});
 }
 return drafts;
}

function leaderSubtitleSummary(replacement,drafts){
 const plan=replacement.subtitlePlan;
 if(!plan)return '保留目标字幕'+(drafts?.size?'，手动修改 '+drafts.size+' 条':'');
 const scene=replacement.scenes.battle;
 const voice=new Set(replacement.built?replacement.built.voiceReport.filter(r=>r.handling==='同步').map(r=>r.event):scene.matched);
 const swapped=[],retained=[],conflicts=[],spoken=[],silent=[];
 for(const row of plan.rows){
  const desc=row.actions.join('、')||row.key;
  if(!drafts&&row.choices.length>1){conflicts.push(desc);continue}
  const changed=drafts?drafts.has(row.key):row.source&&row.source!==row.before;
  if(changed)swapped.push(desc);
  else retained.push(desc+'（'+(row.reason||(!drafts||row.source===row.before?'原文相同':'保留目标'))+'）');
  for(const name of row.actions){
   const animation=scene.sourceData.findAnimation(name);
   if(!animation)continue;
   const events=animation.timelines.flatMap(t=>t instanceof spine.EventTimeline?t.events:[]).map(e=>e.data.name).filter(n=>isJapaneseLeaderEvent(n,replacement.sourceId));
   if(!events.length)continue;
   if(!changed&&events.some(e=>voice.has(e)))spoken.push(name);
   if(changed&&events.some(e=>!voice.has(e)))silent.push(name);
  }
 }
 return ['字幕 · 替换 '+swapped.length+' 条，保留 '+retained.length+' 条，跳过 '+plan.skipped.length+' 条'+(plan.originalCount?'，来源按首次备份读取 '+plan.originalCount+' 条':''),
  retained.length?'保留：'+retained.join('、'):'',
  plan.skipped.length?'目标缺键，跳过：'+plan.skipped.join('、'):'',
  conflicts.length?'需要选定一句或保留原文：'+conflicts.join('、'):'',
  spoken.length?'换声但保留字幕，可能出现旧台词：'+spoken.join('、'):'',
  silent.length?'换字幕但保留原声：'+silent.join('、'):''].filter(Boolean).join('\n');
}

async function leaderInspect(target,source){
 const report=await leaderJSON('leader-skin-inspect',{target:target.id,source:source.id});
 const lines=[],scenes={},blocked=[],details=[];
 for(const mode of ['vs','battle']){
  const item=report.scenes[mode],label=mode==='vs'?'VS':'对战';
  if(!(item.targetAvailable&&item.sourceAvailable)){lines.push(label+' · '+item.handling);continue}
  try{
   const t=await leaderReadSkeleton(item.target),s=await leaderReadSkeleton(item.source);
   const missing=t.data.animations.filter(a=>!s.data.findAnimation(a.name)).map(a=>a.name);
   const extra=s.data.animations.filter(a=>!t.data.findAnimation(a.name)).map(a=>a.name);
   const skin=t.data.findSkin('JP')||t.data.defaultSkin;
   if(skin&&!s.data.findSkin(skin.name))blocked.push(label+' 缺少目标初始皮肤 '+skin.name);
   if(missing.length)blocked.push(label+' 缺少动作 '+missing.join('、')+'。相关变体可在原动作列表单独预览，整套替换须补齐原名。');
   if(item.target.externalResources||item.source.externalResources)
    blocked.push(label+' · 1505 涉及兴奋和进化演出包，共用引用仅供预览');
   for(const layer of item.source.layers){
    for(const page of layer.pages)if(!page.materials?.length)throw Error('页面缺少材质引用');
    for(const file of layer.files){const r=await fetch(leaderAssetURL(item.source,file),{method:'GET'});if(!r.ok)throw Error('缺少 '+file);await r.arrayBuffer()}
   }
   const durations=t.data.animations.filter(a=>s.data.findAnimation(a.name)&&Math.abs(a.duration-s.data.findAnimation(a.name).duration)>1e-4);
   const sourceEvents=s.data.events.filter(e=>isJapaneseLeaderEvent(e.name,source.id)),targetEvents=t.data.events.filter(e=>isJapaneseLeaderEvent(e.name,target.id));
   const targetNames=new Set(targetEvents.map(e=>leaderEventKey(e.name)));
   const matched=sourceEvents.filter(e=>targetNames.has(leaderEventKey(e.name))).map(e=>e.name);
   const missingBones=t.data.bones.filter(b=>!s.data.findBone(b.name)).map(b=>b.name);
   const missingSlots=t.data.slots.filter(b=>!s.data.findSlot(b.name)).map(b=>b.name);
   lines.push(label+' · 骨骼 '+t.data.bones.length+' → '+s.data.bones.length+'，图集 '+s.atlas.pages.length+' 页，'+s.atlas.regions.length+' 区域；'+durations.length+' 个动作时长不同');
   lines.push(label+' · 皮肤 '+s.data.skins.map(s=>s.name).join(' / ')+'；材质与全部页已解析；页面 '+item.source.layers[0].pages.map(p=>p.width+'×'+p.height+(p.pma?' PMA':'')).join('、'));
   if(extra.length)lines.push(label+' · 来源额外动作 '+extra.join('、'));
   if(missingBones.length||missingSlots.length)lines.push(label+' · 目标骨骼名 '+missingBones.length+' 项、插槽名 '+missingSlots.length+' 项不在来源中。外部挂点及特效依赖待实机核对。');
   const eventsOf=a=>a.timelines.flatMap(t=>t instanceof spine.EventTimeline?t.events:[]).map(e=>[leaderEventKey(e.data.name),+e.time.toFixed(4)]);
   const timing=t.data.animations.filter(a=>s.data.findAnimation(a.name)&&JSON.stringify(eventsOf(a))!==JSON.stringify(eventsOf(s.data.findAnimation(a.name))));
   lines.push(label+' · '+timing.length+' 个动作事件或触发时间不同，按来源时间轴预览。完整动作和挂点差异见详情。');
   details.push({scene:mode,missingBones,missingSlots,missingActions:missing,extraActions:extra,durationChanges:durations.map(a=>({action:a.name,target:a.duration,source:s.data.findAnimation(a.name).duration})),eventChanges:timing.map(a=>({action:a.name,target:eventsOf(a),source:eventsOf(s.data.findAnimation(a.name))}))});
   lines.push(label+' · 来源插槽混合模式 '+[...new Set(s.data.slots.map(slot=>slot.blendMode))].join(' / ')+'；目标模式 '+[...new Set(t.data.slots.map(slot=>slot.blendMode))].join(' / '));
   if(mode==='battle')lines.push('日语事件 · 可按编号归一化配对 '+matched.length+' 条；未配对来源事件不试听；目标未匹配媒体保留，逐条媒体映射在语音弹窗核对。');
   const preview={...item.source,layers:[item.source.layers[0],...item.target.layers.slice(1).map(layer=>({...layer,origin:item.target}))],resource:item.source.resource};
   scenes[mode]={preview,target:item.target,targetEvents:targetEvents.map(e=>e.name),matched,sourceData:s.data,targetData:t.data};
  }catch(e){blocked.push(label+' · '+e.message+'。请重新下载资源或选择其他来源。')}
 }
 if(scenes.battle){
  const scene=scenes.battle;
  try{
   const list=async(id,events)=>leaderPost('leader-voice',{id,mode:'list',events});
   const [a,b]=await Promise.all([list(target.id,scene.targetEvents),list(source.id,scene.matched)]);
   const keys=new Set(Object.keys(a.events).map(leaderEventKey));
   const valid=scene.matched.filter(name=>b.events[name]&&keys.has(leaderEventKey(name)));
   lines.push('日语媒体 · '+valid.length+' 条可直接试听来源媒体；'+(scene.targetEvents.length-valid.length)+' 条目标事件保留或待配对。');
   scene.matched=valid;
   const dt=await leaderJSON('leader-open',{id:target.id,scene:'battle'});
   for(const k of ['position','positionScale','appliedPosition'])if(dt[k]!==undefined){scene.preview[k]=dt[k];scene.target[k]=dt[k]}
  }catch(e){lines.push('语音包或映射暂不可用 · '+e.message);scene.matched=[]}
 }
 const subtitlePlan=scenes.battle?leaderSubtitlePlan(target,source,report.subtitles,scenes.battle):null;
 const result={report,lines,scenes,blocked,details,subtitlePlan,sourceId:source.id,sourceName:source.name};
 lines.push(leaderSubtitleSummary(result));
 if(subtitlePlan)details.push({subtitles:subtitlePlan.rows,skipped:subtitlePlan.skipped});
 lines.push('静态图同步双方已有的对应资源，缺项保留目标。独立背景和进化特效保留目标。');
 return result;
}

let leaderPlayer=null,leaderGeneration=0,disposeLeaderVoice=null;

function disposeLeaderPreview(){
 disposeLeaderVoice?.();disposeLeaderVoice=null;
 leaderGeneration++;
 if(leaderPlayer){leaderPlayer.dispose();leaderPlayer=null}
}

function leaderPartGroups(atlas,data){
 const groups=new Map(),byRegion=new Map();
 for(const region of atlas.regions){
  const quarterTurn=region.degrees===90||region.degrees===270;
  const width=quarterTurn?region.height:region.width,height=quarterTurn?region.width:region.height;
  const key=JSON.stringify([region.page.name,region.x,region.y,width,height]);
  if(!groups.has(key))groups.set(key,{region,names:[],references:[],width,height,
   canvasWidth:region.originalWidth,canvasHeight:region.originalHeight});
  const group=groups.get(key);
  group.names.push(region.name);byRegion.set(region,group);
 }
 for(const skin of data.skins){
  for(const {slotIndex,name,attachment} of skin.getAttachments()){
   const regions=attachment.sequence?.regions||[attachment.region];
   regions.forEach((region,index)=>{
    const group=byRegion.get(region);
    if(group)group.references.push({skin:skin.name,slot:data.slots[slotIndex].name,attachment:name,
     region:region.name,frame:attachment.sequence?index+1:null,type:attachment.triangles?'网格':'图片'});
   });
  }
 }
 return [...groups.values()];
}

// Semantic candidates only. Media order and event numbers do not identify subtitles.
function leaderSubtitleMap(id,labels,names){
 const keys=new Map(),owners=new Map(),actions=new Map();
 for(const [key,text] of Object.entries(labels)){
  if(!key.startsWith('ET_')||!key.endsWith('_'+id))continue;
  keys.set(key.slice(3,-String(id).length-1),{key,text,state:text===null?'重复键，只读':text===''?'空串':text==='NONE'?'占位值 NONE':'有文本'});
  owners.set(key,[]);
 }
 for(const name of names){
  const stem=name.replace(/^\d+_/,'');
  const extra=/^extra_[ab]([123])(?:_2)?$/.exec(stem);
  let semantic;
  if(extra)semantic='extra'+extra[1];
  else if(/^lose_[12]$/.test(stem))semantic=stem.replace('_','');
  else if(/^(hello|thanks|good|sorry|shock|think|excite)(?:_2)?$/.test(stem))semantic=stem.split('_')[0];
  else if(stem==='excite_b')semantic='excite';
  else if(/^(lose_boss|lose_extra|AI\d+)$/.test(stem))semantic=stem;
  const variant=stem.endsWith('_2');
  let candidates=semantic?[...new Set([semantic,stem])].map(s=>keys.get(s)).filter(Boolean):[];
  if(variant&&keys.has(stem))candidates=[keys.get(stem)];
  else if(variant)candidates=candidates.map(c=>({...c,unconfirmedAlias:true}));
  for(const c of candidates)owners.get(c.key).push(name);
  actions.set(name,candidates);
 }
 function lookup(scene,name,layer=0){
  const candidates=scene==='battle'&&!layer?actions.get(name)||[]:[];
  const sharedActions=[...new Set(candidates.flatMap(c=>owners.get(c.key)))].filter(n=>n!==name);
  const status=candidates.some(c=>c.unconfirmedAlias)?'无独立字幕 · 同义待查，仅供对照 · 待实机确认':!candidates.length?'未找到独立字幕':
   (candidates.length>1?'多个候选，未选定':candidates[0].state)+(sharedActions.length?' · 可能共用':'')+' · 待实机确认';
  return {candidates,sharedActions,status};
 }
 const orphans=[...keys.values()].filter(c=>!owners.get(c.key).length).map(c=>({...c,status:'未找到对应动作 · 待实机确认'}));
 return {lookup,orphans};
}

function leaderActionRecord(scene,a,map){
 const events=a.timelines.flatMap(t=>t instanceof spine.EventTimeline?t.events:[]).map(e=>({name:e.data.name,time:e.time}));
 return {scene,name:a.name,label:leaderActionLabel(a.name),duration:a.duration,tracks:a.timelines.length,required:true,
  usage:/idle|loop/.test(a.name)?'通常循环，按游戏调用核对':'单次或按游戏调用',events,
  voiceEvents:events.filter(e=>/(?:^|\/)dx_(?:btl|bonus)_/i.test(e.name)),subtitle:map.lookup(scene,a.name)};
}

function renderLeaderSubtitle(box,map,scene,name,layer,target,drafts,changed,plan){
 const id=target.id;
 const {candidates,sharedActions,status}=map.lookup(scene,name,layer);
 box.replaceChildren();
 function line(parent,tag,value){
  const node=document.createElement(tag);node.textContent=value;parent.append(node);return node;
 }
 line(box,'strong','动作字幕 · '+id+' · '+(scene==='vs'?'VS':'对战')+' / '+name);
 line(box,'small',status);
 for(const c of candidates){
  if(candidates.length!==1||c.unconfirmedAlias||c.state!=='有文本'||!c.text.trim()){
   line(box,'div',c.state==='有文本'?c.text:c.state);
   continue;
  }
  const draft=drafts.get(c.key);
  const row=plan?.rows.find(item=>item.key===c.key);
  if(row||draft)line(box,'small','已应用：'+c.text);
  if(row)line(box,'small','来源：'+(row.choices.join(' / ')||row.reason)+' · 下方为最终台词');
  const original=draft?.after??c.text;
  const text=line(box,'button',original);
  text.type='button';text.className='subtitle-text';
  text.title='点击编辑字幕';
  const hint=line(box,'small',draft?'已保存草稿 · 点击修改，页底备份并应用后生效':'点击台词编辑');
  if(draft&&draft.before!==c.text)hint.textContent='原文已变化：'+draft.before+'。请核对后重新保存。';
  text.onclick=()=>{
   const input=document.createElement('textarea');
   input.setAttribute('aria-label','编辑动作字幕');
   input.rows=3;input.value=original;text.replaceWith(input);
   const save=document.createElement('button');
   save.type='button';save.textContent='保存';save.hidden=true;
   input.after(save);
   const initial=input.value;
   hint.textContent='保存为草稿后，点击页底「备份并应用」写入游戏';
   input.oninput=()=>{
    save.hidden=input.value===initial;
    save.disabled=!input.value.trim()||input.value.trim()==='NONE';
    hint.textContent=save.disabled?'不能保存空白或 NONE':'保存为草稿后，点击页底「备份并应用」写入游戏';
   };
   save.onclick=()=>{
    if(input.value===c.text)drafts.delete(c.key);
    else drafts.set(c.key,{before:c.text,after:input.value,server:target.server,scope:target.scope,master:target.master});
    changed();
    renderLeaderSubtitle(box,map,scene,name,layer,target,drafts,changed,plan);
   };
   input.focus();input.select();
  };
 }
 if(sharedActions.length)line(box,'small','可能共用：'+sharedActions.join('、'));
 if(candidates.length||map.orphans.length){
  const details=line(box,'details','');
  line(details,'summary','字幕详情'+(map.orphans.length?' · '+map.orphans.length+' 条文本未找到对应动作':''));
  for(const c of candidates)line(details,'div',c.key+' · '+c.state);
  for(const c of map.orphans)line(details,'div',c.key+' · '+c.status+' · '+(c.text||'空串'));
 }
}

function leaderActionLabel(name){
 const labels={
  '04_thanks':'感谢','05_good':'称赞','06_sorry':'道歉','07_shock':'惊讶','08_think':'思考','09_excite':'激励',
  '02_lose_1':'败北 1','02_lose_2':'败北 2',
  '00_idle':'待机','03_hello':'打招呼','idle_1P':'VS 一号位','idle_2P':'VS 二号位',
  '11_result_win':'胜利','11_result_win_loop':'胜利循环','12_result_lose_loop':'失败循环'
 };
 const damage=/^01_damage_(\d+)$/.exec(name);
 const label=name.startsWith('10_extra_')?'特殊 '+name.slice(9):damage?'受击 '+damage[1]:labels[name];
 return label?label+' · '+name:name;
}

async function leaderJSON(op,params={}){
 const response=await fetch(op+'?'+new URLSearchParams(params));
 const data=await response.json();
 if(!response.ok)throw Error(data.error||'主战者资源读取失败');
 return data;
}

function leaderAssetURL(info,name,draft){
 return draft?'leader-draft?'+new URLSearchParams({revision:info.revision,draft,name}):
  'leader-file?'+new URLSearchParams({revision:info.revision,name});
}

async function leaderPost(op,body){
 const response=await fetch(op,{method:'POST',body:JSON.stringify(body)});
 if(!response.ok)throw Error(await response.text());
 return response.json();
}

function leaderGeometry(atlas,data){
 const geometry=new Map(atlas.regions.map(region=>[region,[]]));
 const seen=new Map();
 for(const skin of data.skins){
  for(const {attachment} of skin.getAttachments()){
   const regions=attachment.sequence?.regions||[attachment.region];
   if(!seen.has(attachment))seen.set(attachment,new Set());
   const visited=seen.get(attachment);
   for(const region of regions){
    if(!geometry.has(region)||visited.has(region))continue;
    visited.add(region);
    const points=geometry.get(region);
    if(attachment.triangles){
     const mesh=new spine.MeshAttachment(attachment.name);
     mesh.region=region;mesh.regionUVs=attachment.regionUVs;mesh.updateRegion();
     for(const index of attachment.triangles){
      points.push(mesh.uvs[index*2]*region.page.width,mesh.uvs[index*2+1]*region.page.height);
     }
    }else{
     const x=region.x,y=region.y,quarterTurn=region.degrees===90||region.degrees===270;
     const right=x+(quarterTurn?region.height:region.width);
     const bottom=y+(quarterTurn?region.width:region.height);
     points.push(x,y,right,y,right,bottom,x,y,right,bottom,x,bottom);
    }
   }
  }
 }
 return Object.fromEntries([...geometry].map(([region,points])=>[region.name,points]));
}

async function leaderManifest(info,scene){
 if(info.error)throw Error(info.error);
 const layer=info.layers[0];
 const read=async name=>{
  const response=await fetch(leaderAssetURL(info,name));
  if(!response.ok)throw Error('读取部件资源失败');
  return response;
 };
 const [text,bytes]=await Promise.all([read(layer.atlas).then(r=>r.text()),
  read(layer.skeleton).then(r=>r.arrayBuffer())]);
 const atlas=new spine.TextureAtlas(text);
 const reader=new spine.SkeletonBinary(new spine.AtlasAttachmentLoader(atlas));
 const data=reader.readSkeletonData(new Uint8Array(bytes));
 return leaderPost('leader-geometry',{scene,revision:info.revision,geometry:leaderGeometry(atlas,data)});
}

async function leaderDownload(url,name){
 const response=await fetch(url);
 if(!response.ok)throw Error((await response.json()).error);
 const object=URL.createObjectURL(await response.blob());
 const link=document.createElement('a');
 link.href=object;link.download=name;
 document.body.append(link);link.click();link.remove();
 setTimeout(()=>URL.revokeObjectURL(object),30000);
}

function leaderPngURL(scene,revision,name){
 return 'leader-png?'+new URLSearchParams({scene,revision,name});
}

async function leaderSaveFolder(parent,manifests){
 const suffix=new Date().toISOString().replace(/[:.]/g,'-')+'-'+crypto.randomUUID().slice(0,8);
 const folder=await parent.getDirectoryHandle(manifests[0].leader+'-主战者-PNG-'+suffix,{create:true});
 async function save(directory,name,data){
  const file=await directory.getFileHandle(name,{create:true});
  const writer=await file.createWritable();
  await writer.write(data);
  await writer.close();
 }
 for(const manifest of manifests){
  const scene=await folder.getDirectoryHandle(manifest.scene,{create:true});
  const parts=await scene.getDirectoryHandle('parts',{create:true});
  for(let offset=0;offset<manifest.parts.length;offset+=6){
   await Promise.all(manifest.parts.slice(offset,offset+6).map(async part=>{
    const response=await fetch(leaderPngURL(manifest.scene,manifest.revision,part.file));
    if(!response.ok)throw Error('无法导出 '+part.names[0]);
    await save(parts,part.file,await response.blob());
   }));
  }
 }
 const scenes=Object.fromEntries(manifests.map(current=>[current.scene,current]));
 await save(folder,'manifest.json',JSON.stringify({version:1,leader:manifests[0].leader,scenes},null,2));
 return folder.name;
}

function leaderBase64(file){
 return new Promise((resolve,reject)=>{
  const reader=new FileReader();
  reader.onload=()=>resolve(reader.result.split(',')[1]);
  reader.onerror=()=>reject(Error('无法读取 '+file.name));
  reader.readAsDataURL(file);
 });
}

function setLeaderAction(player,animation){
 if(animation.duration){
  player.setAnimation(animation.name,true);
  return;
 }
 // Empty tracks such as the 1223 background idle have no bounds for auto-framing.
 const viewport=player.config.viewport;
 const previous=player.currentViewport;
 Object.assign(viewport,{x:previous.x??-500,y:previous.y??-300,
  width:previous.width||1000,height:previous.height||600});
 try{player.setAnimation(animation.name,true)}
 finally{for(const key of ['x','y','width','height'])delete viewport[key]}
}

function applyLeaderView(player,view){
 const camera=player.sceneRenderer.camera,baseZoom=camera.zoom;
 camera.position.x+=view.x*player.canvas.width*baseZoom;
 camera.position.y+=view.y*player.canvas.height*baseZoom;
 camera.zoom=baseZoom/view.zoom;
}

const leaderSessions=new Map(), leaderIndex=new Map();
const leaderSearchState={query:'',top:0},sourceSearchState={query:''};
function leaderCard(item){
 const button=document.createElement('button'),img=new Image(),label=document.createElement('strong');
 img.loading='lazy';img.alt=item.name;
 img.onerror=()=>{img.replaceWith(Object.assign(document.createElement('span'),{textContent:item.name}))};
 img.src='leader-portrait?'+new URLSearchParams({id:item.id,v:item.version});
 label.textContent=item.name+' · '+item.id;
 const a=item.available;
 button.append(img,label,(!a.battle&&!a.vs?'仅有语音 · ':'')+
  ['battle','vs','voice'].filter(k=>!a[k]).map(k=>'缺'+({battle:'对战',vs:'VS',voice:'语音'})[k]).join(' / '));
 return button;
}
function leaderCatalog(parent,items,state,choose){
 parent.innerHTML='<input type="search" placeholder="搜索名称或编号"><p role="status"></p><div class="lc-grid"></div>';
 const input=parent.querySelector('input'),grid=parent.querySelector('div');
 input.value=state.query;
 (input.oninput=()=>{
  state.query=input.value;
  const rows=items.filter(x=>(x.name+' '+x.id).toLowerCase().includes(input.value.trim().toLowerCase()));
  parent.querySelector('p').textContent=!items.length?'本机没有可选资源，请先在游戏内下载。':
   rows.length?'本机已下载资源 · '+rows.length+' / '+items.length+'　不代表账号拥有情况':'没有匹配的主战者，请更换名称或编号。';
  grid.replaceChildren(...rows.map(row=>{
   const card=leaderCard(row);card.onclick=()=>choose(row);return card;
  }));
 })();
}
async function openLeaders(){
 disposeLeaderPreview();disposeHomePreview();main.onpointerdown=null;view='leader';
 main.innerHTML='<h1>主战者</h1><section>正在读取主战者目录…</section>';
 const parent=main.querySelector('section');
 try{
  const rows=await leaderJSON('leader-list');
  if(!parent.isConnected)return;
  leaderCatalog(parent,rows,leaderSearchState,item=>{
   leaderSearchState.top=window.scrollY;openLeaderDetail(item,rows);
  });
  window.scrollTo(0,leaderSearchState.top);
 }catch(error){parent.textContent=error.message}
}
function leaderDiff(target,source){
 const a=target.available,b=source.available;
 const lines=[
  a.battle&&b.battle?'对战主体 · 骨骼、动作、图集与全部对应贴图成组替换':a.battle?'来源缺对战主体，保留当前对战':'当前缺对战主体，跳过来源对战',
  a.vs&&b.vs?'VS 登场 · 同步一号位与二号位':a.vs?'来源没有 VS 资源，保留当前主战者的 VS 登场':b.vs?'当前主战者没有 VS 登场，跳过来源的 VS 资源':'双方均无 VS，不生成 VS 候选',
  !(a.battle&&b.battle)?'无共同对战场景，保留目标语音和字幕':a.voice&&b.voice?'日语配音 · 默认同步明确匹配项，保留目标调用标识及未匹配项，跳过多余来源。逐条映射待核对':a.voice?'来源缺语音，保留当前配音':'当前缺语音，跳过来源配音',
  '独立背景、进化特效和未适配静态资源均保留当前版本。'
 ];
 const common=Object.keys(a).some(k=>a[k]&&b[k]);
 if(!common)lines.push('无共有可用内容，请下载缺包或选择其他来源。');
 return {lines,common};
}
function leaderActionParts(key,data,animation,skin,groups){
 if(!leaderIndex.has(key)){
  const skeleton=new spine.Skeleton(data),used=new Set(),times=new Set([0,animation.duration]);
  if(skin)skeleton.setSkin(skin);
  for(const timeline of animation.timelines){
   const frames=timeline.frames,stride=timeline.getFrameEntries();
   for(let i=0;i<frames.length;i+=stride){
    times.add(frames[i]);
    if(timeline instanceof spine.SequenceTimeline){
     const delay=frames[i+2],end=frames[i+stride]??animation.duration;
     if(delay>0)for(let j=1;j<=10000&&frames[i]+j*delay<end;j++)times.add(frames[i]+j*delay);
    }
   }
  }
  let last=0;
  function collect(t){
   skeleton.setToSetupPose();
   animation.apply(skeleton,-1,t,false,[],1,spine.MixBlend.setup,spine.MixDirection.mixIn);
   for(const slot of skeleton.slots){
    const a=slot.getAttachment();
    if(!a||!slot.bone.active||slot.color.a<=0||a.color?.a===0)continue;
    const seq=a.sequence;
    const region=seq?seq.regions[slot.sequenceIndex<0?seq.setupIndex:Math.min(slot.sequenceIndex,seq.regions.length-1)]:a.region;
    if(region)used.add(region.name);
   }
  }
  skeleton.updateCache();
  for(const t of [...times].sort((a,b)=>a-b)){
   if(t>last)collect((last+t)/2);
   collect(t);last=t;
  }
  leaderIndex.set(key,used);
 }
 return groups.filter(g=>g.names.some(n=>leaderIndex.get(key).has(n)));
}

async function openLeaderDetail(target,entries,notice=""){
 disposeLeaderPreview();window.scrollTo(0,0);
 const targetId=target.id;
 let sourceId=null;
 main.innerHTML=`<div class="bar"><button id="leaderBack">‹ 总览</button><h1 id="leaderTitle"></h1>
 <strong>详细编辑</strong><button id="leaderReplace">替换为</button><button id="leaderCustom">导入自制角色</button><button id="leaderActionsExport">导出目标动作清单</button><button id="leaderProjectSave">保存项目</button><button id="leaderProjectOpen">打开项目</button></div>
 <dialog id="leaderSource"></dialog>
 <p id="leaderStatus" role="status"></p>
 <div class="lc-edit">
 <aside id="leaderActions"></aside>
 <section><div class="home-preview" id="leaderPreview"></div>
 <button id="leaderSpeaker" class="lc-speaker" title="当前动作语音与字幕">🔊</button><button class="lc-gear" disabled title="骨骼动画编辑 · 待开放">⚙ 待开放</button>
 <div class="lc-track"><input type="range" min="0" step="any" disabled id="leaderSeek"><small id="leaderTime"></small>
 <button id="leaderPause" disabled>暂停</button><button id="leaderStep" disabled>前进一帧</button>
 <button id="leaderResetView" disabled>重置视角</button></div></section>
 <aside><strong>图集部件</strong> <input id="leaderPartSearch" placeholder="查找部件">
 <small id="leaderPartCount"></small><div id="leaderParts"></div></aside></div>
 <dialog id="leaderPartDetail"></dialog>
 <p id="leaderPickStatus" role="status"></p>
 <div class="bar" id="leaderPngTools" hidden>
 <button id="leaderExportFolder">批量导出贴图</button>
 <button id="leaderExportVoice">批量导出语音</button>
 <button id="leaderImportFolder">批量导入贴图</button>
 <button id="leaderImportVoice">批量导入语音</button>
 <input id="leaderVoiceFolder" type="file" webkitdirectory hidden>
 <label title="导入时识别与画布边缘连通的近黑色背景"><input id="leaderRemoveBlack" type="checkbox"> 智能消除黑底</label>
 <label title="尺寸不符时等比缩放，居中补透明边"><input id="leaderScaleToFit" type="checkbox"> 智能缩放</label>
 <label><input id="leaderFrame" type="checkbox"> 主战者框预览</label>
 <span class="lc-frame-picker"><button id="leaderFramePicker" hidden>替换贴图 ▾</button><div id="leaderFrameMenu" class="lc-frame-menu" hidden></div></span>
 <input id="leaderFrameInput" type="file" accept="image/png,.png" hidden>
 <span id="leaderPositionTools" hidden><label>水平 <input id="leaderPositionX" type="range" min="-1" max="1" step="0.005"><input id="leaderPositionXNumber" type="number" min="-5" max="5" step="0.005"></label>
 <label>垂直 <input id="leaderPositionY" type="range" min="-1" max="1" step="0.005"><input id="leaderPositionYNumber" type="number" min="-5" max="5" step="0.005"></label>
 <button id="leaderPositionReset">恢复已应用位置</button><small id="leaderFrameStatus">框为对战布局参考，透视与遮罩以实机为准。位置单位为 Unity 单位。</small></span>
 <label><input id="leaderOriginal" type="checkbox" disabled> 查看原图</label>
 <input id="leaderFolderInput" type="file" webkitdirectory hidden>
 <input id="leaderPngInput" type="file" accept="image/png,.png" hidden>
 </div><p id="leaderPngStatus" role="status" hidden></p>
 <div id="leaderImportReview" hidden></div>
 <dialog class="leader-voice-panel" id="leaderVoicePanel">
 <h3>动作语音 · 日语</h3><div id="leaderVoice"></div>
 <div id="leaderSubtitle" aria-live="polite"></div></dialog>
 <details id="leaderDraftList" hidden><summary></summary><ul></ul></details>
 <details><summary>资源信息</summary><pre id="leaderInfo"></pre></details>
 <p id="leaderCopyStatus" role="status"></p>
 <div class="bar"><button id="leaderCopyRestore">还原主战者整套备份</button><button id="leaderSkinBuild">生成并回读整套候选</button><span id="leaderSummary"></span>
 <button id="leaderDiscard">放弃修改</button><button id="leaderCopyApply">备份并应用</button></div>`;
 const el=id=>main.querySelector('#leader'+id);
 const status=el('Status'),choice={value:String(targetId)},scene={value:''},layer={value:0};
 const host=el('Preview'),action={value:''},pause=el('Pause'),step=el('Step');
 const resetView=el('ResetView');
 const partSearch=el('PartSearch'),parts=el('Parts'),partDetail=el('PartDetail');
 const pngStatus=el('PngStatus'),pngTools=el('PngTools'),original=el('Original');
 const removeBlack=el('RemoveBlack'),scaleToFit=el('ScaleToFit');
 const review=el('ImportReview'),draftList=el('DraftList'),pickStatus=el('PickStatus');
 const sample=document.createElement('canvas');
 sample.width=sample.height=2;
 const sampleContext=sample.getContext('2d',{willReadFrequently:true});
 sampleContext.imageSmoothingEnabled=false;
 const manifests=new Map();
 let info=null,groups=[],selected=null,busy=false;
 let lastPick=null,reviewRequest=null;
 let previewView={x:0,y:0,zoom:1},drag=null,suppressPick=false;
 let copyState=null;

 const option=(label,value)=>new Option(label,value);
 const active=generation=>leaderGeneration===generation&&host.isConnected;
 const draftKey=(current,mode)=>current.revision+':'+mode;
 const availability=()=>entries.find(entry=>String(entry.id)===choice.value)?.available;
 const imageScenes=()=>['battle','vs'].filter(mode=>availability()?.[mode]);
 const writeToolsAvailable=()=>host.isConnected&&imageScenes().includes(scene.value)&&Number(layer.value)===0;
 const toolsAvailable=()=>!(session.replacement&&!session.replacement.built)&&writeToolsAvailable()&&!!info?.layers&&!info?.editError;
 const workspaceKey=JSON.stringify([target.server,target.scope,targetId,target.version]);
 if(!leaderSessions.has(workspaceKey))leaderSessions.set(workspaceKey,{
  stagedScenes:new Map(),voiceDrafts:new Map(),drafts:new Map(),pending:new Map(),hidden:new Map()
 });
 const session=leaderSessions.get(workspaceKey);
 const {stagedScenes,voiceDrafts,drafts,pending,hidden}=session;
 const subtitleDrafts=session.subtitleDrafts??=new Map();
 const dirty=()=>subtitleDrafts.size+stagedScenes.size+voiceDrafts.size+(session.position?1:0)+(session.replacement?1:0)+(session.frame?1:0);
 let actionCatalogReady=false;
 const subtitleMap=names=>leaderSubtitleMap(targetId,target.subtitles,names);
 let subtitles=subtitleMap([]);
 let voice=null,allGroups=[],wanted='',resumePart=false;
 el('Title').textContent=target.name+' · '+targetId;
 el('Back').onclick=()=>{if(!busy)openLeaders()};
 const dialog=el('Source');
 el('Speaker').onclick=()=>{
  if(busy||session.encoding)return;
  const box=el('VoicePanel');
  pop(box,()=>voice?.stop());
 };

 async function customInspect(snapshot){
  const scenes={},lines=[],details=[];
  for(const [mode,source] of Object.entries(snapshot.scenes)){
   const {data,atlas}=await leaderReadSkeleton(source);
   if(!data.version?.startsWith('4.2.'))throw Error(mode+' 需要 Spine 4.2 二进制骨骼，实际为 '+data.version);
   if(!data.bones.length||!data.animations.length)throw Error(mode+' 没有骨骼或可播放动作');
   for(const r of atlas.regions)if(r.x<0||r.y<0||r.x+(r.degrees===90?r.height:r.width)>r.page.width||r.y+(r.degrees===90?r.width:r.height)>r.page.height)throw Error(mode+' 部件越界 '+r.name);
   if(!availability()?.[mode]){lines.push(mode+' · 目标没有该场景，跳过作品内容');continue}
   const targetInfo=await leaderJSON('leader-open',{id:targetId,scene:mode});
   if(targetInfo.error)throw Error(mode+' 目标无法解析：'+targetInfo.error);
   const targetData=(await leaderReadSkeleton(targetInfo)).data;
   const missing=targetData.animations.filter(a=>!data.findAnimation(a.name)).map(a=>a.name);
   const missingSkin=(targetData.findSkin('JP')||targetData.defaultSkin)?.name;
   const targetEvents=targetData.events.filter(e=>isJapaneseLeaderEvent(e.name,targetId)).map(e=>e.name);
   lines.push(mode+' · '+data.bones.length+' 根骨骼，'+data.animations.length+' 个动作，'+atlas.pages.length+' 页，'+atlas.regions.length+' 个区域');
   if(missing.length)lines.push(mode+' · 未完成目标动作 '+missing.join('、')+'。可预览已有动作，禁止游戏提交。');
   if(missingSkin&&!data.findSkin(missingSkin))lines.push(mode+' · 缺少目标皮肤 '+missingSkin+'，预览使用作品默认皮肤，禁止游戏提交。');
   const preview={...source,layers:[source.layers[0],...targetInfo.layers.slice(1).map(layer=>({...layer,origin:targetInfo}))]};
   for(const key of ['position','positionScale','appliedPosition'])preview[key]=targetInfo[key];
   scenes[mode]={preview,target:targetInfo,targetEvents,matched:data.events.map(e=>e.name).filter(n=>targetEvents.includes(n))};
   details.push({scene:mode,missingActions:missing,skins:data.skins.map(s=>s.name),events:data.events.map(e=>e.name)});
  }
  if(!Object.keys(scenes).length)throw Error('作品与目标没有共有可预览场景');
  lines.push('未提供的场景保留目标当前版本。独立背景、配音、字幕、头像和特效保留目标。请生成候选并回读后再备份应用。');
  return {custom:true,snapshotId:snapshot.revision,sourceId:targetId,sourceName:snapshot.name,scenes,lines,details};
 }
 async function projectTask(run){
  if(busy||session.encoding)return;
  busy=true;syncTools();
  try{await run()}catch(e){el('CopyStatus').textContent=e.message}
  finally{busy=false;syncTools()}
 }
 async function useReplacement(replacement,edits=[]){
  if(dirty()&&!await nativeConfirm('新作品已解析，替换当前未应用的草稿？'))return;
  if(!host.isConnected)return;
  clearDraft();session.replacement=replacement;
  for(const [key,value] of edits)subtitleDrafts.set(key,value);
  openLeaderDetail(target,entries,'正在预览 '+replacement.sourceName+' · 目标 '+targetId+'；未修改游戏文件');
 }
 el('Custom').onclick=()=>projectTask(async()=>{
  const result=await window.pywebview.api.import_leader_custom(targetId);
  if(result.cancelled)return;
  if(result.error)throw Error(result.error);
  const replacement=await customInspect(result);
  if(!host.isConnected)return;
  const box=el('Source');box.replaceChildren();
  const title=document.createElement('h2');title.textContent='自制作品检查 · '+result.name;
  const body=document.createElement('p');body.textContent=replacement.lines.join('\n');body.style.whiteSpace='pre-wrap';
  const confirm=document.createElement('button'),cancel=document.createElement('button');confirm.textContent='确认并预览';cancel.textContent='取消';
  confirm.onclick=()=>{box.close();useReplacement(replacement)};cancel.onclick=()=>box.close();
  box.append(title,body,confirm,cancel);pop(box);
 });
 el('ActionsExport').onclick=()=>projectTask(async()=>{
  const scenes={};let map=subtitleMap([]);
  for(const mode of imageScenes()){
   const info=await leaderJSON('leader-open',{id:targetId,scene:mode});
   const data=(await leaderReadSkeleton(info)).data;
   if(mode==='battle')map=subtitleMap(data.animations.map(a=>a.name));
   scenes[mode]={spineVersion:data.version,skins:data.skins.map(s=>s.name),bones:data.bones.map(b=>b.name),slots:data.slots.map(s=>s.name),actions:data.animations.map(a=>leaderActionRecord(mode,a,map))};
  }
  const result=await window.pywebview.api.save_leader_actions(JSON.stringify({schema:'leader-actions/v2',targetId,server:target.server,resourceVersion:target.version,scenes,orphanSubtitles:map.orphans},null,2),targetId);
  if(result.error)throw Error(result.error);
  el('CopyStatus').textContent=result.cancelled?'已取消导出':'已导出 '+result.path;
 });
 el('ProjectSave').onclick=()=>projectTask(async()=>{
  const replacement=session.replacement;
  const source=!replacement?{kind:'subtitles'}:replacement.custom?{kind:'custom',snapshotId:replacement.snapshotId}:{kind:'installed',leaderId:replacement.sourceId,version:replacement.report.sourceVersion};
  const result=await window.pywebview.api.save_leader_project({targetId,targetVersion:target.version,name:replacement?targetId+' ← '+replacement.sourceName:targetId+' 字幕草稿',scenes:Object.keys(replacement?.scenes||{}),source,subtitleVersion:replacement?.subtitlePlan?.version,subtitles:Object.fromEntries(subtitleDrafts)});
  if(result.error)throw Error(result.error);
  el('CopyStatus').textContent='已保存项目 '+result.name+'（'+result.id+'）';
 });
 el('ProjectOpen').onclick=()=>projectTask(async()=>{
  const projects=await window.pywebview.api.list_leader_projects(targetId);
  const box=el('Source');box.innerHTML='<h2>打开本地项目</h2>';
  if(!projects.length)box.append('此角色尚无已保存项目。');
  for(const project of projects){
   const button=document.createElement('button');button.textContent=project.name+' · '+project.id.slice(0,8);
   button.onclick=async()=>{
    button.disabled=true;
    try{
     const saved=await window.pywebview.api.load_leader_project(project.id);
     if(saved.error)throw Error(saved.error);
     if(saved.targetId!==targetId)throw Error('项目属于其他目标');
     const edits=Object.entries(saved.subtitles||{});
     for(const [key,value] of edits){
      if(value.scope!==target.scope||value.server!==target.server||value.master!==target.master||saved.targetVersion!==target.version||target.subtitles[key]!==value.before)
       throw Error(key+' 版本或原文不符。原文：'+value.before+'；现值：'+target.subtitles[key]+'；草稿：'+value.after);
     }
     if(saved.source.kind==='subtitles'){
      if(subtitleDrafts.size&&!await nativeConfirm('用项目中的字幕替换当前字幕草稿？'))return;
      box.close();subtitleDrafts.clear();
      for(const [key,value] of edits)subtitleDrafts.set(key,value);
      openLeaderDetail(target,entries,'已打开字幕草稿');return;
     }
     let replacement;
     if(saved.source.kind==='custom')replacement=await customInspect(saved.snapshot);
     else{
      const source=entries.find(e=>e.id===saved.source.leaderId);
      if(!source||source.version!==saved.source.version)throw Error('来源资源版本已变化，请重新选择');
      replacement=await leaderInspect(target,source);
      if(saved.subtitleVersion&&saved.subtitleVersion!==replacement.subtitlePlan?.version)throw Error('项目中的字幕版本已变化，请重新核对来源和目标');
      if(replacement.blocked.length)throw Error(replacement.blocked.join('\n'));
     }
     box.close();await useReplacement(replacement,edits);
    }catch(e){el('CopyStatus').textContent=e.message;button.title=e.message;button.disabled=false;box.append(Object.assign(document.createElement('p'),{textContent:e.message}))}
   };
   box.append(button);
  }
  const close=document.createElement('button');close.textContent='关闭';close.onclick=()=>box.close();box.append(close);pop(box);
 });

 function pop(box,resume){
  const player=leaderPlayer,playing=player&&!player.paused;
  player?.pause();voice?.stop();
  box.onclose=()=>{
   if(box.isConnected&&leaderPlayer?.skeleton&&((playing&&player===leaderPlayer)||(player!==leaderPlayer&&pause.textContent==='暂停')))leaderPlayer.play();
   resume?.();
  };
  box.onclick=e=>{
   const r=box.getBoundingClientRect();
   if(e.target===box&&(e.clientX<r.left||e.clientX>r.right||e.clientY<r.top||e.clientY>r.bottom))box.close();
  };
  box.showModal();
 }
 function chooseSource(){
  dialog.innerHTML='<div class="bar"><h2>替换为 · 选择来源皮肤</h2><button>取消</button></div><section></section>';
  dialog.querySelector('button').onclick=()=>dialog.close();
  leaderCatalog(dialog.querySelector('section'),entries.filter(i=>i.id!==targetId),sourceSearchState,async source=>{
   sourceId=source.id;
   const diff=leaderDiff(target,source);
   dialog.innerHTML='<h2>资源差异 · 骨骼、动作与配音检查</h2><div class="lc-pair"><div>当前主战者</div>替换为<div>来源皮肤</div></div><ul></ul><p>正在解析双方骨骼、图集、全部页面和事件…</p><div class="bar"><button>重新选择</button><button>取消</button><button>确认并返回</button></div>';
   dialog.querySelectorAll('.lc-pair div').forEach((node,i)=>{
    const card=leaderCard(i?source:target);card.disabled=true;node.append(card);
   });
   dialog.querySelector('ul').append(...diff.lines.map(textContent=>Object.assign(document.createElement('li'),{textContent})));
   const [back,cancel,confirm]=dialog.querySelectorAll('.bar button');
   back.onclick=chooseSource;cancel.onclick=()=>dialog.close();confirm.disabled=!diff.common;
   confirm.disabled=true;
   try{
    const inspected=await leaderInspect(target,source);
    if(!dialog.open||sourceId!==source.id)return;
    const list=dialog.querySelector('ul');
    for(const textContent of [...inspected.lines,...inspected.blocked])list.append(Object.assign(document.createElement('li'),{textContent}));
    const more=document.createElement('details'),summary=document.createElement('summary'),pre=document.createElement('pre');summary.textContent='完整动作、事件和挂点差异';pre.textContent=JSON.stringify(inspected.details,null,2);pre.style.cssText='white-space:pre-wrap;overflow-wrap:anywhere';more.append(summary,pre);dialog.querySelector('ul').after(more);
    dialog.querySelector('p').textContent='预览会切换真实骨骼、图集及全部贴图。来源只读，候选回读通过后可继续编辑并备份应用。';
    confirm.disabled=!!inspected.blocked.length||!Object.keys(inspected.scenes).length;
    confirm.textContent='确认并预览';
    confirm.onclick=async()=>{
     confirm.disabled=true;
     try{
      const rows=await leaderJSON('leader-list');
      if(rows.find(r=>r.id===targetId)?.version!==inspected.report.targetVersion||rows.find(r=>r.id===source.id)?.version!==inspected.report.sourceVersion)throw Error('资源版本已变化，请重新选择');
      const edits=await leaderSubtitleDrafts(target,inspected.subtitlePlan,nativeConfirm);
      if(!edits){confirm.disabled=false;return}
      if(!dialog.open||sourceId!==source.id)return;
      subtitleDrafts.clear();
      for(const [key,edit] of edits)subtitleDrafts.set(key,edit);
      session.replacement=inspected;session.compare=false;session.pose=null;
      dialog.close();openLeaderDetail(target,entries,'整套预览 · '+source.name+' → '+target.name+'；游戏文件未修改');
     }catch(e){dialog.querySelector('p').textContent=e.message}
    };
   }catch(e){if(dialog.open&&sourceId===source.id)dialog.querySelector('p').textContent=e.message}
   dialog.scrollTop=0;
  });
 }
 el('Replace').onclick=()=>{
  if(dirty()){
   dialog.innerHTML='<p>当前主战者有未应用的改动，请先应用或放弃，再选择来源。</p><div class="bar"><button>备份并应用</button><button>放弃修改</button><button>取消</button></div>';
   const [apply,discard,cancel]=dialog.querySelectorAll('button');
   apply.onclick=()=>{dialog.close();el('CopyApply').click()};
   discard.onclick=()=>{dialog.close();el('Discard').click()};
   cancel.onclick=()=>dialog.close();
  }else chooseSource();
  pop(dialog,()=>{sourceId=null});
 };
 function syncTools(){
  if(!host.isConnected)return;
  const visible=toolsAvailable(),draft=visible&&drafts.get(draftKey(info,scene.value));
  const modes=imageScenes();
  pngTools.hidden=pngStatus.hidden=false;
  const hasCopy=visible&&copyState?.scenes[scene.value]?.preview;
  original.disabled=busy||!(draft||hasCopy||session.replacement);
  if(session.replacement||copyState?.scenes[scene.value]?.preview)original.checked=!!session.compare;
  for(const id of ['Back','Replace','Custom','ActionsExport','ProjectSave','ProjectOpen'])el(id).disabled=busy||session.encoding;
  el('Discard').disabled=busy||session.encoding||!dirty();
  el('CopyApply').disabled=busy||session.encoding||!dirty()||!!(session.replacement&&!session.replacement.built);
  el('SkinBuild').hidden=!session.replacement;el('SkinBuild').disabled=busy||session.encoding||!!session.replacement?.built;
  el('ProjectSave').disabled=busy||(!session.replacement&&!subtitleDrafts.size);
  el('Summary').textContent=[...stagedScenes.keys()].map(k=>k==='battle'?'对战贴图':'VS 贴图')
   .concat(subtitleDrafts.size?['字幕 × '+subtitleDrafts.size]:[]).concat(voiceDrafts.size?['配音 × '+voiceDrafts.size]:[]).concat(session.position?['主战者位置']:[]).concat(session.frame?[session.frame.common?'公共框（影响所有共用角色）':'主战者框贴图']:[]).concat(session.replacement?[session.replacement.built?'整套候选（回读通过）':'整套预览（待生成候选）']:[]).join(' · ')||'暂无改动';
  el('FramePicker').disabled=busy||session.encoding;el('FrameInput').disabled=busy||session.encoding;
  el('CopyRestore').disabled=busy||!!dirty()||!restoreModes().length;
  el('Actions').inert=busy||!!session.encoding;
  el('PngTools').inert=!!session.encoding;
  el('PositionTools').inert=busy||!!session.encoding||!!session.replacement;
  parts.inert=busy;
  if(partDetail.open)partDetail.querySelectorAll('button').forEach(b=>b.disabled=busy);
  el('VoicePanel').inert=busy;
  el('ExportFolder').disabled=el('ImportFolder').disabled=busy||!actionCatalogReady||!imageScenes().length||!!(session.replacement&&!session.replacement.built);
  el('ExportVoice').disabled=el('ImportVoice').disabled=busy||!availability()?.voice||!!session.replacement;
  removeBlack.disabled=scaleToFit.disabled=busy;
  if(!draft&&!hasCopy&&!session.replacement)original.checked=false;
  draftList.hidden=!draft;
  if(draft){
   draftList.querySelector('summary').textContent='当前场景 '+draft.files.length+' 项预览改动';
   draftList.querySelector('ul').replaceChildren(...draft.names.map(names=>{
    const row=document.createElement('li'),button=document.createElement('button');
    button.textContent=names.join(' / ');
    button.onclick=()=>{
     const group=allGroups.find(item=>item.names.includes(names[0]));
     if(group&&leaderPlayer?.skeleton)selectGroup(group);
    };
    row.append(button);return row;
   }));
  }
 }

 async function pngTask(message,run){
  if(busy||session.encoding)return;
  if(session.compare&&(session.replacement||copyState?.scenes[scene.value]?.skin)){pngStatus.textContent='请先关闭原图对照，再编辑当前皮肤';return}
  busy=true;
  syncTools();pngStatus.textContent=message;
  try{await run()}
  catch(error){pngStatus.textContent=error.message;if(partDetail.open)partDetail.close()}
  finally{busy=false;syncTools()}
 }

 async function prep(mode,current){
  const source=current||loaded.get(mode)||await leaderJSON('leader-open',{id:choice.value,scene:mode});
  if(source.error)throw Error(source.error);
  const key=draftKey(source,mode);
  if(!manifests.has(key))manifests.set(key,leaderManifest(source,mode).catch(error=>{
   manifests.delete(key);throw error;
  }));
  return manifests.get(key);
 }

 function filename(manifest,group){
  const part=manifest.parts.find(item=>item.names.includes(group.names[0]));
  if(!part)throw Error('无法识别选中的部件');
  return part.file;
 }

 function clearReview(){
  review.hidden=true;review.replaceChildren();reviewRequest=null;
 }

 function showReview(issues,request){
  reviewRequest=request;
  review.hidden=false;review.replaceChildren();
  pngStatus.textContent='有 '+issues.length+' 项需要处理。当前预览未提交这批改动。';
  const fixes=[];
  let blocked=false;
  for(const issue of issues){
   const section=document.createElement('fieldset'),title=document.createElement('legend');
   title.textContent=issue.names.join(' / ');
   section.append(title);
   if(issue.kind==='invalid'){
    const message=document.createElement('p');
    message.textContent=issue.message;section.append(message);blocked=true;
   }else if(issue.kind==='bounds'){
    const image=document.createElement('img'),label=document.createElement('label');
    const crop=document.createElement('input');crop.type='checkbox';
    image.src='data:image/png;base64,'+issue.image;
    image.alt='红色标出 '+issue.count+' 个越界像素';
    label.append(crop,' 裁至可显示区域并预览（'+issue.count+' 个红色像素）');
    section.append(image,label);
    fixes.push(()=>crop.checked?{path:issue.path,rule:{crop:true}}:null);
   }else{
    const label=document.createElement('label'),select=document.createElement('select');
    select.replaceChildren(option('请选择保留哪一版',''),option('保留当前预览','keep'),
     option('使用文件夹版本','use'));
    label.append('当前预览与文件夹中的 PNG 都有改动 ',select);section.append(label);
    fixes.push(()=>select.value?{path:issue.path,rule:{conflict:select.value}}:null);
   }
   review.append(section);
  }
  const cancel=document.createElement('button');
  cancel.textContent='关闭检查结果';
  cancel.onclick=()=>{clearReview();pngStatus.textContent='已关闭检查结果。'};
  review.append(cancel);
  if(blocked)return;
  const apply=document.createElement('button');
  apply.textContent='按所选方式预览';
  apply.onclick=()=>pngTask('正在核对处理结果…',async()=>{
   if(reviewRequest!==request)return;
   const decisions=fixes.map(fix=>fix());
   if(decisions.some(decision=>!decision)){pngStatus.textContent='请先处理每一项提示。';return}
   const resolutions={...request.resolutions};
   for(const {path,rule} of decisions)resolutions[path]={...resolutions[path],...rule};
   await submitPng({...request,resolutions});
  });
  review.append(apply);
 }

 async function submitPng(request){
  const {prepared,files,manifest,remove,resolutions}=request;
  const previous={},revisions={};
  for(const [mode,current] of Object.entries(prepared)){
   revisions[mode]=current.revision;
   Object.assign(previous,pending.get(draftKey(current,mode)));
  }
  const result=await leaderPost('leader-import',{revisions,files,previous,manifest,remove,resolutions,
   removeBlack:request.removeBlack,scaleToFit:request.scaleToFit});
  if(result.issues.length){
   if(partDetail.open)partDetail.close();
   if(toolsAvailable())showReview(result.issues,request);
   return;
  }
  clearReview();

  let affected=0,refresh=false;
  for(const [mode,current] of Object.entries(prepared)){
   const key=draftKey(current,mode),draft=result.drafts[mode],old=drafts.get(key);
   for(const part of current.parts){
    const path=mode+'/parts/'+part.file;
    if(files[path]&&!result.kept.includes(path))hidden.delete(JSON.stringify([current.revision,mode,part.names]));
   }
   if(draft){
    stagedScenes.set(mode,{revision:current.revision,token:draft.token});
    drafts.set(key,draft);affected+=draft.files.length;
    pending.set(key,Object.fromEntries(draft.files.map(name=>{
     const path=mode+'/parts/'+name;
     const png=result.normalized[path]||(result.kept.includes(path)?previous[path]:files[path]||previous[path]);
     return [path,png];
    })));
   }else{
    stagedScenes.delete(mode);
    drafts.delete(key);pending.delete(key);
   }
   if(!!(draft||old)&&info?.revision===current.revision&&scene.value===mode&&toolsAvailable()){
    if(draft)original.checked=false;
    refresh=true;
   }
  }
  if(refresh)showLayer(true);
  syncTools();
  pngStatus.textContent=affected+' 项改动，'+result.unchanged+' 项原样'+
   (result.cleaned?'，已消除 '+result.cleaned+' 张 PNG 的黑底':'')+
   (result.scaled?'，已缩放 '+result.scaled+' 张 PNG':'')+
   (result.unknown.length?'，跳过 '+result.unknown.length+' 个无法识别的 PNG':'')+'。';
  if(result.unknown.length&&toolsAvailable()){
   const details=document.createElement('details'),title=document.createElement('summary'),list=document.createElement('ul');
   title.textContent='查看未识别的文件';
   for(const path of result.unknown){
    const item=document.createElement('li');item.textContent=path;list.append(item);
   }
   details.append(title,list);review.replaceChildren(details);review.hidden=false;
  }
 }

 async function importPngFiles(sourceFiles,prepared,manifest=null){
  const files={};
  clearReview();
  let bytes=0;
  for(const [path,file] of Object.entries(sourceFiles)){
   bytes+=file.size;
   if(bytes>65_000_000)throw Error('文件夹过大，请分批导入');
   files[path]=await leaderBase64(file);
  }
  await submitPng({files,prepared,manifest,removeBlack:removeBlack.checked,scaleToFit:scaleToFit.checked});
 }

 async function exportManifests(){
  const manifests=[await prep(scene.value,info)];
  for(const mode of imageScenes().filter(mode=>mode!==scene.value)){
   try{manifests.push(await prep(mode))}
   catch(error){return {manifests,skipped:mode==='battle'?'对战':'VS',reason:error.message}}
  }
  return {manifests};
 }
 async function exportSink(kind){
  if(window.pywebview?.api?.begin_leader_export){
   const r=await window.pywebview.api.begin_leader_export(targetId,kind);
   if(r.error)throw Error(r.error);
   if(r.cancelled)return null;
   return {name:r.path,save:async(path,blob)=>{
    const result=await window.pywebview.api.write_leader_export(r.token,path,await leaderBase64(blob));
    if(result.error)throw Error(result.error);
   }};
  }
  let parent;
  try{parent=await window.showDirectoryPicker({mode:'readwrite'})}
  catch(e){if(e.name==='AbortError')return null;throw e}
  const folder=await parent.getDirectoryHandle(targetId+'-'+kind+'-'+Date.now(),{create:true});
  return {name:folder.name,save:async(path,blob)=>{
   const parts=path.split('/');let d=folder;
   for(const part of parts.slice(0,-1))d=await d.getDirectoryHandle(part,{create:true});
   const f=await d.getFileHandle(parts.at(-1),{create:true}),writer=await f.createWritable();
   await writer.write(blob);await writer.close();
  }};
 }
 el('ExportFolder').onclick=()=>pngTask('请选择导出位置…',async()=>{
  const sink=await exportSink('贴图');if(!sink){pngStatus.textContent='已取消导出';return}
  const manifests=[],errors=[];
  for(const mode of imageScenes())try{manifests.push(await prep(mode))}catch(e){errors.push(mode+'：'+e.message)}
  for(const m of manifests)for(const part of m.parts){
   const path=m.scene+'/parts/'+part.file;
   const png=pending.get(draftKey({revision:m.revision},m.scene))?.[path];
   const response=await fetch(png?'data:image/png;base64,'+png:leaderPngURL(m.scene,m.revision,part.file));
   if(!response.ok)throw Error('读取失败 '+path);
   await sink.save(path,await response.blob());
  }
  await sink.save('manifest.json',new Blob([JSON.stringify({version:1,leader:targetId,scenes:Object.fromEntries(manifests.map(m=>[m.scene,m]))},null,2)]));
  pngStatus.textContent='已导出 '+manifests.reduce((n,m)=>n+m.parts.length,0)+' 组贴图到 '+sink.name+(errors.length?'。跳过 '+errors.join('；'):'');
 });
 const voiceRequest=async(mode,body={},binary=false)=>{
  const r=await fetch('leader-voice',{method:'POST',body:JSON.stringify({id:targetId,mode,...body})});
  if(!r.ok)throw Error(await r.text());return binary?r.blob():r.json();
 };
 async function voiceInventory(){
  const result=await voiceRequest('list',{events:session.events||[]});session.revision=result.revision;
  const byKey=new Map();
  for(const [event,item] of Object.entries({...result.events,...result.unlinked})){
   const key=item.key.join(':');
   if(!byKey.has(key))byKey.set(key,{key:item.key,events:[],file:'voice/'+key.replaceAll(':','_')+'.wav'});
   byKey.get(key).events.push(event);
  }
  return {...result,items:[...byKey.values()]};
 }
 el('ExportVoice').onclick=()=>pngTask('请选择语音导出位置…',async()=>{
  const sink=await exportSink('语音');if(!sink){pngStatus.textContent='已取消导出';return}
  const inv=await voiceInventory(),items=[];
  for(const item of inv.items){
   const draft=voiceDrafts.get(item.key.join(':'))?.draft;
   const wav=await voiceRequest(draft?'preview':'current',{revision:inv.revision,key:item.key,draft},true);
   await sink.save(item.file,wav);
   const bytes=await wav.arrayBuffer(),hash=await crypto.subtle.digest('SHA-256',bytes);
   items.push({...item,hash:[...new Uint8Array(hash)].map(b=>b.toString(16).padStart(2,'0')).join('')});
  }
  await sink.save('voice-manifest.json',new Blob([JSON.stringify({version:1,leader:targetId,server:target.server,revision:inv.revision,items},null,2)]));
  pngStatus.textContent='已导出 '+items.length+' 条 WAV 到 '+sink.name;
 });
 el('ImportVoice').onclick=()=>{el('VoiceFolder').value='';el('VoiceFolder').click()};
 el('VoiceFolder').onchange=e=>pngTask('正在核对并编码语音…',async()=>{
  const files=new Map([...e.target.files].map(f=>[f.webkitRelativePath.split('/').slice(1).join('/'),f]));
  const manifestFile=files.get('voice-manifest.json');
  if(!manifestFile)throw Error('请选择含 voice-manifest.json 的导出文件夹');
  const m=JSON.parse(await manifestFile.text()),inv=await voiceInventory();
  if(m.version!==1||m.leader!==targetId||m.server!==target.server||m.revision!==inv.revision)throw Error('语音清单角色、服务器或资源版本不符，请重新导出');
  const allowed=new Set(inv.items.map(i=>i.key.join(':'))),seen=new Set(),staged=[];
  let unchanged=0;
  const context=new AudioContext();
  try{
   for(const item of m.items){
    const key=item.key.join(':');
    if(!allowed.has(key)||seen.has(key))throw Error('语音清单包含未知或重复媒体');seen.add(key);
    const file=files.get(item.file);if(!file)throw Error('缺少语音 '+item.file);
    if(file.size>24000000)throw Error('单条语音超过 24 MB');
    const bytes=await file.arrayBuffer(),hash=await crypto.subtle.digest('SHA-256',bytes);
    if([...new Uint8Array(hash)].map(b=>b.toString(16).padStart(2,'0')).join('')===item.hash){unchanged++;continue}
    const audio=await context.decodeAudioData(bytes);
    if(audio.numberOfChannels>2||audio.duration>120)throw Error('语音须不超过 120 秒、双声道');
    const wav=await leaderBase64(voiceWav(audio,1));
    const r=await voiceRequest('encode',{revision:inv.revision,key:item.key,wav});
    staged.push([key,{key:item.key,draft:r.draft}]);
   }
  }finally{await context.close()}
  for(const [key,draft] of staged)voiceDrafts.set(key,draft);
  voice?.refresh();syncTools();pngStatus.textContent='语音 '+staged.length+' 条改动，'+unchanged+' 条原样。';
 });
 el('ImportFolder').onclick=()=>{const input=el('FolderInput');input.value='';input.click()};
 el('FolderInput').onchange=event=>pngTask('正在核对文件夹中的 PNG…',async()=>{
  const entries=[...event.target.files].map(file=>[file.webkitRelativePath.split('/').slice(1).join('/'),file]);
  if(!entries.length)return;
  const saved=entries.find(([path])=>path==='manifest.json');
  if(!saved)throw Error('请选中解压后含 manifest.json 的目录');
  const manifest=JSON.parse(await saved[1].text());
  const prepared={};
  for(const mode of ['battle','vs'])if(manifest.scenes?.[mode])prepared[mode]=await prep(mode);
  if(!Object.keys(prepared).length)throw Error('清单中没有对战或 VS 部件');
  const files=Object.fromEntries(entries.filter(([path])=>path.toLowerCase().endsWith('.png')));
  await importPngFiles(files,prepared,manifest);
 });
 original.onchange=()=>{
  if(!session.replacement&&!copyState?.scenes[scene.value]?.preview){showLayer(true);return}
  const track=leaderPlayer?.animationState?.getCurrent(0);
  session.pose={scene:scene.value,layer:+layer.value,action:action.value,progress:track?.animation.duration?track.getAnimationTime()/track.animation.duration:0,paused:!!leaderPlayer?.paused};
  session.compare=original.checked;openLeaderDetail(target,entries);
 };
 async function readWriteStatus(){
  const id=choice.value;
  const state=await leaderPost('leader-copy-status',{id});
  if(!host.isConnected||choice.value!==id)return;
  copyState=state;
  const issue=Object.values(state.scenes).find(item=>item.stale)||(state.frame?.stale?state.frame:null);
  el('CopyStatus').textContent=issue?(issue.reason||'游戏资源版本已变化。')+
   (issue.restoreAllowed&&issue.current!==issue.base?'。已修改的文件仍可还原。':''):
   state.recovered?'已恢复上次中断的提交。':'应用或还原前请完全退出游戏。';
 }
 function restoreModes(){
  const modes=Object.keys(copyState?.scenes||{}).filter(k=>{
   const item=copyState.scenes[k];return item.restoreAllowed&&item.current!==item.base;
  });
  if(target.subtitleApplied)modes.push('subtitles');
  if(copyState?.frame?.restoreAllowed&&copyState.frame.current!==copyState.frame.base)modes.push('frame');
  return modes;
 }
 function clearDraft(){
  for(const map of [subtitleDrafts,stagedScenes,voiceDrafts,drafts,pending,hidden])map.clear();
  session.position=null;session.frame=null;session.skinToken=null;session.replacement=null;session.compare=false;session.pose=null;
  frameImage.src='leader-frame?'+new URLSearchParams({id:targetId,v:target.version});el('FrameMenu').hidden=true;
  pngStatus.textContent='';
  original.checked=false;clearReview();
 }
 async function submit(restore){
  if(busy||session.encoding)return;
  busy=true;syncTools();
  try{
   const modes=restoreModes();
   const shared=restore?(modes.includes('frame')&&copyState.frame.common):session.frame?.common;
   const replacement=session.replacement,built=replacement?.built;
   const report=restore||!built?'':[
    Object.keys(built.previews).map(k=>k==='battle'?'对战':'VS').join('、')+'：替换骨骼、贴图与动画',
    '配音：同步 '+built.voiceReport.filter(r=>r.handling==='同步').length+' 条，未匹配项保留',
    '静态图：同步 '+built.staticReport.filter(r=>r.handling==='同步').length+' 项，保留 '+built.staticReport.filter(r=>r.handling!=='同步').length+' 项',
    leaderSubtitleSummary(replacement,subtitleDrafts)
   ].join('\n');
   if(!await nativeConfirm('请完全退出游戏。确定'+(restore?'从首次备份还原本主战者的对战、VS、配音、字幕、静态图片和框体':'备份并应用 '+el('Summary').textContent)+'？'+(shared?' 公共框的改动或还原会影响所有使用公共框的主战者。':'')+(report?'\n'+report:'')))return;
   el('CopyStatus').textContent='正在校验、备份并写入…';
   if(restore)await leaderPost('leader-skin-restore',{id:targetId});
   else if(session.replacement?.built)await leaderPost('leader-skin-apply',{id:targetId,subtitles:Object.fromEntries(subtitleDrafts),token:session.replacement.built.token,frame:session.frame?.token,drafts:Object.fromEntries(stagedScenes),sounds:voiceDrafts.size?{revision:session.revision,items:[...voiceDrafts.values()]}:null});
   else await leaderPost('leader-copy-submit',{id:targetId,subtitles:Object.fromEntries(subtitleDrafts),server:target.server,version:target.version,
    drafts:Object.fromEntries(stagedScenes),sounds:voiceDrafts.size?{revision:session.revision,items:[...voiceDrafts.values()]}:null,position:session.position,frame:session.frame?.token});
   if(targetId===1223&&(restore?modes.includes('battle'):(stagedScenes.has('battle')||session.position)))resetHomeLeader();
   clearDraft();
   if(host.isConnected){
    const rows=await leaderJSON('leader-list');
    if(host.isConnected)openLeaderDetail(rows.find(i=>i.id===targetId),rows,restore?'已还原主战者整套备份。':'已备份并应用到游戏。');
   }
  }catch(error){if(host.isConnected)el('CopyStatus').textContent=error.message}
  finally{busy=false;syncTools()}
 }
 el('SkinBuild').onclick=()=>projectTask(async()=>{
  const replacement=session.replacement;if(!replacement)return;
  const events={};
  for(const [mode,item] of Object.entries(replacement.scenes)){
   if(item.target.externalResources||item.preview.externalResources)throw Error('1505 外部演出包仅支持预览');
   const targetData=(await leaderReadSkeleton(item.target)).data;
   const sourceData=(await leaderReadSkeleton(item.preview)).data;
   const missing=targetData.animations.filter(a=>!sourceData.findAnimation(a.name)).map(a=>a.name);
   if(missing.length)throw Error(mode+' 缺少目标动作 '+missing.join('、'));
   const skin=targetData.findSkin('JP')||targetData.defaultSkin;
   if(skin&&!sourceData.findSkin(skin.name))throw Error(mode+' 缺少目标皮肤 '+skin.name+'，请补齐后重新导入');
   events[mode]=sourceData.events.map(e=>e.name);
  }
  const source=replacement.custom?{kind:'custom',snapshotId:replacement.snapshotId}:{kind:'installed',leaderId:replacement.sourceId,version:replacement.report.sourceVersion};
  el('CopyStatus').textContent='正在生成骨骼、图集、贴图和配音候选并回读…';
  const built=await leaderPost('leader-skin-build',{id:targetId,targetVersion:target.version,source,scenes:Object.keys(replacement.scenes),events,subtitleVersion:replacement.subtitlePlan?.version});
  for(const [mode,preview] of Object.entries(built.previews)){
   const data=(await leaderReadSkeleton(preview)).data;
   const targetData=(await leaderReadSkeleton(replacement.scenes[mode].target)).data;
   if(targetData.animations.some(a=>!data.findAnimation(a.name)))throw Error('候选回读缺少动作');
   const names=new Set(events[mode].map(e=>e.replace(/dx_btl_\d+_/, 'dx_btl_'+targetId+'_')));
   if(data.events.some(e=>!names.has(e.name)))throw Error('候选事件重写回读不符');
  }
  replacement.built=built;session.skinToken=built.token;
  for(const [mode,preview] of Object.entries(built.previews))replacement.scenes[mode].preview=preview;
  session.compare=false;session.pose=null;
  const changes=Object.entries(built.previews).flatMap(([mode,p])=>(p.adaptations||[]).filter(a=>a.sourceSize.join()!=a.previousTargetSize.join()||a.sourcePMA!==a.targetPMA).map(a=>mode+' 第'+a.page+'页 '+a.previousTargetSize.join('×')+' → '+a.candidateSize.join('×')+(a.sourcePMA!==a.targetPMA?'，已转换 PMA':'')));
  const staticCount=(built.staticReport||[]).filter(r=>r.handling==='同步').length;
  openLeaderDetail(target,entries,'整套候选回读通过；可继续编辑贴图、配音或字幕。同步配音 '+built.voiceReport.filter(r=>r.handling==='同步').length+' 条，卡组、菜单及静态图片 '+staticCount+' 项。'+leaderSubtitleSummary(replacement,subtitleDrafts)+'。'+changes.join('；')+'。游戏文件尚未修改。');
 });
 el('CopyApply').onclick=()=>submit(false);
 el('CopyRestore').onclick=()=>submit(true);
 el('Discard').onclick=async()=>{
  if(!await nativeConfirm('放弃当前主战者全部未应用的修改（含字幕草稿）？')||!host.isConnected)return;
  const replacing=!!session.replacement;clearDraft();syncTools();
  if(replacing){openLeaderDetail(target,entries,'已放弃整套预览，恢复目标当前版本');return}
  if(info)showLayer(true);else voice?.refresh();
  el('CopyStatus').textContent='已放弃修改。';
 };
 function selectGroup(group,open=true){
  selected=group;
  if(partSearch.value&&!group.names.some(name=>name.toLowerCase().includes(partSearch.value.trim().toLowerCase()))){
   partSearch.value='';
   if(open)showPart(group);renderParts();
  }else{
   if(open)showPart(group);
   for(const button of parts.children)button.setAttribute('aria-pressed',String(button.partGroup===group));
  }
  const row=parts.querySelector('[aria-pressed="true"]');
  if(row){
   const item=row.getBoundingClientRect(),list=parts.getBoundingClientRect();
   if(item.top<list.top)parts.scrollTop+=item.top-list.top;
   if(item.bottom>list.bottom)parts.scrollTop+=item.bottom-list.bottom;
  }
 }

 function viewChanged(){
  lastPick=null;
  resetView.disabled=previewView.zoom===1&&previewView.x===0&&previewView.y===0;
 }
 resetView.onclick=()=>{
  previewView={x:0,y:0,zoom:1};
  viewChanged();
 };
 host.addEventListener('wheel',event=>{
  const player=leaderPlayer;
  if(!player?.skeleton||event.target!==player.canvas)return;
  const box=player.canvas.getBoundingClientRect();
  if(!box.width||!box.height)return;
  event.preventDefault();
  const length=event.deltaMode===1?16:event.deltaMode===2?box.height:1;
  const old=previewView.zoom;
  const zoom=Math.min(8,Math.max(.25,old*Math.exp(-event.deltaY*length*.002)));
  if(zoom===old)return;
  const shift=1/old-1/zoom;
  previewView.x+=((event.clientX-box.left)/box.width-.5)*shift;
  previewView.y+=(.5-(event.clientY-box.top)/box.height)*shift;
  previewView.zoom=zoom;
  viewChanged();
 },{passive:false});
 host.onpointerdown=event=>{
  const player=leaderPlayer;
  if(!player?.skeleton||event.target!==player.canvas||event.button!==0||drag)return;
  suppressPick=false;
  drag={id:event.pointerId,x:event.clientX,y:event.clientY,canvas:player.canvas};
  player.canvas.setPointerCapture(event.pointerId);
 };
 host.onpointermove=event=>{
  if(!drag||drag.id!==event.pointerId)return;
  const dx=event.clientX-drag.x,dy=event.clientY-drag.y;
  if(!suppressPick&&Math.hypot(dx,dy)<4)return;
  const box=drag.canvas.getBoundingClientRect();
  if(!box.width||!box.height)return;
  suppressPick=true;host.classList.add('dragging');
  previewView.x-=dx/(box.width*previewView.zoom);
  previewView.y+=dy/(box.height*previewView.zoom);
  drag.x=event.clientX;drag.y=event.clientY;
  viewChanged();
 };
 function endDrag(event){
  if(drag?.id!==event.pointerId)return;
  drag=null;host.classList.remove('dragging');
 }
 host.onpointerup=host.onpointercancel=endDrag;
 host.addEventListener('lostpointercapture',endDrag);

 host.onclick=event=>{
  const player=leaderPlayer;
  if(suppressPick){suppressPick=false;return}
  if(!player?.skeleton||event.target!==player.canvas||!groups.length)return;
  try{
   const groupsByName=new Map(groups.flatMap(group=>group.names.map(name=>[name,group])));
   const hits=leaderCanvasHits(player,event,(texture,u,v)=>leaderTexelAlpha(sampleContext,texture,u,v));
   const candidates=[];
   for(const hit of hits){
    const group=groupsByName.get(hit.name);
    if(group&&!candidates.some(item=>item.group===group))candidates.push({...hit,group});
   }
   if(!candidates.length){
    lastPick=null;pickStatus.textContent='这里没有可点选的可见部件。';return;
   }
   const signature=JSON.stringify(candidates.map(item=>item.group.names[0]));
   const repeated=lastPick?.signature===signature&&Math.hypot(lastPick.x-event.clientX,lastPick.y-event.clientY)<7;
   const index=repeated?(lastPick.index+1)%candidates.length:0;
   const hit=candidates[index];
   lastPick={signature,index,x:event.clientX,y:event.clientY};
   selectGroup(hit.group,false);
   pickStatus.textContent=hit.name+' · '+hit.slot+
    (candidates.length>1?'（'+(index+1)+' / '+candidates.length+'，再点切换）':'');
  }catch(error){pickStatus.textContent='无法点选画面，可以从部件列表选择。'}
 };

 function showPart(group){
  selected=group;
  const heading=document.createElement('h3');
  heading.textContent=group.names.join(' / ');
  const description=document.createElement('p');
  description.textContent=toolsAvailable()?
   '导出画布 '+group.canvasWidth+' × '+group.canvasHeight+' 像素':
   group.width+' × '+group.height+' 像素';
  if(group.names.length>1)description.textContent+='。这些名称共用同一块图。';
  if(group.references.length>1)description.textContent+=' · '+group.references.length+' 处引用，共享修改';
  const img=new Image();img.alt=group.names[0];
  const key=JSON.stringify([info.revision,scene.value,group.names]);
  const mode=scene.value,source=info;
  if(toolsAvailable())prep(mode,source).then(m=>{
   const name=filename(m,group),path=mode+'/parts/'+name;
   const png=hidden.has(key)?hidden.get(key):pending.get(draftKey(source,mode))?.[path];
   img.src=png?'data:image/png;base64,'+png:leaderPngURL(mode,source.revision,name);
  }).catch(e=>description.textContent=e.message);
  else description.textContent+=' · 背景仅供查看';
  const toolbar=document.createElement('div');toolbar.className='bar';
  const exportStatus=document.createElement('p');
  exportStatus.setAttribute('role','status');exportStatus.style.overflowWrap='anywhere';exportStatus.hidden=true;
  if(toolsAvailable()){
   const exportButton=document.createElement('button'),importButton=document.createElement('button');
   exportButton.textContent='导出';importButton.textContent='导入';
   exportButton.onclick=()=>pngTask('正在拆分部件…',async()=>{
    exportStatus.hidden=false;exportStatus.textContent='正在准备 PNG…';
    try{
     const mode=scene.value,current=await prep(mode,info),name=filename(current,group);
     const result=await window.pywebview.api.save_leader_part(mode,current.revision,name);
     if(result.error)throw Error(result.error);
     const message=result.cancelled?'已取消导出。':
      '已导出到 '+result.path+(result.opened?'':'。未能打开所在文件夹。');
     exportStatus.textContent=pngStatus.textContent=message;
    }catch(error){exportStatus.textContent=error.message;throw error}
   });
   importButton.onclick=()=>{
    if(busy)return;
    const input=el('PngInput'),mode=scene.value,source=info;
    input.onchange=()=>pngTask('正在核对 PNG…',async()=>{
     if(!input.files.length)return;
     const current=await prep(mode,source),name=filename(current,group);
     await importPngFiles({[mode+'/parts/'+name]:input.files[0]},{[mode]:current});if(!reviewRequest){hidden.delete(key);partDetail.close()}
    });
    input.value='';input.click();
   };
   const hideButton=document.createElement('button');
   hideButton.textContent=hidden.has(key)?'显示':'隐藏';
   hideButton.title='生成全透明 PNG 并在动画中预览';
   hideButton.onclick=()=>pngTask('正在生成透明贴图…',async()=>{
    const mode=scene.value,current=await prep(mode,info),name=filename(current,group);
    const part=current.parts.find(item=>item.file===name);
    const canvas=document.createElement('canvas');
    [canvas.width,canvas.height]=part.canvas;
    const png=await new Promise(resolve=>canvas.toBlob(resolve,'image/png'));
    if(!png)throw Error('无法生成透明 PNG');
    const path=mode+'/parts/'+name;
    const prior=pending.get(draftKey(source,mode))?.[path],restore=hidden.has(key),saved=hidden.get(key);
    await submitPng({files:restore?(saved?{[path]:saved}:{}):{[path]:await leaderBase64(png)},
     remove:restore?[path]:[],prepared:{[mode]:current}});
    if(restore)hidden.delete(key);else hidden.set(key,prior);
   });
   toolbar.append(exportButton,importButton,hideButton);
  }
  partDetail.replaceChildren(heading,img,description,exportStatus,toolbar);
  if(!partDetail.open){
   resumePart=!leaderPlayer.paused;pop(partDetail,()=>resumePart=false);
  }
 }

 function renderParts(){
  const query=partSearch.value.trim().toLowerCase();
  const filtered=groups.filter(group=>group.names.some(name=>name.toLowerCase().includes(query)));
  el('PartCount').textContent=groups.length?filtered.length+' / '+groups.length+' 块图 · '+
   groups.reduce((count,group)=>count+group.names.length,0)+' 个名称':'';
  parts.replaceChildren(...filtered.map(group=>{
   const button=document.createElement('button');
   button.title=group.names.join(' / ');
   const thumb=document.createElement('canvas'),r=group.region;
   thumb.width=thumb.height=44;
   const scale=44/Math.max(group.width,group.height);
   thumb.getContext('2d').drawImage(r.texture.getImage(),r.x,r.y,group.width,group.height,0,0,group.width*scale,group.height*scale);
   button.append(thumb,group.names[0]);
   button.setAttribute('aria-pressed',String(group===selected));
   button.partGroup=group;
   button.onclick=()=>{lastPick=null;selectGroup(group)};
   return button;
  }));
 }

 function clearPreview(){
  disposeLeaderPreview();
  if(el('VoicePanel').open)el('VoicePanel').close();
  if(partDetail.open)partDetail.close();
  el('Subtitle').replaceChildren();
  host.replaceChildren();action.value='';action.onchange=null;voice=null;allGroups=[];
  el('Seek').disabled=true;el('Time').textContent='';
  groups=[];selected=null;partDetail.replaceChildren();partSearch.value='';renderParts();
  pause.disabled=step.disabled=resetView.disabled=true;pause.textContent='暂停';
  drag=null;suppressPick=false;host.classList.remove('dragging');
  lastPick=null;pickStatus.textContent='滚轮缩放，按住左键拖动，单击选部件。重叠处重复点击可切换。';
 }

 function showLayer(keepSelection=false){
  if(!info){syncTools();return}
  try{
   const previous=keepSelection?{action:action.value,query:partSearch.value,
    time:leaderPlayer?.animationState?.getCurrent(0)?.getAnimationTime(),
    paused:resumePart?false:leaderPlayer?.paused,view:previewView}:{};
   clearPreview();
   previewView=previous.view||{x:0,y:0,zoom:1};
   syncTools();
   const generation=leaderGeneration,current=info.layers[Number(layer.value)];
   syncPosition();
   const editable=toolsAvailable()&&!original.checked;
   const draft=editable&&drafts.get(draftKey(info,scene.value));
   const packed=editable&&!session.replacement&&((!draft&&copyState?.scenes[scene.value]?.preview));
   const atlasURL=leaderAssetURL(packed||current.origin||info,current.atlas,packed?null:draft?.token);
   status.textContent='正在加载'+current.label+'动画…';
   el('Info').textContent=JSON.stringify({resource:info.resource,skeletonId:current.skeletonId,
    atlasId:current.atlasId,pages:current.pages},null,2);
   leaderPlayer=new spine.SpinePlayer(host,{
    skelUrl:leaderAssetURL(current.origin||info,current.skeleton),atlasUrl:atlasURL,alpha:true,backgroundColor:'#00000000',
    showControls:false,premultipliedAlpha:current.pages.every(page=>page.pma),
    update:player=>{applyLeaderView(player,previewView);if(active(generation)){updatePosition(player);updateClock(player)}},
    success:player=>{
     if(!active(generation))return;
     viewChanged();
     if(dialog.open)queueMicrotask(()=>{if(active(generation)&&dialog.open)player.pause()});
     const data=player.skeleton.data,atlas=player.assetManager.require(atlasURL);
     allGroups=leaderPartGroups(atlas,data);
     partSearch.value=previous.query||'';
     const initial=data.findAnimation(previous.action||wanted)||data.animations[0];
     const skin=data.findSkin('JP')||data.defaultSkin;
     player.skeleton.setSkin(skin);player.skeleton.setSlotsToSetupPose();
     action.value=initial.name;setLeaderAction(player,initial);
     pause.disabled=false;step.disabled=!initial.duration;
     indexParts(player,initial);
     const voiceAvailable=availability()?.voice&&scene.value==='battle'&&Number(layer.value)===0;

     el('Voice').textContent=availability()?.voice?'此动作没有日语配音':'未下载日语语音包';
     const replacement=!session.compare&&!session.replacement?.built&&session.replacement?.scenes[scene.value];
     voice=voiceAvailable?setupLeaderVoice(el('Voice'),player,data,action,replacement?new Map():voiceDrafts,replacement&&!session.replacement.custom?String(session.replacement.sourceId):choice.value,replacement?{}:session,syncTools,replacement?{targetId,events:replacement.targetEvents,matched:replacement.matched,custom:!!session.replacement.custom}:null):
      availability().voice&&!loaded.has('battle')?unboundVoice():null;
     const renderPose=()=>{
      player.animationState.apply(player.skeleton);
      player.skeleton.updateWorldTransform(spine.Physics.update);
      player.drawFrame(false);
     };
     if(session.pose&&session.pose.scene===scene.value&&session.pose.layer===+layer.value){
      previous.time=session.pose.progress*initial.duration;previous.paused=session.pose.paused;
     }
     session.pose=null;
     if(previous.time!==undefined)queueMicrotask(()=>{
      if(!active(generation))return;
      const track=player.animationState.getCurrent(0);
      if(track)track.trackTime=previous.time;
      if(previous.paused){
       player.pause();pause.textContent='播放';player.skeleton.setToSetupPose();renderPose();
      }
     });
     action.onchange=()=>{
      voice?.stop();
      const animation=data.findAnimation(action.value);
      player.animationState.clearTracks();player.skeleton.setToSetupPose();
      setLeaderAction(player,animation);player.play();pause.textContent='暂停';indexParts(player,animation);step.disabled=!animation.duration;lastPick=null;
      if(player.paused){player.skeleton.setToSetupPose();renderPose()}
      voice?.refresh(true);
     };
     el('Seek').oninput=e=>{
      voice?.stop();player.pause();pause.textContent='播放';lastPick=null;
      const track=player.animationState.getCurrent(0);
      track.trackTime=Math.min(+e.target.value,Math.max(0,track.animation.duration-1e-6));
      track.animationLast=track.nextAnimationLast=track.trackTime;
      player.skeleton.setToSetupPose();renderPose();updateClock(player);
     };
     step.onclick=()=>{
      voice?.stop();
      player.pause();pause.textContent='播放';lastPick=null;
      player.animationState.update(1/30);player.skeleton.update(1/30);renderPose();
     };
     pause.onclick=()=>{
      if(player.paused){player.play();pause.textContent='暂停'}
      else{player.pause();voice?.stop();pause.textContent='播放'}
     };
     const notes=[info.editError,info.backgroundError?'背景：'+info.backgroundError:''];
     if(info.layers[0].pages.length>1)notes.push('主体 '+info.layers[0].pages.length+' 页，整套来源须对应各页');
     if(data.skins.length>3)notes.push('图集由 '+data.skins.length+' 套皮肤共用，当前预览 '+skin.name);
     status.textContent=notes.filter(Boolean).join('。');
    },
    error:(_,message)=>{if(active(generation))status.textContent='动画预览失败：'+message}
   });
  }catch(error){status.textContent='动画预览失败：'+error.message}
 }

 function highlight(){
  for(const b of el('Actions').querySelectorAll('button'))
   b.setAttribute('aria-pressed',String(b.dataset.key===JSON.stringify([scene.value,+layer.value,action.value])));
 }
 function indexParts(player,animation){
  const data=player.skeleton.data,skin=player.skeleton.skin||data.defaultSkin;
  const key=JSON.stringify([info.revision,scene.value,layer.value,skin?.name,animation.name]);
  renderLeaderSubtitle(el('Subtitle'),subtitles,scene.value,animation.name,+layer.value,target,subtitleDrafts,syncTools,session.replacement?.subtitlePlan);
  groups=leaderActionParts(key,data,animation,skin,allGroups);
  highlight();renderParts();
  const seek=el('Seek');
  seek.max=animation.duration;seek.disabled=!animation.duration;
  updateClock(player);
 }
 function updateClock(player){
  const track=player.animationState?.getCurrent(0);
  if(!track)return;
  const t=track.getAnimationTime(),d=track.animation.duration;
  el('Seek').value=t;
  el('Time').textContent=t.toFixed(2)+' / '+d.toFixed(2)+' 秒';
 }
 function activate(mode,index,name){
  if(!host.isConnected||busy)return;
  if(mode===scene.value&&index===+layer.value&&leaderPlayer?.skeleton&&action.onchange){
   action.value=name;action.onchange();return;
  }
  scene.value=mode;layer.value=index;wanted=name;
  clearPreview();info=loaded.get(mode);original.checked=false;clearReview();
  if(info)showLayer();else syncTools();
 }
 const loaded=new Map();
 const frameImage=new Image();frameImage.alt='游戏主战者框';frameImage.className='leader-frame-overlay';
 frameImage.onerror=()=>{frameImage.dataset.missing='true';el('FrameStatus').textContent='本机没有可用主战者框，位置调整仍可使用。'};
 frameImage.onload=()=>{delete frameImage.dataset.missing;el('FrameStatus').textContent=session.frame?(session.frame.common?'公共框草稿：应用后影响所有使用公共框的主战者。':'专属框草稿：仅影响当前主战者。'):'已显示主战者框；无专属框时使用公共框。透视与遮罩以实机为准。';syncPosition();};
 frameImage.src=session.frame?.url||('leader-frame?'+new URLSearchParams({id:targetId,v:target.version}));
 el('Frame').checked=!!session.frame||!!session.frameEnabled;
 async function stageFrame(payload){
  const result=await leaderPost('leader-frame-stage',{id:targetId,...payload});
  if(!host.isConnected)return;
  session.frame=result;session.frameEnabled=true;el('Frame').checked=true;
  frameImage.src=result.url;el('FrameMenu').hidden=true;syncTools();syncPosition();
  pngStatus.textContent='框体候选已回读；'+result.scope+'。点击“备份并应用”后写入游戏。';
 }
 el('FramePicker').onclick=async()=>{
  const menu=el('FrameMenu');if(!menu.hidden){menu.hidden=true;return}
  menu.replaceChildren();menu.hidden=false;
  const add=(name,sourceId)=>{
   const button=document.createElement('button');button.type='button';
   if(sourceId!==undefined){const image=new Image();image.loading='lazy';image.alt='';image.src='leader-frame-source?'+new URLSearchParams({id:targetId,source:sourceId});button.append(image)}
   const label=document.createElement('span');label.textContent=name;button.append(label);menu.append(button);return button;
  };
  add('导入贴图（PNG，500×480）').onclick=()=>{el('FrameInput').value='';el('FrameInput').click()};
  try{
   for(const row of await leaderJSON('leader-frame-list'))add(row.name,row.id).onclick=()=>pngTask('正在生成框体候选并回读…',()=>stageFrame({sourceId:row.id}));
   add('放弃本次框体修改').onclick=()=>{session.frame=null;frameImage.src='leader-frame?'+new URLSearchParams({id:targetId,v:target.version});menu.hidden=true;pngStatus.textContent='已放弃本次框体修改。';syncTools()};
  }catch(error){pngStatus.textContent=error.message}
 };
 el('FrameInput').onchange=()=>pngTask('正在导入框体 PNG 并回读…',async()=>{
  const file=el('FrameInput').files[0];if(!file)return;
  if(file.size>8_000_000)throw Error('框体 PNG 超过 8 MB');
  await stageFrame({png:await leaderBase64(file)});
 });
 el('Frame').onchange=()=>{session.frameEnabled=el('Frame').checked;syncPosition()};
 function syncPosition(){
  const battle=scene.value==='battle',data=loaded.get('battle');
  el('PositionTools').hidden=!el('Frame').checked||!battle;
  frameImage.hidden=!el('Frame').checked||!battle;
  el('FramePicker').hidden=!el('Frame').checked||!battle;
  if(!el('Frame').checked||!battle)el('FrameMenu').hidden=true;
  const xy=session.position?.xy||data?.appliedPosition||data?.position||[0,0];
  for(const [i,axis] of ['X','Y'].entries()){
   for(const suffix of ['', 'Number']){const input=el('Position'+axis+suffix);input.value=xy[i];input.disabled=busy||!data?.position;}
  }
  if(battle&&el('Frame').checked&&!frameImage.isConnected)host.append(frameImage);
 }
 for(const [i,axis] of ['X','Y'].entries())for(const suffix of ['', 'Number'])el('Position'+axis+suffix).oninput=e=>{
  const data=loaded.get('battle'),v=+e.target.value;
  if(!data?.position||!Number.isFinite(v)||Math.abs(v)>5)return;
  const xy=[...(session.position?.xy||data.appliedPosition||data.position)];xy[i]=v;
  const base=data.appliedPosition||data.position;
  session.position=xy.every((v,i)=>Math.abs(v-base[i])<1e-6)?null:{revision:data.revision,xy};
  syncPosition();syncTools();
 };
 el('PositionReset').onclick=()=>{session.position=null;syncPosition();syncTools()};
 function updatePosition(player){
  const data=loaded.get('battle');
  if(scene.value!=='battle'||!data?.position)return;
  const xy=session.position?.xy||data.appliedPosition||data.position;
  const scale=data.positionScale||0.0015;
  player.skeleton.x=xy[0]/scale;player.skeleton.y=xy[1]/scale;
  player.skeleton.updateWorldTransform(spine.Physics.update);
  if(frameImage.hidden||frameImage.dataset.missing)return;
  if(!frameImage.isConnected)host.append(frameImage);
  const camera=player.sceneRenderer.camera,m=camera.projectionView.values;
  if(!m)return;
  const point=(x,y)=>{const w=m[3]*x+m[7]*y+m[15];return [(m[0]*x+m[4]*y+m[12])/w,(m[1]*x+m[5]*y+m[13])/w]};
  const center=point(0,1.23/7.5/scale),edge=point((frameImage.naturalWidth||512)/100*1.13/7.5/scale/2,1.23/7.5/scale);
  frameImage.style.left=(center[0]+1)*50+'%';frameImage.style.top=(1-center[1])*50+'%';
  frameImage.style.width=Math.abs(edge[0]-center[0])*100+'%';
 }

 function unboundVoice(){
  return setupLeaderVoice(el('Voice'),null,{events:[],animations:[]},action,voiceDrafts,choice.value,session,syncTools);
 }
 async function listActions(){
  syncTools();
  const panel=el('Actions');
  let started=false;const remembered=session.pose;
  if(imageScenes().length)try{await readWriteStatus()}catch(error){if(host.isConnected)el('CopyStatus').textContent=error.message}
  if(!host.isConnected)return;
  if(notice)el('CopyStatus').textContent=notice;
  for(const mode of imageScenes()){
   const section=document.createElement('section');
   section.append(mode==='battle'?'对战':'VS 登场');panel.append(section);
   try{
    const replacement=session.replacement?.scenes[mode];
   const baseline=replacement?replacement.target:await leaderJSON('leader-open',{id:targetId,scene:mode});
   const cached=copyState?.scenes[mode]?.preview;
   const result=replacement?(session.compare?replacement.target:replacement.preview):(!session.compare&&cached?{...cached,position:baseline.position,positionScale:baseline.positionScale,appliedPosition:baseline.appliedPosition}:baseline);
    if(!host.isConnected)return;
    if(result.error)throw Error(result.error);
    loaded.set(mode,result);
    for(const [index,item] of result.layers.entries()){
     const [text,bytes]=await Promise.all([fetch(leaderAssetURL(item.origin||result,item.atlas)).then(r=>r.text()),
      fetch(leaderAssetURL(item.origin||result,item.skeleton)).then(r=>r.arrayBuffer())]);
     if(!host.isConnected)return;
     const reader=new spine.SkeletonBinary(new spine.AtlasAttachmentLoader(new spine.TextureAtlas(text)));
     const data=reader.readSkeletonData(new Uint8Array(bytes));
     if(mode==='battle'&&index===0)subtitles=subtitleMap(data.animations.map(a=>a.name));
     for(const anim of data.animations){
      const b=document.createElement('button');
      b.textContent=(index?item.label+' · ':'')+leaderActionLabel(anim.name).split(' · ')[0];
      b.title=anim.name;b.dataset.key=JSON.stringify([mode,index,anim.name]);
      b.onclick=()=>activate(mode,index,anim.name);section.append(b);
     }
     if(!started&&data.animations.length&&(!remembered||remembered.scene===mode&&remembered.layer===index)){
      started=true;activate(mode,index,((remembered?.action?data.findAnimation(remembered.action):null)||data.findAnimation(mode==='battle'?'00_idle':'idle_1P')||data.animations[0]).name);
     }
    }
   }catch(error){section.append(' · 解析失败：'+error.message)}
  }
  if(!host.isConnected)return;
  if(!started){
   status.textContent='没有可播放的主体动画。';
   renderLeaderSubtitle(el('Subtitle'),subtitles,'battle','无可用动作',0,target,subtitleDrafts,syncTools);

   if(availability().voice)voice=unboundVoice();
   else el('Voice').textContent='未下载日语语音包';
  }
  syncTools();
 }
 partSearch.oninput=renderParts;
 await listActions();actionCatalogReady=true;syncTools();
}

function setupLeaderVoice(panel,player,data,action,drafts,identifier,session,changed,replacement=null){
 const isMappedCandidate=name=>isJapaneseLeaderEvent(name,identifier)&&(!replacement||replacement.matched.includes(name));
 const isPendingBonus=name=>new RegExp('^1_JP/dx_bonus_'+identifier+'_[a-z0-9_]+$','i').test(name);
 const lookup=new Map(data.animations.map(animation=>[animation.name,
  animation.timelines.flatMap(timeline=>timeline instanceof spine.EventTimeline?timeline.events:[])
   .filter(event=>isMappedCandidate(event.data.name)||isPendingBonus(event.data.name))]));
 const events=data.events.map(event=>event.name).filter(isMappedCandidate);
 session.events=events.length?events:session.events||[];
 panel.innerHTML=`<p role="status" data-voice-feedback>正在核对语音事件…</p>
 <fieldset><div class="bar"><label hidden>范围 <select data-voice-scope><option value="action">当前动作</option><option value="all">全部语音</option></select></label>
 <label>语音 <select data-voice-event></select></label>
 <label><input type="checkbox" data-voice-sync> 随动作试听</label></div>
 <div class="bar"><button type="button" data-voice-original>听原声</button>
 <button type="button" data-voice-current>试听当前版本</button>
 <label>导入时写入增益 <input type="number" data-voice-gain min="0" max="200" value="100" step="1">%</label>
 <button type="button" data-voice-export>导出</button><button type="button" data-voice-pick>导入 WAV / MP3</button>
 <input type="file" accept=".wav,.mp3,audio/wav,audio/mpeg" data-voice-file hidden></div>
 <div class="bar"><button type="button" data-voice-restore>还原此条</button>
 <button type="button" data-voice-all>还原整包</button></div></fieldset>`;
 const control=name=>panel.querySelector('[data-voice-'+name+']');
 const select=control('event'),sync=control('sync'),feedback=control('feedback');
 if(!player){control('scope').value='all';control('scope').disabled=true;sync.disabled=true}
 const fieldset=panel.querySelector('fieldset'),input=control('file');
 if(session.skinToken)for(const name of ['restore','all'])control(name).hidden=true;
 if(replacement){for(const name of ['pick','gain','restore','all'])control(name).closest('label')?.setAttribute('hidden','');for(const name of ['pick','restore','all'])control(name).hidden=true;}
 let info=null,context=null,playing=null,disposed=false,busy=false;
 const buffers=new Map();
 const refs=()=>lookup.get(action.value)||[];
 const slot=name=>info?.events[name]||info?.unlinked[name];
 const draftFor=entry=>entry&&drafts.get(entry.key.join(':'))?.draft;
 const selected=()=>slot(select.value);
 const selectedMode=entry=>draftFor(entry)?'preview':'current';
 async function request(mode,body={},audio=false){
  if(replacement&&!replacement.custom&&mode==='current')mode='original';
  const response=await fetch('leader-voice',{method:'POST',body:JSON.stringify({id:identifier,mode,skinToken:session.skinToken,...body})});
  if(!response.ok)throw Error(await response.text());
  return audio?response.arrayBuffer():response.json();
 }
 function stop(){
  if(playing){playing.stop();playing=null}
 }
 function play(buffer){
  if(disposed||!buffer)return;
  stop();
  const source=context.createBufferSource();
  source.buffer=buffer;source.connect(context.destination);
  source.onended=()=>{if(playing===source)playing=null;source.disconnect()};
  playing=source;source.start();
 }
 function cacheKey(mode,entry){
  return [info.revision,mode,...entry.key,mode==='preview'?draftFor(entry):''].join(':');
 }
 async function bufferFor(mode,entry){
  const key=cacheKey(mode,entry);
  if(!buffers.has(key)){
   const pending=request(mode,{revision:info.revision,key:entry.key,draft:draftFor(entry)},true)
    .then(wav=>context.decodeAudioData(wav));
   buffers.set(key,pending);
   pending.catch(()=>buffers.delete(key));
  }
  return buffers.get(key);
 }
 const readyBuffers=new Map();
 async function prepareSync(){
  if(disposed||!sync.checked||!info)return;
  await Promise.all(refs().map(async event=>{
   const entry=slot(event.data.name);
   if(entry){
    const mode=selectedMode(entry),key=cacheKey(mode,entry);
    readyBuffers.set(key,await bufferFor(mode,entry));
   }
  }));
 }
 player?.animationState.addListener({event(track,event){
  if(!sync.checked||player.paused||busy||track.trackIndex!==0||track.animation.name!==action.value)return;
  const entry=slot(event.data.name);
  if(entry)play(readyBuffers.get(cacheKey(selectedMode(entry),entry)));
 }});
 async function task(run){
  if(busy||disposed)return;
  busy=true;session.encoding=true;changed();fieldset.disabled=true;
  try{await run()}catch(error){if(!disposed)feedback.textContent=error.message}
  finally{busy=false;session.encoding=false;changed();if(!disposed)fieldset.disabled=!info}
 }
 function updateButtons(){
  const entry=selected(),draft=draftFor(entry);
  for(const name of ['original','current','gain','pick','export'])control(name).disabled=!entry;
  changed();
  control('restore').disabled=!entry?.changed;
  control('all').disabled=![...Object.values(info?.events||{}),...Object.values(info?.unlinked||{})].some(entry=>entry.changed);
  control('current').textContent=replacement?(replacement.custom?'试听目标语音':'试听来源语音'):draft?'听编码后草稿':'试听当前版本';
 }
 function refresh(actionChanged=false){
  if(actionChanged&&player)control('scope').value='action';
  if(disposed||!info)return;
  const prior=select.value;
  const rows=control('scope').value==='all'?
   [...events.map(name=>[name,null]),...Object.keys(info.unlinked).map(key=>[key,null])]:
   refs().map(event=>[event.data.name,event.time]);
  select.replaceChildren(...rows.map(([name,time])=>{
   const entry=slot(name),prefix=time===null?'':time.toFixed(2)+' 秒 · ';
   const label=info.unlinked[name]?'媒体 '+name+' · 未匹配动画事件':name.split('/').at(-1);
   const option=new Option(`${prefix}${label}${entry?'':' · 未找到媒体'}`,name);
   option.disabled=!entry;return option;
  }));
  select.value=[...select.options].some(option=>option.value===prior&&!option.disabled)?prior:
   ([...select.options].find(option=>!option.disabled)?.value||'');
  const entry=selected();
  const aliases=entry?Object.values(info.events).filter(item=>item.key.join(':')===entry.key.join(':')).length:0;
  feedback.textContent=entry?
   `${Object.keys(info.events).length} 条事件已映射${Object.keys(info.unlinked).length?' · '+Object.keys(info.unlinked).length+' 条媒体无事件':''}${aliases>1?' · '+aliases+' 个事件共用此媒体':''} · ${draftFor(entry)?'有试听草稿':entry.changed?'已应用到游戏':'原声'}`:
   rows.length?'语音映射未完成，未找到可编辑媒体':'此动作没有日语语音事件';
  if(replacement)feedback.textContent+=' · 来源语音只读试听；未匹配项保留目标，生成候选后可编辑并提交';
  updateButtons();
  prepareSync().catch(error=>{if(!disposed)feedback.textContent=error.message});
 }
 async function reload(){
  const result=await request('list',{events});
  if(disposed)return;
  session.revision=result.revision;info=result;buffers.clear();readyBuffers.clear();refresh();
 }
 async function sound(mode){
  const requestedAction=action.value;
  const entry=selected();
  context??=new AudioContext();
  await context.resume();
  const buffer=await bufferFor(mode,entry);
  if(entry===selected()&&action.value===requestedAction)play(buffer);
 }
 select.onchange=()=>{stop();refresh()};
 control('scope').onchange=()=>{stop();refresh()};
 sync.onchange=()=>task(async()=>{
  if(!sync.checked){stop();return}
  context??=new AudioContext();await context.resume();await prepareSync();
 });
 control('original').onclick=()=>task(()=>sound('original'));
 control('current').onclick=()=>task(()=>sound(selectedMode(selected())));
 control('export').onclick=()=>task(async()=>{
  const entry=selected(),response=await request(selectedMode(entry),{revision:info.revision,key:entry.key,draft:draftFor(entry)},true);
  const blob=new Blob([response],{type:'audio/wav'}),name=identifier+'-'+entry.key.join('_')+'.wav';
  if(window.pywebview?.api?.save_leader_audio){
   const result=await window.pywebview.api.save_leader_audio(name,await leaderBase64(blob));
   if(result.error)throw Error(result.error);
   feedback.textContent=result.cancelled?'已取消导出':'已导出到 '+result.path;
  }else{
   const handle=await window.showSaveFilePicker({suggestedName:name,types:[{description:'WAV',accept:{'audio/wav':['.wav']}}]});
   const writer=await handle.createWritable();await writer.write(blob);await writer.close();
   feedback.textContent='已导出 '+name;
  }
 });
 control('pick').onclick=()=>input.click();
 input.onchange=()=>task(async()=>{
  const file=input.files[0],entry=selected();input.value='';
  if(!file||!entry)return;
  if(file.size>24_000_000)throw Error('单条音频文件不能超过 24 MB');
  const gain=control('gain').valueAsNumber;
  if(!Number.isFinite(gain)||gain<0||gain>200)throw Error('写入增益须在 0 到 200% 之间');
  stop();
  context??=new AudioContext();
  const decoded=await context.decodeAudioData(await file.arrayBuffer());
  if(decoded.numberOfChannels>2||decoded.duration>120)throw Error('请选择不超过 120 秒的单声道或双声道音频');
  feedback.textContent='正在编码语音…';
  const wav=await leaderBase64(voiceWav(decoded,gain/100));
  const result=await request('encode',{revision:info.revision,key:entry.key,wav});
  if(disposed)return;
  drafts.set(entry.key.join(':'),{key:entry.key,draft:result.draft});
  refresh();
 });
 async function write(mode){
  const entry=selected();
  if(drafts.size||session.stagedScenes.size)throw Error('请先应用或放弃当前修改，再还原备份。');
  const prompt=
   mode==='restore-all'?`请完全退出游戏。确定从首次备份还原 ${identifier} 的全部日语语音？`:
   '请完全退出游戏。确定还原这条游戏语音？';
  if(!await nativeConfirm(prompt))return;
  stop();
  await request(mode,{revision:info.revision,key:entry?.key,draft:draftFor(entry)});
  if(disposed)return;
  if(mode==='restore-all')drafts.clear();
  else drafts.delete(entry.key.join(':'));
  const rows=await leaderJSON('leader-list');
  if(!disposed)openLeaderDetail(rows.find(row=>String(row.id)===identifier),rows,'游戏语音已还原。');
 }
 control('restore').onclick=()=>task(()=>write('restore'));
 control('all').onclick=()=>task(()=>write('restore-all'));
 disposeLeaderVoice=()=>{disposed=true;stop();context?.close().catch(()=>{})};
 task(reload);
 return {stop,refresh};
}
