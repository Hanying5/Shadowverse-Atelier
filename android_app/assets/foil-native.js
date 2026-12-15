// Executes the GLES program supplied by the installed client. No foil effect is synthesized here.
async function foilNativeGL(canvas, face, material) {
 const gl=canvas.getContext('webgl2',{alpha:false,antialias:false});if(!gl)throw Error('需要 WebGL 2');
 const cleanup=[];let frame,stopped=false;
 function stop(){stopped=true;cancelAnimationFrame(frame);for(const fn of cleanup.splice(0))fn()}
 try{
  let source=material.program.replace(/^#version[^\n]*$/gm,'').replace(/#define HLSLCC_ENABLE_UNIFORM_BUFFERS 1/g,'#define HLSLCC_ENABLE_UNIFORM_BUFFERS 0').replace(/#define UNITY_SUPPORTS_UNIFORM_LOCATION 1/g,'#define UNITY_SUPPORTS_UNIFORM_LOCATION 0');
  function compile(type,stage){const s=gl.createShader(type);cleanup.push(()=>gl.deleteShader(s));gl.shaderSource(s,'#version 300 es\n#define '+stage+'\n'+source);gl.compileShader(s);if(!gl.getShaderParameter(s,gl.COMPILE_STATUS))throw Error(gl.getShaderInfoLog(s));return s}
  const program=gl.createProgram();cleanup.push(()=>gl.deleteProgram(program));gl.attachShader(program,compile(gl.VERTEX_SHADER,'VERTEX'));gl.attachShader(program,compile(gl.FRAGMENT_SHADER,'FRAGMENT'));gl.linkProgram(program);if(!gl.getProgramParameter(program,gl.LINK_STATUS))throw Error(gl.getProgramInfoLog(program));gl.useProgram(program);
  const vertices=new Float32Array([-1,-1,0,1, 1,-1,0,1, -1,1,0,1, 1,1,0,1]);
  function attribute(name,values,size){const at=gl.getAttribLocation(program,name);if(at<0)return;const buffer=gl.createBuffer();cleanup.push(()=>gl.deleteBuffer(buffer));gl.bindBuffer(gl.ARRAY_BUFFER,buffer);gl.bufferData(gl.ARRAY_BUFFER,new Float32Array(values),gl.STATIC_DRAW);gl.enableVertexAttribArray(at);gl.vertexAttribPointer(at,size,gl.FLOAT,false,0,0)}
  attribute('in_POSITION0',vertices,4);attribute('in_TEXCOORD0',[0,0,1,0,0,1,1,1],2);attribute('in_COLOR0',Array(16).fill(1),4);attribute('in_NORMAL0',[0,0,-1,0,0,-1,0,0,-1,0,0,-1],3);attribute('in_TANGENT0',[1,0,0,1,1,0,0,1,1,0,0,1,1,0,0,1],4);
  const identity=[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1],values={...material.values};
  for(const name of ['unity_ObjectToWorld','unity_WorldToObject','unity_MatrixV','unity_MatrixVP','unity_MatrixInvV','unity_MatrixP']){values[name]=identity;values['hlslcc_mtx4x4'+name]=identity}
  values.unity_OrthoParams=[0,0,0,1];values._WorldSpaceCameraPos=[0,0,-1];values.unity_WorldTransformParams=[1,1,1,1];
  const uniform=[];let unit=0;
  for(let i=0;i<gl.getProgramParameter(program,gl.ACTIVE_UNIFORMS);i++){
   const info=gl.getActiveUniform(program,i),name=info.name.replace(/\[0\]$/,''),location=gl.getUniformLocation(program,info.name);uniform.push({info,name,location});
   if(info.type===gl.SAMPLER_2D){if(unit>=gl.getParameter(gl.MAX_TEXTURE_IMAGE_UNITS))throw Error('材质贴图超过设备纹理单元上限');const image=name==='_MainTex'?face:material.textures[name]?await loadPicture(material.textures[name]):null;if(stopped)return stop;const tex=gl.createTexture();cleanup.push(()=>gl.deleteTexture(tex));gl.activeTexture(gl.TEXTURE0+unit);gl.bindTexture(gl.TEXTURE_2D,tex);gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL,true);gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_MIN_FILTER,gl.LINEAR);gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_MAG_FILTER,gl.LINEAR);gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_WRAP_S,name==='_MainTex'?gl.CLAMP_TO_EDGE:gl.REPEAT);gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_WRAP_T,name==='_MainTex'?gl.CLAMP_TO_EDGE:gl.REPEAT);if(image)gl.texImage2D(gl.TEXTURE_2D,0,gl.RGBA,gl.RGBA,gl.UNSIGNED_BYTE,image);else gl.texImage2D(gl.TEXTURE_2D,0,gl.RGBA,1,1,0,gl.RGBA,gl.UNSIGNED_BYTE,new Uint8Array([0,0,0,255]));gl.uniform1i(location,unit++);}
  }
  function set(u,value){if(!value)return;const l=u.location,t=u.info.type;if(t===gl.FLOAT)gl.uniform1fv(l,value);else if(t===gl.FLOAT_VEC2)gl.uniform2fv(l,value);else if(t===gl.FLOAT_VEC3)gl.uniform3fv(l,value.slice(0,3*u.info.size));else if(t===gl.FLOAT_VEC4)gl.uniform4fv(l,value);else if(t===gl.FLOAT_MAT4)gl.uniformMatrix4fv(l,false,value);else if(t===gl.INT||t===gl.BOOL)gl.uniform1iv(l,value.map(Math.trunc));}
  for(const u of uniform)set(u,values[u.name]);
  gl.disable(gl.DEPTH_TEST);gl.disable(gl.CULL_FACE);gl.disable(gl.BLEND);gl.viewport(0,0,canvas.width,canvas.height);
  const start=performance.now();function render(now){if(stopped)return;const t=(now-start)/1000;for(const u of uniform){if(u.name==='_Time')set(u,[t/20,t,t*2,t*3]);else if(u.name==='_SinTime')set(u,[Math.sin(t/8),Math.sin(t/4),Math.sin(t/2),Math.sin(t)]);else if(u.name==='_CosTime')set(u,[Math.cos(t/8),Math.cos(t/4),Math.cos(t/2),Math.cos(t)]);}gl.clearColor(0,0,0,1);gl.clear(gl.COLOR_BUFFER_BIT);gl.drawArrays(gl.TRIANGLE_STRIP,0,4);frame=requestAnimationFrame(render)}render(start);return stop;
 }catch(e){stop();throw e}
}
