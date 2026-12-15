package com.atelier.android;

import android.content.Context;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import java.nio.*;
import java.util.function.Consumer;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** Preview the Android game's first mip level using the device's ASTC sampler. */
final class TextureView extends GLSurfaceView implements GLSurfaceView.Renderer {
    private final TextureBundle texture;
    private final Consumer<String> failure;
    private final float aspect;
    private int program;
    private final FloatBuffer quad;
    TextureView(Context context,TextureBundle texture,float aspect,Consumer<String> failure){
        super(context);
        this.texture=texture;this.aspect=aspect;this.failure=failure;
        quad=ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(new float[]{-1,-1,1,-1,-1,1,1,1}).position(0);
        setEGLContextClientVersion(2);setRenderer(this);setRenderMode(RENDERMODE_WHEN_DIRTY);
    }
    private static int shader(int type,String body){
        int shader=GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader,body);GLES20.glCompileShader(shader);
        int[] ok=new int[1];GLES20.glGetShaderiv(shader,GLES20.GL_COMPILE_STATUS,ok,0);
        if(ok[0]==0)throw new IllegalStateException(GLES20.glGetShaderInfoLog(shader));
        return shader;
    }
    public void onSurfaceCreated(GL10 gl,EGLConfig config){
        try{
            int vertex=shader(GLES20.GL_VERTEX_SHADER,"attribute vec2 pos;varying vec2 uv;void main(){uv=pos*.5+.5;gl_Position=vec4(pos,0.,1.);}");
            int fragment=shader(GLES20.GL_FRAGMENT_SHADER,"precision mediump float;varying vec2 uv;uniform sampler2D pic;void main(){vec4 c=texture2D(pic,uv);gl_FragColor=vec4(mix(vec3(.08),c.rgb,c.a),1.);}");
            program=GLES20.glCreateProgram();GLES20.glAttachShader(program,vertex);GLES20.glAttachShader(program,fragment);
            GLES20.glLinkProgram(program);GLES20.glDeleteShader(vertex);GLES20.glDeleteShader(fragment);
            int[] id=new int[1];GLES20.glGetProgramiv(program,GLES20.GL_LINK_STATUS,id,0);
            if(id[0]==0)throw new IllegalStateException(GLES20.glGetProgramInfoLog(program));
            GLES20.glGenTextures(1,id,0);GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,id[0]);
            GLES20.glTexParameteri(3553,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR);
            GLES20.glTexParameteri(3553,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR);
            GLES20.glTexParameteri(3553,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(3553,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE);
            int f=texture.format,w=texture.width,h=texture.height,size;
            byte[] data=texture.pixels();
            if(f==4){
                size=w*h*4;
                GLES20.glTexImage2D(3553,0,GLES20.GL_RGBA,w,h,0,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,bytes(data,size));
            }else{
                int[] blocks={4,5,6,8,10,12},formats={0x93b0,0x93b2,0x93b4,0x93b7,0x93bb,0x93bd};
                int index=f>=54?f-54:f-48;
                if(index<0||index>=blocks.length||!GLES20.glGetString(GLES20.GL_EXTENSIONS).contains("texture_compression_astc_ldr"))
                    throw new IllegalStateException("设备无法预览此纹理格式 "+f);
                int b=blocks[index];
                size=((w+b-1)/b)*((h+b-1)/b)*16;
                GLES20.glCompressedTexImage2D(3553,0,formats[index],w,h,0,size,bytes(data,size));
            }
            if(GLES20.glGetError()!=0)throw new IllegalStateException("显卡未能加载贴图");
        }catch(RuntimeException e){program=0;post(()->failure.accept(e.getMessage()));}
    }
    private static ByteBuffer bytes(byte[] data,int size){
        ByteBuffer buffer=ByteBuffer.allocateDirect(size);buffer.put(data,0,size);buffer.position(0);return buffer;
    }
    public void onSurfaceChanged(GL10 gl,int width,int height){
        int w=Math.min(width,Math.round(height*aspect)),h=Math.round(w/aspect);
        GLES20.glViewport((width-w)/2,(height-h)/2,w,h);
    }
    public void onDrawFrame(GL10 gl){
        GLES20.glClearColor(.08f,.08f,.08f,1);GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        if(program==0)return;
        GLES20.glUseProgram(program);
        int pos=GLES20.glGetAttribLocation(program,"pos");
        GLES20.glEnableVertexAttribArray(pos);
        GLES20.glVertexAttribPointer(pos,2,GLES20.GL_FLOAT,false,0,quad);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4);
    }
}
