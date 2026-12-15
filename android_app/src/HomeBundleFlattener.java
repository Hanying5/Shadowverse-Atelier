package com.atelier.android;
import java.io.*;
import java.nio.*;
import java.util.*;

/** PC-equivalent object flattening: Unity cannot load added CABs as independent dependencies. */
final class HomeBundleFlattener {
    private static String base(String path){return path.substring(path.lastIndexOf('/')+1).toLowerCase(Locale.ROOT);}
    static final class FileInfo {
        String name;SerializedAssets file;int typeOffset,scriptOffset;
        final Map<Long,Long> ids=new HashMap<>();
    }
    static final class ObjectInfo {long id;int type;byte[] body;}
    static final class Context {
        final Map<String,FileInfo> files=new LinkedHashMap<>();
        final List<byte[]> externals=new ArrayList<>();final Map<String,Integer> externalIds=new HashMap<>();
        long[] pointer(FileInfo owner,int fid,long pid)throws IOException{
            if(pid==0)return new long[]{0,0};
            FileInfo linked=owner;
            if(fid!=0){
                if(fid<1||fid>owner.file.externals.size())throw new IOException("主界面对象外部引用越界");
                String path=owner.file.externals.get(fid-1);linked=files.get(base(path));
                if(linked==null){
                    String key=path.toLowerCase(Locale.ROOT);
                    if(!key.equals("library/unity default resources")&&!key.equals("resources/unity_builtin_extra")&&!key.contains("cab-"))throw new IOException("主界面依赖引用无法识别："+path);
                    Integer mapped=externalIds.get(key);if(mapped==null){externals.add(owner.file.externalRecords.get(fid-1));mapped=externals.size();externalIds.put(key,mapped);}
                    return new long[]{mapped,pid};
                }
            }
            Long mapped=linked.ids.get(pid);if(mapped==null)throw new IOException("主界面依赖对象缺失："+linked.name+":"+pid);
            return new long[]{0,mapped};
        }
        void pointers(FileInfo owner,UnityTree.Value value)throws IOException{
            UnityTree.Value fid=value.optional("m_FileID"),pid=value.optional("m_PathID");
            if(fid!=null&&pid!=null){long[] p=pointer(owner,(int)fid.number(),pid.number());fid.number(p[0]);pid.number(p[1]);return;}
            for(UnityTree.Value child:value.children)pointers(owner,child);
        }
    }
    private static void integer(ByteArrayOutputStream out,int value)throws IOException{out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array());}
    private static void longValue(ByteArrayOutputStream out,long value)throws IOException{out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array());}
    private static void align(ByteArrayOutputStream out,int n){while(out.size()%n!=0)out.write(0);}
    static void flatten(BundleArchive bundle)throws Exception{
        Context context=new Context();List<FileInfo> files=new ArrayList<>();int types=0,scripts=0;
        for(String name:bundle.files.keySet())if((bundle.flags.get(name)&4)!=0){
            FileInfo info=new FileInfo();info.name=name;info.file=new SerializedAssets(bundle.files.get(name));info.typeOffset=types;info.scriptOffset=scripts;
            types+=info.file.typeRecords.size();scripts+=info.file.scriptReferences.size();
            if(context.files.put(base(name),info)!=null)throw new IOException("主界面依赖文件名冲突");files.add(info);
        }
        if(files.isEmpty())throw new IOException("主界面不含序列化对象");
        FileInfo root=files.get(0);Set<Long> used=new HashSet<>();for(SerializedAssets.Entry e:root.file.objects){root.ids.put(e.id,e.id);used.add(e.id);}
        for(FileInfo info:files)if(info!=root)for(SerializedAssets.Entry e:info.file.objects)if(e.type!=142){long id=e.id;while(used.contains(id))id=id==Long.MAX_VALUE?1:id+1;used.add(id);info.ids.put(e.id,id);}
        List<byte[]> typeRecords=new ArrayList<>();List<long[]> scriptRecords=new ArrayList<>();List<ObjectInfo> objects=new ArrayList<>();
        for(FileInfo info:files){
            SerializedAssets file=info.file;
            if(!Arrays.equals(Arrays.copyOfRange(file.original,48,file.typeCountOffset),Arrays.copyOfRange(root.file.original,48,root.file.typeCountOffset)))throw new IOException("主界面依赖 Unity 版本不一致");
            // These game bundles have no managed-reference types. Reject unsupported layouts explicitly.
            if(ByteBuffer.wrap(file.original).order(ByteOrder.LITTLE_ENDIAN).getInt(file.externalsEnd)!=0)throw new IOException("主界面依赖包含未支持的托管引用类型");
            for(int i=0;i<file.typeRecords.size();i++){
                byte[] record=file.typeRecords.get(i).clone();ByteBuffer buffer=ByteBuffer.wrap(record).order(ByteOrder.LITTLE_ENDIAN);short script=buffer.getShort(5);
                if(script>=0){int next=script+info.scriptOffset;if(next>Short.MAX_VALUE)throw new IOException("主界面脚本索引过多");buffer.putShort(5,(short)next);}
                if(i<file.dependencyOffsets.size()){int at=file.dependencyOffsets.get(i);int count=buffer.getInt(at-4);for(int n=0;n<count;n++){int p=at+n*4;buffer.putInt(p,Math.addExact(buffer.getInt(p),info.typeOffset));}}
                typeRecords.add(record);
            }
            for(long[] script:file.scriptReferences)scriptRecords.add(context.pointer(info,(int)script[0],script[1]));
            for(SerializedAssets.Entry e:file.objects){
                if(!info.ids.containsKey(e.id))continue;UnityTree.Value tree=file.tree(e);context.pointers(info,tree);
                ObjectInfo object=new ObjectInfo();object.id=info.ids.get(e.id);object.type=ByteBuffer.wrap(file.original).order(ByteOrder.LITTLE_ENDIAN).getInt(e.slot+20)+info.typeOffset;object.body=UnityTree.write(tree);objects.add(object);
            }
        }
        objects.sort(Comparator.comparingLong(o->o.id));ByteArrayOutputStream data=new ByteArrayOutputStream(),metadata=new ByteArrayOutputStream();
        metadata.write(root.file.original,0,root.file.typeCountOffset);integer(metadata,typeRecords.size());for(byte[] type:typeRecords)metadata.write(type);
        integer(metadata,objects.size());
        for(ObjectInfo object:objects){align(metadata,4);align(data,8);longValue(metadata,object.id);longValue(metadata,data.size());integer(metadata,object.body.length);integer(metadata,object.type);data.write(object.body);if(data.size()>192*1024*1024)throw new IOException("主界面合并资源过大");}
        integer(metadata,scriptRecords.size());for(long[] script:scriptRecords){integer(metadata,(int)script[0]);align(metadata,4);longValue(metadata,script[1]);}
        integer(metadata,context.externals.size());for(byte[] record:context.externals)metadata.write(record);
        // Preserve root ref-type count (zero) and user information, excluding old data padding.
        int oldMetadataEnd=48+ByteBuffer.wrap(root.file.original).getInt(20);
        if(oldMetadataEnd<root.file.externalsEnd||oldMetadataEnd>root.file.dataOffset)throw new IOException("主界面元数据尾部无效");
        metadata.write(root.file.original,root.file.externalsEnd,oldMetadataEnd-root.file.externalsEnd);
        int metadataSize=metadata.size()-48;align(metadata,16);int offset=metadata.size();metadata.write(data.toByteArray());byte[] result=metadata.toByteArray();
        ByteBuffer header=ByteBuffer.wrap(result);header.putInt(20,metadataSize);header.putLong(24,result.length);header.putLong(32,offset);
        for(FileInfo file:files)if(file!=root){bundle.files.remove(file.name);bundle.flags.remove(file.name);}bundle.files.put(root.name,result);
        // A second parse checks object table bounds and the sorted PathIDs used by Unity.
        SerializedAssets verified=new SerializedAssets(result);for(SerializedAssets.Entry e:verified.objects)verified.tree(e);
    }
}
