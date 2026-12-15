package com.atelier.android;
import java.nio.file.*;
/** Run on a decrypted generated UnityFS material fixture; contains no game data. */
public class MaterialRuntimeProbe {
 public static void main(String[] args)throws Exception{
  BundleArchive bundle=new BundleArchive(Files.readAllBytes(Paths.get(args[0])));int textures=0;
  for(String name:bundle.files.keySet())if((bundle.flags.get(name)&4)!=0){SerializedAssets file=new SerializedAssets(bundle.files.get(name));long previous=Long.MIN_VALUE;
   for(SerializedAssets.Entry e:file.objects){if(e.id<=previous)throw new AssertionError("Unsorted or duplicate PathID");previous=e.id;
    if(e.type!=21)continue;for(UnityTree.Value env:file.tree(e).get("m_SavedProperties").get("m_TexEnvs").array().children){if(env.get("first").text.equals("_MainTex"))continue;UnityTree.Value ptr=env.get("second").get("m_Texture");long id=ptr.get("m_PathID").number();if(id==0)continue;if(ptr.get("m_FileID").number()!=0)throw new AssertionError("Effect is not local");boolean found=false;for(SerializedAssets.Entry t:file.objects)if(t.id==id&&t.type==28){UnityTree.Value tex=file.tree(t),stream=tex.optional("m_StreamData");if(stream!=null&&stream.get("size").number()!=0)throw new AssertionError("Effect has external pixel stream");if(tex.get("image data").bytes.length==0)throw new AssertionError("Empty pixels");found=true;textures++;}if(!found)throw new AssertionError("Missing Texture2D");}
   }
  }if(textures==0)throw new AssertionError("No effect textures tested");System.out.println("PASS local effects with embedded pixels and ordered PathIDs: "+textures);
 }
}
