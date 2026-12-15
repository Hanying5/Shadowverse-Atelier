package com.atelier.android;
import android.graphics.Bitmap;
import java.io.*;

/** Update embedded low-quality copies of split artwork together with the independent high texture. */
final class LayerTextures {
    static byte[] replace(byte[] plain,String name,Bitmap image)throws IOException{
        return replace(plain,name,null,null,image);
    }
    static byte[] replace(byte[] plain,String name,String preferredFile,Long objectId,Bitmap image)throws IOException{
        BundleArchive bundle=new BundleArchive(plain);int count=0;
        for(String path:bundle.files.keySet())if((bundle.flags.get(path)&4)!=0&&(preferredFile==null||preferredFile.equals(path))){SerializedAssets file=new SerializedAssets(bundle.files.get(path));
            for(SerializedAssets.Entry entry:file.objects)if(entry.type==28){UnityTree.Value tree=file.tree(entry);if(!tree.get("m_Name").text.equals(name)||(objectId!=null&&entry.id!=objectId))continue;count++;
                int w=(int)tree.get("m_Width").number(),h=(int)tree.get("m_Height").number();if(w<1||h<1||(long)w*h>16*1024*1024)throw new IOException("图层副本尺寸无效");
                Bitmap scaled=Bitmap.createScaledBitmap(image,w,h,true);byte[] rgba=new byte[w*h*4];int[] row=new int[w];int pos=0;
                for(int y=h-1;y>=0;y--){scaled.getPixels(row,0,w,0,y,w,1);for(int color:row){rgba[pos++]=(byte)(color>>>16);rgba[pos++]=(byte)(color>>>8);rgba[pos++]=(byte)color;rgba[pos++]=(byte)(color>>>24);}}
                if(scaled!=image)scaled.recycle();tree.get("m_TextureFormat").number(4);tree.get("m_MipCount").number(1);tree.get("m_CompleteImageSize").number(rgba.length);tree.get("image data").bytes=rgba;
                UnityTree.Value stream=tree.optional("m_StreamData");if(stream!=null){stream.get("offset").number(0);stream.get("size").number(0);stream.get("path").text="";}
                file.save(entry,tree);
            }
            bundle.files.put(path,file.encode());
        }
        if(count!=1)throw new IOException("低画质图层副本无法唯一定位："+name);return bundle.encode();
    }
}
