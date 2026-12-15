package com.atelier.android;
import java.io.*;
import java.util.*;
import java.util.regex.*;

/** Transplants Android-native material state, dependencies and premium animation textures together. */
final class MaterialResources {
    static boolean hasEffect(byte[] encrypted,byte[] key,long seed)throws Exception{
        byte[] raw=encrypted.clone();TextureBundle.crypt(raw,key,seed);BundleArchive bundle=new BundleArchive(raw);
        for(String name:bundle.files.keySet())if((bundle.flags.get(name)&4)!=0){SerializedAssets file=new SerializedAssets(bundle.files.get(name));for(SerializedAssets.Entry entry:file.objects)if(entry.type==21){UnityTree.Value tree=file.tree(entry),props=tree.get("m_SavedProperties");for(UnityTree.Value pair:props.get("m_TexEnvs").array().children){String slot=pair.get("first").text;if(!slot.equals("_MainTex")&&!slot.equals("_MaskTex")&&pair.get("second").get("m_Texture").get("m_PathID").number()!=0)return true;}}}
        return false;
    }
    static String shaderKey(byte[] encrypted,byte[] key,long seed)throws Exception{
        byte[] raw=encrypted.clone();TextureBundle.crypt(raw,key,seed);BundleArchive bundle=new BundleArchive(raw);
        for(String name:bundle.files.keySet())if((bundle.flags.get(name)&4)!=0){SerializedAssets file=new SerializedAssets(bundle.files.get(name));for(SerializedAssets.Entry entry:file.objects)if(entry.type==21){UnityTree.Value p=file.tree(entry).get("m_Shader");int i=(int)p.get("m_FileID").number();return (i==0?name:file.externals.get(i-1)).toLowerCase(Locale.ROOT)+":"+p.get("m_PathID").number();}}
        throw new IOException("没有材质着色器");
    }
    static byte[] replacement(HomeResources.Source source,String target,String donor,TextureBundle main)throws Exception{
        // Same strategy as desktop foil.replacement: retain target container, material ID and main pointer.
        if(target.equals(donor)&&main==null)return donorBundle(source,target,donor,null);
        byte[] raw=source.original(target);TextureBundle.crypt(raw,source.key(),source.seed(target));BundleArchive targetBundle=new BundleArchive(raw);
        byte[] donorBytes=donorBundle(source,donor,donor,null);TextureBundle.crypt(donorBytes,source.key(),source.seed(donor));BundleArchive donorArchive=new BundleArchive(donorBytes);
        String targetFile=null,donorFile=null;SerializedAssets dst=null,src=null;long targetId=0,sourceId=0;
        for(String n:targetBundle.files.keySet())if((targetBundle.flags.get(n)&4)!=0){SerializedAssets f=new SerializedAssets(targetBundle.files.get(n));for(SerializedAssets.Entry e:f.objects)if(e.type==21){targetFile=n;dst=f;targetId=e.id;break;}if(dst!=null)break;}
        for(String n:donorArchive.files.keySet())if((donorArchive.flags.get(n)&4)!=0){SerializedAssets f=new SerializedAssets(donorArchive.files.get(n));for(SerializedAssets.Entry e:f.objects)if(e.type==21){donorFile=n;src=f;sourceId=e.id;break;}if(src!=null)break;}
        if(dst==null||src==null)throw new IOException("缺少来源或目标材质");
        SerializedAssets.Entry targetEntry=null,sourceEntry=null;for(SerializedAssets.Entry e:dst.objects)if(e.id==targetId)targetEntry=e;for(SerializedAssets.Entry e:src.objects)if(e.id==sourceId)sourceEntry=e;
        UnityTree.Value targetMat=dst.tree(targetEntry),sourceMat=src.tree(sourceEntry),mainPointer=null;
        for(UnityTree.Value p:targetMat.get("m_SavedProperties").get("m_TexEnvs").array().children)if(p.get("first").text.equals("_MainTex"))mainPointer=p.get("second").get("m_Texture");if(mainPointer==null)throw new IOException("目标材质没有主图引用");
        UnityTree.Value shader=sourceMat.get("m_Shader");int shaderFile=(int)shader.get("m_FileID").number();if(shaderFile<1||shaderFile>src.externals.size())throw new IOException("来源使用私有着色器，未写入更改");String shaderPath=src.externals.get(shaderFile-1);int targetShader=0;for(int i=0;i<dst.externals.size();i++)if(dst.externals.get(i).equalsIgnoreCase(shaderPath))targetShader=i+1;if(targetShader==0){dst=new SerializedAssets(dst.appendExternal(src.externalRecords.get(shaderFile-1)));targetShader=dst.externals.size();}shader.get("m_FileID").number(targetShader);
        for(UnityTree.Value pair:sourceMat.get("m_SavedProperties").get("m_TexEnvs").array().children){UnityTree.Value pointer=pair.get("second").get("m_Texture");if(pair.get("first").text.equals("_MainTex")){pointer.get("m_FileID").number(mainPointer.get("m_FileID").number());pointer.get("m_PathID").number(mainPointer.get("m_PathID").number());continue;}long id=pointer.get("m_PathID").number();if(id==0)continue;if(pointer.get("m_FileID").number()!=0)throw new IOException("来源特效贴图未内嵌");SerializedAssets.Entry texture=null;for(SerializedAssets.Entry e:src.objects)if(e.id==id&&e.type==28)texture=e;if(texture==null)throw new IOException("来源特效贴图缺失");UnityTree.Value textureCopy=src.tree(texture);UnityTree.Value stream=textureCopy.optional("m_StreamData");if(stream!=null&&stream.get("size").number()>0){String streamPath=stream.get("path").text;byte[] pixels=donorArchive.files.get(streamPath.substring(streamPath.lastIndexOf('/')+1));long offset=stream.get("offset").number(),length=stream.get("size").number();if(pixels==null||offset<0||length<0||offset>pixels.length-length)throw new IOException("来源闪卡像素流缺失，未写入更改");textureCopy.get("image data").bytes=Arrays.copyOfRange(pixels,(int)offset,(int)(offset+length));stream.get("path").text="";stream.get("size").number(0);stream.get("offset").number(0);}textureCopy.get("m_Name").text+="_atelier_"+UUID.randomUUID().toString().replace("-","");dst=new SerializedAssets(dst.appendTexture(src,texture,UnityTree.write(textureCopy)));pointer.get("m_FileID").number(0);pointer.get("m_PathID").number(dst.objects.get(dst.objects.size()-1).id);}
        for(String field:new String[]{"m_Shader","m_SavedProperties","m_ValidKeywords","m_InvalidKeywords","m_ShaderKeywords","disabledShaderPasses","m_CustomRenderQueue","m_LightmapFlags","m_EnableInstancingVariants","m_DoubleSidedGI"}){UnityTree.Value from=sourceMat.optional(field),to=targetMat.optional(field);if(from!=null&&to!=null){int index=targetMat.children.indexOf(to);targetMat.children.set(index,UnityTree.read(to.node,UnityTree.write(from)));}}
        for(SerializedAssets.Entry e:dst.objects)if(e.id==targetId){dst.save(e,targetMat);break;}targetBundle.files.put(targetFile,dst.encode());
        if(main!=null){int index=(int)mainPointer.get("m_FileID").number();String file=targetFile;if(index>0){file=dst.externals.get(index-1);file=file.substring(file.lastIndexOf('/')+1);}if(targetBundle.files.containsKey(file)){SerializedAssets f=new SerializedAssets(targetBundle.files.get(file));for(SerializedAssets.Entry e:f.objects)if(e.id==mainPointer.get("m_PathID").number()&&e.type==28){TextureBundle edited=new TextureBundle(targetBundle.encode(),f.tree(e).get("m_Name").text,file);targetBundle=new BundleArchive(edited.transplant(main));break;}}}
        byte[] result=targetBundle.encode();TextureBundle.crypt(result,source.key(),source.seed(target));return result;
    }
    static byte[] donorBundle(HomeResources.Source source,String target,String donor,TextureBundle main)throws Exception{
        byte[] bytes=source.original(donor);TextureBundle.crypt(bytes,source.key(),source.seed(donor));BundleArchive bundle=new BundleArchive(bytes);
        Set<String> seen=new HashSet<>();ArrayDeque<String> queue=new ArrayDeque<>(source.dependencies(donor));
        while(!queue.isEmpty()){
            String resource=queue.removeFirst();if(resource.equals("shader")||resource.equals(donor)||!seen.add(resource))continue;
            byte[] raw=source.original(resource);TextureBundle.crypt(raw,source.key(),source.seed(resource));BundleArchive dependency=new BundleArchive(raw);
            for(String file:dependency.files.keySet()){if(bundle.files.containsKey(file)&&!Arrays.equals(bundle.files.get(file),dependency.files.get(file)))throw new IOException("闪卡依赖资源重名");bundle.files.put(file,dependency.files.get(file));bundle.flags.put(file,dependency.flags.get(file));}queue.addAll(source.dependencies(resource));
        }
        String mainTexture=null,mainFile=null;boolean container=false;
        for(String name:new ArrayList<>(bundle.files.keySet()))if((bundle.flags.get(name)&4)!=0){SerializedAssets file=new SerializedAssets(bundle.files.get(name));
            for(SerializedAssets.Entry entry:file.objects)if(entry.type==21){UnityTree.Value mat=file.tree(entry);String old=mat.get("m_Name").text;
                if(old.equals(donor.substring(donor.lastIndexOf('/')+1))||old.equals(donor.substring(donor.lastIndexOf('/')+1).replaceFirst("_M$","")))mat.get("m_Name").text=target.substring(target.lastIndexOf('/')+1).replaceFirst("_M$","");
                if(main!=null)for(UnityTree.Value pair:mat.get("m_SavedProperties").get("m_TexEnvs").array().children)if(pair.get("first").text.equals("_MainTex")){
                    UnityTree.Value pointer=pair.get("second").get("m_Texture");int fileId=(int)pointer.get("m_FileID").number();long objectId=pointer.get("m_PathID").number();String textureFile=name;
                    if(fileId!=0){if(fileId<1||fileId>file.externals.size())throw new IOException("闪卡贴图引用越界");textureFile=file.externals.get(fileId-1);textureFile=textureFile.substring(textureFile.lastIndexOf('/')+1);}
                    byte[] body=bundle.files.get(textureFile);if(body==null)throw new IOException("闪卡主图依赖未打包："+textureFile);SerializedAssets textures=new SerializedAssets(body);for(SerializedAssets.Entry texture:textures.objects)if(texture.id==objectId&&texture.type==28){mainTexture=textures.tree(texture).get("m_Name").text;mainFile=textureFile;}
                }
                file.save(entry,mat);
            }
            container|=file.rename(142,donor,target);container|=file.rename(142,donor.toLowerCase(Locale.ROOT),target.toLowerCase(Locale.ROOT));file.rename(142,donor+".a",target+".a");bundle.files.put(name,file.encode());
        }
        if(!container)throw new IOException("闪卡材质入口校验失败");
        if(main!=null){if(mainTexture==null)throw new IOException("闪卡材质缺少主图引用");TextureBundle edited=new TextureBundle(bundle.encode(),mainTexture,mainFile);bundle=new BundleArchive(edited.transplant(main));}
        // Unity's runtime does not resolve arbitrary added CAB files as loaded dependencies.
        // Make each material texture local to its owning serialized file.
        for(String root:new ArrayList<>(bundle.files.keySet()))if((bundle.flags.get(root)&4)!=0){SerializedAssets file=new SerializedAssets(bundle.files.get(root));List<Long> materials=new ArrayList<>();for(SerializedAssets.Entry e:file.objects)if(e.type==21)materials.add(e.id);
            for(long materialId:materials){Map<String,Long> copied=new HashMap<>();SerializedAssets.Entry materialEntry=null;for(SerializedAssets.Entry e:file.objects)if(e.id==materialId)materialEntry=e;UnityTree.Value mat=file.tree(materialEntry);
                for(UnityTree.Value pair:mat.get("m_SavedProperties").get("m_TexEnvs").array().children){UnityTree.Value ptr=pair.get("second").get("m_Texture");int index=(int)ptr.get("m_FileID").number();long objectId=ptr.get("m_PathID").number();if(index==0||objectId==0)continue;if(index<1||index>file.externals.size())throw new IOException("闪卡贴图依赖越界");String ref=file.externals.get(index-1);ref=ref.substring(ref.lastIndexOf('/')+1);String identity=ref+":"+objectId;Long local=copied.get(identity);
                    if(local==null){byte[] dependencyBytes=bundle.files.get(ref);if(dependencyBytes==null)throw new IOException("闪卡贴图依赖缺失："+ref);SerializedAssets sourceFile=new SerializedAssets(dependencyBytes);SerializedAssets.Entry textureEntry=null;for(SerializedAssets.Entry e:sourceFile.objects)if(e.id==objectId&&e.type==28)textureEntry=e;if(textureEntry==null)throw new IOException("闪卡贴图对象不存在");UnityTree.Value tex=sourceFile.tree(textureEntry);UnityTree.Value stream=tex.optional("m_StreamData");if(stream!=null&&stream.get("size").number()>0){String path=stream.get("path").text;byte[] pixels=bundle.files.get(path.substring(path.lastIndexOf('/')+1));long offset=stream.get("offset").number(),size=stream.get("size").number();if(pixels==null||offset<0||size<0||offset>pixels.length-size)throw new IOException("闪卡像素流缺失");tex.get("image data").bytes=Arrays.copyOfRange(pixels,(int)offset,(int)(offset+size));stream.get("path").text="";stream.get("size").number(0);stream.get("offset").number(0);}
                        file=new SerializedAssets(file.appendTexture(sourceFile,textureEntry,UnityTree.write(tex)));local=file.objects.get(file.objects.size()-1).id;copied.put(identity,local);
                    }ptr.get("m_FileID").number(0);ptr.get("m_PathID").number(local);
                }
                for(SerializedAssets.Entry e:file.objects)if(e.id==materialId){file.save(e,mat);break;}
                // Preload pointers must also refer to local objects, rather than old CAB identities.
                for(SerializedAssets.Entry e:file.objects)if(e.type==142){UnityTree.Value assetBundle=file.tree(e);UnityTree.Value preload=assetBundle.optional("m_PreloadTable");if(preload!=null)for(UnityTree.Value ptr:preload.array().children){int index=(int)ptr.get("m_FileID").number();if(index>0&&index<=file.externals.size()){String ref=file.externals.get(index-1);ref=ref.substring(ref.lastIndexOf('/')+1);Long local=copied.get(ref+":"+ptr.get("m_PathID").number());if(local!=null){ptr.get("m_FileID").number(0);ptr.get("m_PathID").number(local);}}}file.save(e,assetBundle);}
            }bundle.files.put(root,file.encode());
        }
        Map<String,String> names=new LinkedHashMap<>();Pattern cab=Pattern.compile("CAB-[a-fA-F0-9]{32}");for(String file:bundle.files.keySet()){Matcher m=cab.matcher(file);while(m.find())names.putIfAbsent(m.group(),"CAB-"+UUID.randomUUID().toString().replace("-",""));}
        Map<String,byte[]> renamed=new LinkedHashMap<>();Map<String,Integer> flags=new HashMap<>();
        for(String file:bundle.files.keySet()){byte[] raw=bundle.files.get(file);String next=file;for(Map.Entry<String,String> n:names.entrySet()){next=next.replace(n.getKey(),n.getValue());if((bundle.flags.get(file)&4)!=0)raw=HomeResources.replaceFixed(raw,n.getKey(),n.getValue());}renamed.put(next,raw);flags.put(next,bundle.flags.get(file));}
        bundle.files.clear();bundle.files.putAll(renamed);bundle.flags.clear();bundle.flags.putAll(flags);byte[] result=bundle.encode();TextureBundle.crypt(result,source.key(),source.seed(target));return result;
    }
}
