package com.atelier.android;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** UnityFS v8 streamed Texture2D bundles used by the Android card catalog. */
final class TextureBundle extends BundleArchive {
    private String diagnosticTexture;
    private final byte[] serialized;
    final int width,height,format;
    private final String stream;
    private final int fields,streamSize;
    private SerializedAssets genericFile;private SerializedAssets.Entry genericEntry;private UnityTree.Value genericTree;private String genericName;private byte[] genericPixels;

    static void crypt(byte[] data,byte[] base,long seed){
        for(int i=256;i<data.length;i++)
            data[i]^=base[(i/8)%base.length]^(byte)(seed>>>(8*(i%8)));
    }
    TextureBundle(byte[] data,String texture)throws IOException{
        this(data,texture,null);
    }
    TextureBundle(byte[] data,String texture,String preferredFile)throws IOException{
        super(data);diagnosticTexture=texture;
        byte[] meta=null;String streamName=null;int field=-1,sizePos=-1;
        byte[] name=texture.getBytes(StandardCharsets.UTF_8);
        for(Map.Entry<String,byte[]> entry:files.entrySet()){
            if(preferredFile!=null)break;
            if((flags.get(entry.getKey())&4)==0)continue;
            if(preferredFile!=null&&!preferredFile.equals(entry.getKey()))continue;
            byte[] buf=entry.getValue();
            ByteBuffer le=ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
            for(int i=0;i<buf.length-140-name.length;i+=4){
                if(le.getInt(i)!=name.length)continue;
                boolean same=true;
                for(int j=0;j<name.length;j++)if(buf[i+4+j]!=name[j]){same=false;break;}
                if(!same)continue;
                int f=align(i+4+name.length,4)+8;
                // Stream offset, size and aligned archive path terminate the Texture2D record.
                for(int j=f+64;j<Math.min(buf.length-16,f+224);j+=4){
                    int pathLength=le.getInt(j+12);
                    if(pathLength<10||pathLength>512||j+16+pathLength>buf.length||le.getLong(j)!=0)continue;
                    String path=new String(buf,j+16,pathLength,StandardCharsets.UTF_8);
                    String node=path.substring(path.lastIndexOf('/')+1);
                    byte[] payload=files.get(node);
                    if(!path.startsWith("archive:/")||payload==null||payload.length!=le.getInt(j+8)||payload.length!=le.getInt(f+8))continue;
                    if(meta!=null)throw new IOException("贴图记录不唯一");
                    meta=buf;streamName=node;field=f;sizePos=j+8;break;
                }
            }
        }
        if(meta==null){
            String expected=texture.replaceFirst("_[0-9]+_M$|_M$","");int best=-1;boolean matched=false;
            for(String file:files.keySet())if((flags.get(file)&4)!=0&&(preferredFile==null||file.equals(preferredFile))){SerializedAssets source=new SerializedAssets(files.get(file));for(SerializedAssets.Entry entry:source.objects)if(entry.type==28){UnityTree.Value tree=source.tree(entry);String found=tree.get("m_Name").text;int area=Math.toIntExact(tree.get("m_Width").number()*tree.get("m_Height").number());boolean exact=found.equals(texture)||found.equals(expected);if(!matched&&(exact||genericTree==null||best<area)){matched=exact;genericFile=source;genericEntry=entry;genericTree=tree;genericName=file;best=area;}if(exact)break;}}
            if(genericTree==null)throw new IOException("资源中没有可编辑卡图："+texture);
            width=(int)genericTree.get("m_Width").number();height=(int)genericTree.get("m_Height").number();format=(int)genericTree.get("m_TextureFormat").number();
            if(width<1||height<1||(long)width*height>LIMIT/4)throw new IOException("无效的贴图尺寸");
            genericPixels=genericTree.get("image data").bytes;UnityTree.Value streaming=genericTree.optional("m_StreamData");
            if(genericPixels.length==0&&streaming!=null){String path=streaming.get("path").text;byte[] payload=files.get(path.substring(path.lastIndexOf('/')+1));long offset=streaming.get("offset").number(),size=streaming.get("size").number();if(payload==null||offset<0||size<0||offset>payload.length-size)throw new IOException("卡图流数据缺失");genericPixels=Arrays.copyOfRange(payload,(int)offset,(int)(offset+size));}
            serialized=null;fields=streamSize=-1;stream=null;return;
        }
        serialized=meta;fields=field;stream=streamName;streamSize=sizePos;
        ByteBuffer le=ByteBuffer.wrap(meta).order(ByteOrder.LITTLE_ENDIAN);
        width=le.getInt(field);height=le.getInt(field+4);format=le.getInt(field+16);
        if(width<1||height<1||(long)width*height>LIMIT/4)throw new IOException("无效的贴图尺寸");
    }
    private static native int[] decodeAstc(byte[] data,int width,int height,int block);
    android.graphics.Bitmap bitmap()throws IOException{
        byte[] data=pixels();int[] argb;
        if(format==10||format==12){
            argb=BlockColors.decode(data,width,height,format==12);
        }else if(format==4||format==5||format==14){
            if((long)width*height*4>data.length)throw new IOException("RGBA 像素不完整");
            argb=new int[width*height];
            for(int i=0;i<argb.length;i++){
                int pos=((height-1-i/width)*width+i%width)*4;
                if(format==5)argb[i]=(data[pos]&255)<<24|(data[pos+1]&255)<<16|(data[pos+2]&255)<<8|data[pos+3]&255;
                else if(format==14)argb[i]=(data[pos+3]&255)<<24|(data[pos+2]&255)<<16|(data[pos+1]&255)<<8|data[pos]&255;
                else argb[i]=(data[pos+3]&255)<<24|(data[pos]&255)<<16|(data[pos+1]&255)<<8|data[pos+2]&255;
            }
        }else if(format==3||format==1){
            int stride=format==3?3:1;if((long)width*height*stride>data.length)throw new IOException("像素不完整");argb=new int[width*height];
            for(int i=0;i<argb.length;i++){int p=((height-1-i/width)*width+i%width)*stride;argb[i]=format==3?0xff000000|(data[p]&255)<<16|(data[p+1]&255)<<8|data[p+2]&255:(data[p]&255)<<24|0xffffff;}
        }else if(format==34){
            if((long)((width+3)/4)*((height+3)/4)*8>data.length)throw new IOException("ETC1 像素不完整");
            java.nio.ByteBuffer input=java.nio.ByteBuffer.allocateDirect(data.length);input.put(data).rewind();java.nio.ByteBuffer output=java.nio.ByteBuffer.allocateDirect(width*height*3);android.opengl.ETC1.decodeImage(input,output,width,height,3,width*3);argb=new int[width*height];
            for(int i=0;i<argb.length;i++){int p=((height-1-i/width)*width+i%width)*3;argb[i]=0xff000000|(output.get(p)&255)<<16|(output.get(p+1)&255)<<8|output.get(p+2)&255;}
        }else{
            int index=format>=54?format-54:format-48;
            if(index<0||index>=6)throw new IOException("无法解码贴图格式 "+format);
            System.loadLibrary("atelier_voice");
            Diagnostics.textureDecode(diagnosticTexture,width,height,format,data.length);
            argb=decodeAstc(data,width,height,new int[]{4,5,6,8,10,12}[index]);
            if(argb==null)throw new IOException("ASTC 贴图无法解码");
        }
        return android.graphics.Bitmap.createBitmap(argb,width,height,android.graphics.Bitmap.Config.ARGB_8888);
    }
    byte[] pixels(){return genericTree==null?files.get(stream):genericPixels;}
    byte[] replace(byte[] rgba)throws IOException{
        if(rgba.length!=width*height*4)throw new IOException("图像尺寸不符");
        return packPixels(rgba,width,height,4,1);
    }
    byte[] transplant(TextureBundle donor)throws IOException{
        int mips=donor.genericTree==null?ByteBuffer.wrap(donor.serialized).order(ByteOrder.LITTLE_ENDIAN).getInt(donor.fields+20):(int)donor.genericTree.get("m_MipCount").number();
        return packPixels(donor.pixels(),donor.width,donor.height,donor.format,mips);
    }
    private byte[] packPixels(byte[] pixels,int w,int h,int textureFormat,int mips)throws IOException{
        if(genericTree!=null){genericTree.get("m_Width").number(w);genericTree.get("m_Height").number(h);genericTree.get("m_CompleteImageSize").number(pixels.length);genericTree.get("m_TextureFormat").number(textureFormat);genericTree.get("m_MipCount").number(mips);genericTree.get("image data").bytes=pixels;UnityTree.Value streaming=genericTree.optional("m_StreamData");if(streaming!=null){streaming.get("path").text="";streaming.get("size").number(0);streaming.get("offset").number(0);}genericFile.save(genericEntry,genericTree);files.put(genericName,genericFile.encode());return encode();}
        ByteBuffer meta=ByteBuffer.wrap(serialized).order(ByteOrder.LITTLE_ENDIAN);
        meta.putInt(fields,w);meta.putInt(fields+4,h);meta.putInt(fields+8,pixels.length);
        meta.putInt(fields+16,textureFormat);meta.putInt(fields+20,mips);meta.putInt(streamSize,pixels.length);
        files.put(stream,pixels);
        return encode();
    }
}
