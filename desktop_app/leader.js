let leaderPlayer=null,leaderGeneration=0;

function disposeLeaderPreview(){
 leaderGeneration++;
 if(leaderPlayer){leaderPlayer.dispose();leaderPlayer=null}
}

function leaderPartGroups(atlas,data){
 const groups=new Map(),byRegion=new Map();
 for(const region of atlas.regions){
  const quarterTurn=region.degrees===90||region.degrees===270;
  const width=quarterTurn?region.height:region.width,height=quarterTurn?region.width:region.height;
  const key=JSON.stringify([region.page.name,region.x,region.y,width,height]);
  if(!groups.has(key))groups.set(key,{names:[],references:[],width,height,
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

function leaderActionLabel(name){
 const labels={
  '00_idle':'待机','03_hello':'打招呼','idle_1P':'VS 一号位','idle_2P':'VS 二号位',
  '11_result_win':'胜利','11_result_win_loop':'胜利循环','12_result_lose_loop':'失败循环'
 };
 const damage=/^01_damage_(\d+)$/.exec(name);
 const label=damage?'受击 '+damage[1]:labels[name];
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
 const folder=await parent.getDirectoryHandle('1223-主战者-PNG-'+suffix,{create:true});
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
 await save(folder,'manifest.json',JSON.stringify({version:1,leader:1223,scenes},null,2));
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

async function openLeaders(){
 disposeLeaderPreview();disposeHomePreview();main.onpointerdown=null;view='leader';
 main.innerHTML=`<h1>主战者</h1>
 <div class="bar"><label>搜索 <input id="leaderSearch" placeholder="名称或编号"></label>
 <label>主战者 <select id="leaderChoice"></select></label>
 <label>场景 <select id="leaderScene"><option value="battle">对战</option><option value="vs">VS 登场</option></select></label></div>
 <p id="leaderStatus" role="status">正在读取主战者目录…</p>
 <div class="leader-layout"><section>
 <div class="bar"><label>画面 <select id="leaderLayer" disabled><option>主体</option></select></label>
 <label>动作 <select id="leaderAction" disabled></select></label>
 <label>皮肤 <select id="leaderSkin" disabled></select></label>
 <button id="leaderPause" disabled>暂停</button>
 <button id="leaderStep" disabled>前进一帧</button></div>
 <div class="home-preview" id="leaderPreview"></div>
 <p id="leaderPickStatus" role="status">点击画面选部件。重叠处重复点击可切换。</p>
 <div class="bar" id="leaderPngTools" hidden>
 <button id="leaderExportFolder">导出到文件夹</button>
 <button id="leaderExportBoth">导出对战和 VS（ZIP）</button>
 <button id="leaderImportFolder">导入 PNG 文件夹</button>
 <label title="导入时识别与画布边缘连通的近黑色背景"><input id="leaderRemoveBlack" type="checkbox"> 智能消除黑底</label>
 <label title="尺寸不符时等比缩放，居中补透明边"><input id="leaderScaleToFit" type="checkbox"> 智能缩放</label>
 <label><input id="leaderOriginal" type="checkbox" disabled> 查看原图</label>
 <button id="leaderReset" disabled>清除当前场景预览</button>
 <input id="leaderFolderInput" type="file" webkitdirectory hidden>
 <input id="leaderPngInput" type="file" accept="image/png,.png" hidden>
 </div><p id="leaderPngStatus" role="status" hidden></p>
 <div class="bar" id="leaderCopyTools" hidden>
 <label>写入位置 <select id="leaderDestination"><option value="copy">隔离副本</option><option value="game">游戏目录（实机测试）</option></select></label>
 <label>范围 <select id="leaderCopyScope"><option value="current">当前场景</option><option value="both">对战和 VS</option></select></label>
 <button id="leaderCopyCheck">检查并预览写回结果</button>
 <button id="leaderCopyApply">应用到副本</button>
 <button id="leaderCopyRestore">还原副本</button></div>
 <p id="leaderCopyStatus" role="status" style="overflow-wrap:anywhere" hidden></p>
 <div id="leaderImportReview" hidden></div>
 <details id="leaderDraftList" hidden><summary></summary><ul></ul></details>
 <details><summary>资源信息</summary><pre id="leaderInfo"></pre></details></section>
 <section><h2>图集部件</h2><label>查找部件 <input id="leaderPartSearch" placeholder="例如 hood_R1"></label>
 <p id="leaderPartCount"></p><div class="leader-parts" id="leaderParts"></div>
 <div id="leaderPartDetail" aria-live="polite"></div></section></div>`;
 const el=id=>main.querySelector('#leader'+id);
 const status=el('Status'),choice=el('Choice'),scene=el('Scene'),layer=el('Layer');
 const host=el('Preview'),action=el('Action'),skin=el('Skin'),pause=el('Pause'),step=el('Step');
 const partSearch=el('PartSearch'),parts=el('Parts'),partDetail=el('PartDetail');
 const pngStatus=el('PngStatus'),pngTools=el('PngTools'),original=el('Original'),reset=el('Reset');
 const removeBlack=el('RemoveBlack'),scaleToFit=el('ScaleToFit');
 const review=el('ImportReview'),draftList=el('DraftList'),pickStatus=el('PickStatus');
 const sample=document.createElement('canvas');
 sample.width=sample.height=2;
 const sampleContext=sample.getContext('2d',{willReadFrequently:true});
 sampleContext.imageSmoothingEnabled=false;
 const manifests=new Map(),drafts=new Map(),pending=new Map();
 let entries=[],info=null,groups=[],selected=null,busy=false;
 let lastPick=null,reviewRequest=null;
 let candidate=null,copyState=null;
 const option=(label,value)=>new Option(label,value);
 const active=generation=>leaderGeneration===generation&&host.isConnected;
 const draftKey=(current,mode)=>current.revision+':'+mode;
 const writeToolsAvailable=()=>host.isConnected&&choice.value==='1223'&&Number(layer.value)===0;
 const toolsAvailable=()=>writeToolsAvailable()&&!!info?.layers;
 const scopeScenes=()=>el('CopyScope').value==='both'?['battle','vs']:[scene.value];
 const stagedScenes=new Map();

 function syncTools(){
  if(!host.isConnected)return;
  const visible=toolsAvailable(),draft=visible&&drafts.get(draftKey(info,scene.value));
  pngTools.hidden=pngStatus.hidden=!visible;
  el('CopyTools').hidden=el('CopyStatus').hidden=!writeToolsAvailable();
  const hasCopy=visible&&(candidate?.scenes[scene.value]||copyState?.scenes[scene.value]?.preview);
  original.disabled=busy||!(draft||hasCopy);
  reset.disabled=busy||!draft;
  el('Destination').disabled=el('CopyScope').disabled=busy;
  const game=el('Destination').value==='game';
  el('CopyApply').textContent=game?'备份并应用到游戏':'应用到副本';
  el('CopyRestore').textContent=game?'还原游戏文件':'还原副本';
  const scope=scopeScenes(),copies=scope.map(mode=>copyState?.scenes[mode]);
  el('CopyCheck').disabled=busy||!visible||!scope.every(mode=>stagedScenes.has(mode));
  el('CopyApply').disabled=busy||!visible||!candidate||candidate.destination!==el('Destination').value||!scope.every(mode=>candidate.scenes[mode]);
  el('CopyRestore').disabled=busy||!copies.every(value=>value&&(game?value.restoreAllowed:!value.stale))||
   !copies.some(value=>value&&value.current!==value.base);
  el('ExportBoth').disabled=el('ImportFolder').disabled=busy;
  removeBlack.disabled=scaleToFit.disabled=busy;
  el('ExportFolder').hidden=typeof window.showDirectoryPicker!=='function';
  el('ExportFolder').disabled=busy;
  if(!draft&&!hasCopy)original.checked=false;
  draftList.hidden=!draft;
  if(draft){
   draftList.querySelector('summary').textContent='当前场景 '+draft.files.length+' 项预览改动';
   draftList.querySelector('ul').replaceChildren(...draft.names.map(names=>{
    const row=document.createElement('li'),button=document.createElement('button');
    button.textContent=names.join(' / ');
    button.onclick=()=>{
     const group=groups.find(item=>item.names.includes(names[0]));
     if(group)selectGroup(group);
    };
    row.append(button);return row;
   }));
  }
 }

 async function pngTask(message,run){
  if(busy||!writeToolsAvailable())return;
  busy=true;syncTools();pngStatus.textContent=message;
  try{await run()}
  catch(error){pngStatus.textContent=error.message}
  finally{busy=false;syncTools()}
 }

 async function prep(mode,current){
  const source=current||await leaderJSON('leader-open',{id:1223,scene:mode});
  if(source.error)throw Error(source.error);
  const key=draftKey(source,mode);
  if(!manifests.has(key))manifests.set(key,await leaderManifest(source,mode));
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
   if(toolsAvailable())showReview(result.issues,request);
   return;
  }
  clearReview();
  candidate=null;
  let affected=0,refresh=false;
  for(const [mode,current] of Object.entries(prepared)){
   const key=draftKey(current,mode),draft=result.drafts[mode],old=drafts.get(key);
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

 el('ExportBoth').onclick=()=>pngTask('正在拆分对战和 VS 部件…',async()=>{
  const battle=await prep('battle'),vs=await prep('vs');
  const params=new URLSearchParams({battle:battle.revision,vs:vs.revision});
  await leaderDownload('leader-export?'+params,'1223-主战者-PNG.zip');
  pngStatus.textContent='已导出 '+(battle.parts.length+vs.parts.length)+' 组。解压后修改 PNG，再导入解压所得的文件夹。';
 });
 el('ExportFolder').onclick=()=>pngTask('请选择导出位置…',async()=>{
  let parent;
  try{parent=await window.showDirectoryPicker({mode:'readwrite'})}
  catch(error){
   if(error.name!=='AbortError')throw error;
   pngStatus.textContent='已取消导出。';return;
  }
  pngStatus.textContent='正在拆分对战和 VS 部件…';
  const manifests=[await prep('battle'),await prep('vs')];
  const name=await leaderSaveFolder(parent,manifests);
  pngStatus.textContent='已导出 '+manifests.reduce((n,item)=>n+item.parts.length,0)+' 组到 '+name+'。';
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
 original.onchange=()=>showLayer(true);
 async function readWriteStatus(){
  const destination=el('Destination').value;
  const state=await leaderPost('leader-copy-status',{destination});
  if(!host.isConnected||destination!==el('Destination').value)return;
  copyState=state;
  const issue=Object.values(state.scenes).find(item=>item.stale);
  el('CopyStatus').textContent=issue?(issue.reason||'当前副本与游戏资源版本不符。')+
   (issue.restoreAllowed&&issue.current!==issue.base?'。已修改的文件仍可还原。':''):
   state.recovered?'已恢复上次中断的提交。':destination==='game'?'应用或还原前请完全退出游戏。':'隔离副本目录 '+state.root;
 }
 el('Destination').onchange=()=>pngTask('正在检查写入位置…',async()=>{
  candidate=copyState=null;
  showLayer(true);
  el('CopyStatus').textContent='';
  await readWriteStatus();
  showLayer(true);
 });
 el('CopyScope').onchange=()=>{
  candidate=null;showLayer(true);
  el('CopyStatus').textContent='写回范围已变化，请重新检查。';
 };
 el('CopyCheck').onclick=()=>pngTask('正在编码 BC7 并回读候选包…',async()=>{
  if(candidate){candidate=null;showLayer(true)}
  const selected=Object.fromEntries(scopeScenes().map(mode=>[mode,stagedScenes.get(mode)]));
  const destination=el('Destination').value;
  candidate=await leaderPost('leader-copy-check',{drafts:selected,destination});
  candidate.destination=destination;
  original.checked=false;showLayer(true);
  el('CopyStatus').textContent='候选包已回读。当前显示压缩后的图集。'+
   Object.entries(candidate.scenes).map(([mode,item])=>(mode==='battle'?'对战':'VS')+' '+item.blocks+' 个改写块').join('，');
  pngStatus.textContent='检查完成';
 });
 el('CopyApply').onclick=()=>pngTask('正在应用改图…',async()=>{
  const plan=candidate;
  const game=plan.destination==='game';
  if(game&&!await nativeConfirm('请完全退出游戏。工坊会先备份，再把预览的改图写入游戏。确定应用？'))return;
  copyState=await leaderPost('leader-copy-apply',{token:plan.token,destination:plan.destination});
  if(game&&plan.scenes.battle)resetHomeLeader();
  for(const mode of Object.keys(plan.scenes)){
   const staged=stagedScenes.get(mode);
   const key=staged.revision+':'+mode;
   drafts.delete(key);pending.delete(key);stagedScenes.delete(mode);
  }
  candidate=null;showLayer(true);
  pngStatus.textContent=game?'已应用到游戏。现在可以启动游戏检查画面。':'已应用到副本';
  el('CopyStatus').textContent=Object.keys(plan.scenes).map(mode=>copyState.scenes[mode].path).join(' · ');
 });
 el('CopyRestore').onclick=()=>pngTask('正在从首次备份还原…',async()=>{
  const modes=scopeScenes();
  const destination=el('Destination').value,game=destination==='game';
  if(game&&!await nativeConfirm('请完全退出游戏。确定从首次备份还原所选游戏文件？'))return;
  copyState=await leaderPost('leader-copy-restore',{scenes:modes,destination});
  if(game&&modes.includes('battle'))resetHomeLeader();
  for(const mode of modes){
   const staged=stagedScenes.get(mode);
   if(staged){
    const key=staged.revision+':'+mode;
    drafts.delete(key);pending.delete(key);stagedScenes.delete(mode);
   }
  }
  candidate=null;showLayer(true);
  pngStatus.textContent=game?'游戏文件已恢复到首次备份。':'已从首次备份还原副本';
  el('CopyStatus').textContent=modes.map(mode=>copyState.scenes[mode].path).join(' · ');
 });
 reset.onclick=()=>{
  const key=draftKey(info,scene.value);
  candidate=null;stagedScenes.delete(scene.value);
  drafts.delete(key);pending.delete(key);original.checked=false;clearReview();showLayer(true);
  pngStatus.textContent='已恢复原图预览。';
 };

 function selectGroup(group){
  if(partSearch.value&&!group.names.some(name=>name.toLowerCase().includes(partSearch.value.trim().toLowerCase()))){
   partSearch.value='';
   showPart(group);renderParts();
  }else{
   showPart(group);
   for(const button of parts.children)button.setAttribute('aria-pressed',String(button.partGroup===group));
  }
  const row=parts.querySelector('[aria-pressed="true"]');
  if(row){
   const item=row.getBoundingClientRect(),list=parts.getBoundingClientRect();
   if(item.top<list.top)parts.scrollTop+=item.top-list.top;
   if(item.bottom>list.bottom)parts.scrollTop+=item.bottom-list.bottom;
  }
 }

 host.onclick=event=>{
  const player=leaderPlayer;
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
   selectGroup(hit.group);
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
  const list=document.createElement('ul');
  for(const ref of group.references){
   const item=document.createElement('li');
   item.textContent=[ref.region,ref.skin+' 皮肤',ref.slot+' 插槽',ref.attachment,ref.type,
    ref.frame&&'第 '+ref.frame+' 帧'].filter(Boolean).join(' · ');
   list.append(item);
  }
  if(!list.children.length)list.append('未找到骨骼引用');
  const toolbar=document.createElement('div');toolbar.className='bar';
  if(toolsAvailable()){
   const exportButton=document.createElement('button'),importButton=document.createElement('button');
   exportButton.textContent='导出本件 PNG';importButton.textContent='导入本件 PNG';
   exportButton.onclick=()=>pngTask('正在拆分部件…',async()=>{
    const mode=scene.value,current=await prep(mode,info),name=filename(current,group);
    await leaderDownload(leaderPngURL(mode,current.revision,name),name);
    pngStatus.textContent='已导出 '+group.names[0]+'。';
   });
   importButton.onclick=()=>{
    if(busy)return;
    const input=el('PngInput'),mode=scene.value,source=info;
    input.onchange=()=>pngTask('正在核对 PNG…',async()=>{
     if(!input.files.length)return;
     const current=await prep(mode,source),name=filename(current,group);
     await importPngFiles({[mode+'/parts/'+name]:input.files[0]},{[mode]:current});
    });
    input.value='';input.click();
   };
   toolbar.append(exportButton,importButton);
   const mode=scene.value,key=draftKey(info,mode);
   if(drafts.get(key)?.names.some(names=>names.includes(group.names[0]))){
    const undo=document.createElement('button');
    undo.textContent='撤销本件';
    undo.onclick=()=>pngTask('正在还原这一件…',async()=>{
     const current=await prep(mode,info),name=filename(current,group);
     await submitPng({files:{},prepared:{[mode]:current},remove:[mode+'/parts/'+name]});
    });
    toolbar.append(undo);
   }
  }
  partDetail.replaceChildren(heading,description,toolbar,list);
 }

 function renderParts(){
  const query=partSearch.value.trim().toLowerCase();
  const filtered=groups.filter(group=>group.names.some(name=>name.toLowerCase().includes(query)));
  el('PartCount').textContent=groups.length?filtered.length+' / '+groups.length+' 块图 · '+
   groups.reduce((count,group)=>count+group.names.length,0)+' 个名称':'';
  parts.replaceChildren(...filtered.map(group=>{
   const button=document.createElement('button');
   button.textContent=group.names.join(' / ');
   button.setAttribute('aria-pressed',String(group===selected));
   button.partGroup=group;
   button.onclick=()=>{lastPick=null;selectGroup(group)};
   return button;
  }));
 }

 function clearPreview(){
  disposeLeaderPreview();
  host.replaceChildren();action.replaceChildren();skin.replaceChildren();
  groups=[];selected=null;partDetail.replaceChildren();partSearch.value='';renderParts();
  action.disabled=skin.disabled=pause.disabled=step.disabled=true;pause.textContent='暂停';
  lastPick=null;pickStatus.textContent='点击画面选部件。重叠处重复点击可切换。';
 }

 function showLayer(keepSelection=false){
  if(!info){syncTools();return}
  try{
   const previous=keepSelection?{action:action.value,skin:skin.value,query:partSearch.value,
    part:selected?.names[0],time:leaderPlayer?.animationState?.getCurrent(0)?.getAnimationTime(),
    paused:leaderPlayer?.paused}:{};
   clearPreview();
   syncTools();
   const generation=leaderGeneration,current=info.layers[Number(layer.value)];
   const editable=toolsAvailable()&&!original.checked;
   const draft=editable&&drafts.get(draftKey(info,scene.value));
   const packed=editable&&(candidate?.scenes[scene.value]?.preview||(!draft&&copyState?.scenes[scene.value]?.preview));
   const atlasURL=leaderAssetURL(packed||info,current.atlas,packed?null:draft?.token);
   status.textContent='正在加载'+current.label+'动画…';
   el('Info').textContent=JSON.stringify({resource:info.resource,skeletonId:current.skeletonId,
    atlasId:current.atlasId,pages:current.pages},null,2);
   leaderPlayer=new spine.SpinePlayer(host,{
    skelUrl:leaderAssetURL(info,current.skeleton),atlasUrl:atlasURL,alpha:true,backgroundColor:'#00000000',
    showControls:false,premultipliedAlpha:current.pages.every(page=>page.pma),
    success:player=>{
     if(!active(generation))return;
     const data=player.skeleton.data,atlas=player.assetManager.require(atlasURL);
     groups=leaderPartGroups(atlas,data);
     partSearch.value=previous.query||'';
     const remembered=groups.find(group=>group.names.includes(previous.part));
     if(remembered)showPart(remembered);
     renderParts();
     action.replaceChildren(...data.animations.map(item=>option(leaderActionLabel(item.name),item.name)));
     skin.replaceChildren(...data.skins.map(item=>option(item.name,item.name)));
     const preferred=Number(layer.value)!==0?'09_excite':scene.value==='vs'?'idle_1P':'00_idle';
     const initial=data.findAnimation(previous.action||preferred)||data.animations[0];
     const initialSkin=previous.skin||(Number(layer.value)===0?'JP':'');
     if(initialSkin&&data.findSkin(initialSkin)){
      player.skeleton.setSkinByName(initialSkin);player.skeleton.setSlotsToSetupPose();skin.value=initialSkin;
     }
     if(initial){action.value=initial.name;setLeaderAction(player,initial)}
     action.disabled=!initial;pause.disabled=!initial;step.disabled=!initial?.duration;
     skin.disabled=data.skins.length<2;
     const renderPose=()=>{
      player.animationState.apply(player.skeleton);
      player.skeleton.updateWorldTransform(spine.Physics.update);
      player.drawFrame(false);
     };
     if(previous.time!==undefined)queueMicrotask(()=>{
      if(!active(generation))return;
      const track=player.animationState.getCurrent(0);
      if(track)track.trackTime=previous.time;
      if(previous.paused){
       player.pause();pause.textContent='播放';player.skeleton.setToSetupPose();renderPose();
      }
     });
     action.onchange=()=>{
      const animation=data.findAnimation(action.value);
      setLeaderAction(player,animation);step.disabled=!animation.duration;lastPick=null;
      if(player.paused){player.skeleton.setToSetupPose();renderPose()}
     };
     skin.onchange=()=>{
      player.skeleton.setSkinByName(skin.value);player.skeleton.setSlotsToSetupPose();lastPick=null;
      if(player.paused)renderPose();
     };
     step.onclick=()=>{
      player.pause();pause.textContent='播放';lastPick=null;
      player.animationState.update(1/30);player.skeleton.update(1/30);renderPose();
     };
     pause.onclick=()=>{
      if(player.paused){player.play();pause.textContent='暂停'}
      else{player.pause();pause.textContent='播放'}
     };
     status.textContent=info.backgroundError?'主体已加载。背景：'+info.backgroundError:'';
    },
    error:(_,message)=>{if(active(generation))status.textContent='动画预览失败：'+message}
   });
  }catch(error){status.textContent='动画预览失败：'+error.message}
 }

 async function loadScene(){
  clearPreview();info=null;layer.disabled=true;
  original.checked=false;pngStatus.textContent='';clearReview();syncTools();
  layer.replaceChildren(option('主体','0'));el('Info').textContent='';
  if(!choice.value){status.textContent='没有符合条件的主战者。';return}
  status.textContent='正在识别场景资源…';
  const generation=leaderGeneration;
  try{
   const result=await leaderJSON('leader-open',{id:choice.value,scene:scene.value});
   if(!active(generation))return;
   if(result.error){status.textContent=result.error;el('Info').textContent=result.resource}
   else{
    info=result;
    layer.replaceChildren(...info.layers.map((item,index)=>option(item.label,index)));
    layer.disabled=info.layers.length<2;showLayer();
   }
   if(writeToolsAvailable()&&!copyState){
    try{
     await readWriteStatus();
     if(copyState&&writeToolsAvailable()){
      if(info&&copyState.scenes[scene.value]?.preview)showLayer(true);
      else syncTools();
     }
    }catch(error){if(host.isConnected)el('CopyStatus').textContent=error.message}
   }
  }catch(error){if(active(generation))status.textContent=error.message}
 }

 function listChoices(preferred){
  const query=el('Search').value.trim();
  choice.replaceChildren(...entries.filter(item=>(item.name+item.id).includes(query)).map(item=>{
   const missing=['battle','vs'].filter(key=>!item.available[key]);
   const note=missing.length?' · 待下载 '+missing.map(key=>key==='battle'?'对战':'VS').join(' / '):'';
   return option(item.name+' · '+item.id+note,item.id);
  }));
  if([...choice.options].some(item=>item.value===preferred))choice.value=preferred;
 }

 choice.onchange=scene.onchange=loadScene;
 layer.onchange=()=>{original.checked=false;clearReview();showLayer()};
 partSearch.oninput=renderParts;
 el('Search').oninput=()=>{
  const previous=choice.value;
  listChoices(previous);
  if(choice.value!==previous)loadScene();
 };
 try{
  entries=await leaderJSON('leader-list');
  if(!host.isConnected)return;
  if(!entries.length){status.textContent='请先在设置中连接游戏客户端。';return}
  listChoices('1223');await loadScene();
 }catch(error){if(host.isConnected)status.textContent=error.message}
}
