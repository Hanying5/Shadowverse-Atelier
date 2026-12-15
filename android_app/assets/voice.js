'use strict';
const voiceRows=new Map();
let audioContext,playingVoice;
function stopVoice(){
 const active=playingVoice;
 if(!active)return;
 playingVoice=null;
 cancelAnimationFrame(active.frame);
 active.node.onended=null;
 active.node.stop();
 active.node.disconnect();active.gain.disconnect();active.fft.disconnect();
 active.row.play.textContent='试听';
 active.row.draw();
}
document.addEventListener('visibilitychange',()=>{if(document.hidden)stopVoice()});
window.addEventListener('pagehide',stopVoice);

function voiceSaved(index,percent,replaced){
 document.body.inert=false;
 const row=voiceRows.get(index);
 if(!row)return;
 row.saved=percent;
 row.slider.value=percent;
 row.note.textContent=replaced?'已替换 · 待写入':'音量已调整 · 待写入';
 if(replaced){
  stopVoice();
  row.revision++;
  row.buffer=row.pending=row.peaks=null;
  row.load();
 }
 row.draw();
}
function voiceFailed(index){
 document.body.inert=false;
 const row=voiceRows.get(index);
 if(!row)return;
 row.slider.value=row.saved;
 row.note.textContent='修改未保存';
 row.draw();
}
const voiceObserver=new IntersectionObserver(entries=>{
 for(const entry of entries){
  const row=voiceRows.get(+entry.target.dataset.track);
  row.visible=entry.isIntersecting;
  if(row.visible&&!row.peaks)row.load();
  if(!row.visible)row.buffer=null;
 }
},{rootMargin:'160px'});

function voiceControls(element,index,play,replace){
 const box=document.createElement('div');
 box.className='voice-meter';
 box.innerHTML='<canvas width="600" height="152" aria-label="语音波形与实时频谱"></canvas><label>音量<input type="range" min="0" max="200" step="1" value="100" disabled><output>100%</output></label><div role="status"></div>';
 element.insertBefore(box,play.parentNode);
 const canvas=box.querySelector('canvas'),ctx=canvas.getContext('2d');
 const slider=box.querySelector('input'),output=box.querySelector('output'),note=box.lastElementChild;
 const row={play,slider,note,draw,load,saved:100,revision:0};
 voiceRows.set(index,row);
 element.dataset.track=index;
 voiceObserver.observe(element);

 function draw(){
  const volume=+slider.value/100;
  output.value=slider.value+'%';
  const active=playingVoice?.row===row?playingVoice:null;
  ctx.clearRect(0,0,600,152);
  if(!row.peaks)return;
  const mid=active?46:76;
  const progress=active?(audioContext.currentTime-active.start)/active.node.buffer.duration:0;
  if(active)active.gain.gain.value=volume;
  row.peaks.forEach((peak,i)=>{
   const height=Math.max(1,Math.min(1,peak*volume)*(mid-6));
   ctx.fillStyle=i<progress*150?'#0d419a':'#6198f5';
   ctx.fillRect(i*4,mid-height,3,height*2);
  });
  if(!active)return;
  active.fft.getByteFrequencyData(active.bins);
  ctx.fillStyle='#245aca';
  for(let i=0;i<60;i++){
   const from=Math.floor(256**(i/60))-1,to=Math.floor(256**((i+1)/60));
   let level=0;
   for(let k=from;k<to;k++)level=Math.max(level,active.bins[k]);
   const h=level*54/255;
   ctx.fillRect(i*10,148-h,7,h);
  }
 }
 function load(){
  if(row.buffer)return Promise.resolve(row.buffer);
  if(row.pending)return row.pending;
  const revision=row.revision;
  slider.disabled=true;
  row.pending=(async()=>{
   try{
    audioContext??=new AudioContext();
    const response=await fetch('https://atelier.invalid/voice/'+index+'?v='+revision,{cache:'no-store'});
    const buffer=await audioContext.decodeAudioData(await response.arrayBuffer());
    if(revision!==row.revision)return;
    const peaks=new Float32Array(150);
    for(let c=0;c<buffer.numberOfChannels;c++){
     const data=buffer.getChannelData(c);
     for(let i=0;i<data.length;i++){
      const bin=Math.floor(i*150/data.length);
      peaks[bin]=Math.max(peaks[bin],Math.abs(data[i]));
     }
    }
    row.peaks=peaks;
    if(row.visible)row.buffer=buffer;
    if(row.failed)note.textContent='';
    row.failed=false;
    slider.disabled=false;draw();
    return buffer;
   }catch(e){
    if(revision===row.revision){row.failed=true;note.textContent='波形读取失败，点试听使用系统播放器'}
   }finally{if(revision===row.revision)row.pending=null}
  })();
  return row.pending;
 }
 slider.oninput=draw;
 slider.onchange=()=>{
  if(+slider.value===row.saved)return;
  note.textContent='正在保存音量…';
  document.body.inert=true;
  Atelier.volume(index,+slider.value);
 };
 play.onclick=async()=>{
  const same=playingVoice?.row===row;
  stopVoice();
  if(same)return;
  const request=++voiceRequest;
  const decoded=load();
  await audioContext?.resume();
  const buffer=await decoded;
  if(request!==voiceRequest||document.hidden)return;
  if(!buffer){Atelier.voice(index,false);return}
  const node=audioContext.createBufferSource(),gain=audioContext.createGain(),fft=audioContext.createAnalyser();
  fft.fftSize=512;
  node.buffer=buffer;
  node.connect(gain).connect(fft).connect(audioContext.destination);
  const active=playingVoice={row,node,gain,fft,bins:new Uint8Array(256),start:audioContext.currentTime};
  play.textContent='停止';
  node.onended=()=>{if(playingVoice===active)stopVoice()};
  function tick(){draw();active.frame=requestAnimationFrame(tick)}
  tick();node.start();
 };
 replace.onclick=()=>{voiceRequest++;stopVoice();Atelier.voice(index,true)};
}
let voiceRequest=0;
