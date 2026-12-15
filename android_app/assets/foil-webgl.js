async function foilWebGL(canvas, face, material, mask) {
 const layers=[...material.layers].sort((a,b)=>order(a)-order(b));
 function order(layer){return layer.kind.startsWith('_Back')?0:layer.kind.startsWith('_Middle')?1:2}
 const maps=await Promise.all([Promise.resolve(mask),material.secondary?loadPicture(material.secondary):null,
  ...material.distortion.map(d=>d?loadPicture(d.image):null),...layers.map(l=>loadPicture(l.image))]);
 const gl=canvas.getContext('webgl2',{alpha:false,antialias:false});
 if(!gl)throw Error('WebGL 2 不可用');
 const clean=[];
 let frame;
 function stop(){cancelAnimationFrame(frame);for(const release of clean.reverse())release()}
 try{
  const float=n=>Number.isFinite(n)?Number(n).toFixed(7):'0.0';
  const vec=(a,b)=>'vec2('+float(a)+','+float(b)+')';
  function uv(p){
   const a=p.angle*Math.PI/180;
   const u=p.u*Math.cos(a)-p.v*Math.sin(a),v=p.u*Math.sin(a)+p.v*Math.cos(a);
   if(p.radial||p.motion===4&&p.spiral){
    return 'radial('+vec(...p.scale)+','+vec(...p.offset)+','+vec(u,v)+','+
      float(p.rotation)+'*t,'+float(p.spiral)+','+(p.radial?'true':'false')+')';
   }
   return 'motion('+vec(...p.scale)+','+vec(...p.offset)+','+
    vec(p.motion===3?0:u,p.motion===3?0:v)+','+float(p.fixed*Math.PI/180)+'+'+
    float(p.motion===2?0:p.rotation*2*Math.PI)+'*t)';
  }
  const warp=material.distortion.map((d,i)=>d?
   '(texture(maps,vec3('+uv(d)+','+float(i+2)+')).rg*2.0-1.0)*'+vec(...d.intensity):'vec2(0.0)');
  const fragment=`#version 300 es
precision highp float;
precision highp sampler2DArray;
uniform sampler2D art;
uniform sampler2DArray maps;
uniform float t;
in vec2 p;
out vec4 result;
vec2 motion(vec2 scale,vec2 offset,vec2 scroll,float angle){
 float c=cos(angle),s=sin(angle);
 return (mat2(c,-s,s,c)*(p-0.5)+0.5)*scale+offset+scroll*t;
}
vec2 radial(vec2 scale,vec2 offset,vec2 scroll,float spin,float spiral,bool field){
 vec2 delta=(p-0.5)*vec2(1.0,1.15);
 float radius=length(delta);
 float angle=atan(delta.y,delta.x)/6.2831853+0.5;
 if(field)return vec2(angle,radius)*max(scale*100.0,vec2(1.0))+offset+scroll*t;
 return vec2(fract(angle+spin)*scale.x+offset.x,
             radius*scale.y+spiral*angle+offset.y)+scroll*t;
}
void main(){
 vec3 color=texture(art,p).rgb;
 vec3 primary=texture(maps,vec3(p,0.0)).rgb;
 vec3 secondary=texture(maps,vec3(p,1.0)).rgb;
 vec2 warp1=${warp[0]}, warp2=${warp[1]};
 ${layers.map((l,i)=>{
   const channel='rgb'[order(l)];
   const coverage=material.secondary?'max(primary.'+channel+',secondary.'+channel+'*0.5)':'primary.'+channel;
   const pulse=l.flash?'mix('+float(l.minimum)+','+float(l.maximum)+',0.5-0.5*cos(t*'+float(l.speed*2*Math.PI)+'))':'1.0';
   const displacement=l.warp===1?'+warp1':l.warp===2?'+warp2':l.warp===3?'+warp1+warp2':'';
   return `{
    vec4 effect=texture(maps,vec3(${uv(l)}${displacement},${float(i+4)}));
    float strength=clamp(${coverage}*${pulse}*${float(l.alpha)},0.0,1.0);
    ${l.blend===3?'color=mix(color,effect.rgb,strength*effect.a);':l.blend===2?'color=1.0-(1.0-color)*(1.0-effect.rgb*effect.a*strength);':'color+=effect.rgb*effect.a*strength;'}
   }`;
 }).join('\n')}
 result=vec4(clamp(color,0.0,1.0),1.0);
}`;
  function compile(type,source){
   const shader=gl.createShader(type);clean.push(()=>gl.deleteShader(shader));
   gl.shaderSource(shader,source);gl.compileShader(shader);
   if(!gl.getShaderParameter(shader,gl.COMPILE_STATUS))throw Error(gl.getShaderInfoLog(shader));
   return shader;
  }
  const program=gl.createProgram();clean.push(()=>gl.deleteProgram(program));
  gl.attachShader(program,compile(gl.VERTEX_SHADER,`#version 300 es
out vec2 p;
void main(){
 vec2 xy=vec2((gl_VertexID<<1)&2,gl_VertexID&2);
 p=vec2(xy.x,1.0-xy.y);
 gl_Position=vec4(xy*2.0-1.0,0,1);
}`));
  gl.attachShader(program,compile(gl.FRAGMENT_SHADER,fragment));gl.linkProgram(program);
  if(!gl.getProgramParameter(program,gl.LINK_STATUS))throw Error(gl.getProgramInfoLog(program));
  gl.useProgram(program);
  function bind(unit,target,name){
   const texture=gl.createTexture();clean.push(()=>gl.deleteTexture(texture));
   gl.activeTexture(gl.TEXTURE0+unit);gl.bindTexture(target,texture);
   for(const param of [gl.TEXTURE_MIN_FILTER,gl.TEXTURE_MAG_FILTER])gl.texParameteri(target,param,gl.LINEAR);
   gl.uniform1i(gl.getUniformLocation(program,name),unit);
  }
  bind(0,gl.TEXTURE_2D,'art');
  gl.texImage2D(gl.TEXTURE_2D,0,gl.RGBA,gl.RGBA,gl.UNSIGNED_BYTE,face);
  bind(1,gl.TEXTURE_2D_ARRAY,'maps');
  const tile=document.createElement('canvas'),size=384;tile.width=tile.height=size;
  const ctx=tile.getContext('2d');
  gl.texStorage3D(gl.TEXTURE_2D_ARRAY,1,gl.RGBA8,size,size,maps.length);
  maps.forEach((image,i)=>{
   ctx.clearRect(0,0,size,size);
   if(image)ctx.drawImage(image,0,0,size,size);
   else if(i===0){ctx.fillStyle='#616161';ctx.fillRect(0,0,size,size)}
   gl.texSubImage3D(gl.TEXTURE_2D_ARRAY,0,0,0,i,size,size,1,gl.RGBA,gl.UNSIGNED_BYTE,tile);
  });
  if(gl.getError()!==gl.NO_ERROR)throw Error('WebGL 纹理上传失败');
  const time=gl.getUniformLocation(program,'t'),start=performance.now();
  gl.viewport(0,0,canvas.width,canvas.height);
  function render(now){
   gl.uniform1f(time,(now-start)/1000);gl.drawArrays(gl.TRIANGLES,0,3);
   frame=requestAnimationFrame(render);
  }
  render(start);
  return stop;
 }catch(error){stop();throw error}
}

