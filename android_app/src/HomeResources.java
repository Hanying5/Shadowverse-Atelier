package com.atelier.android;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/** Prepare a self-contained Android home bundle; game writes belong to the Shizuku transaction. */
final class HomeResources {
    interface Source {
        byte[] original(String resource)throws Exception;
        List<String> dependencies(String resource);
        long seed(String resource)throws Exception;
        byte[] key()throws Exception;
    }
    static String name(long id){return "Prefabs/UI/HomeIllustration/hi_"+id;}
    static long sourceId(byte[] encrypted,byte[] key,long seed,long fallback)throws IOException{
        byte[] raw=encrypted.clone();TextureBundle.crypt(raw,key,seed);BundleArchive bundle=new BundleArchive(raw);Set<Long> ids=new HashSet<>();
        for(String name:bundle.files.keySet())if((bundle.flags.get(name)&4)!=0){
            SerializedAssets file=new SerializedAssets(bundle.files.get(name));
            for(SerializedAssets.Entry entry:file.objects)if(entry.type==49){
                byte[] data=file.raw(entry);if(data.length<4)continue;int length=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getInt();
                if(length<0||length>data.length-4)continue;
                Matcher match=Pattern.compile("spine_hi_(\\d+)\\.(?:skel|json|atlas)").matcher(new String(data,4,length,StandardCharsets.UTF_8));
                if(match.matches())ids.add(Long.parseLong(match.group(1)));
            }
        }
        return ids.size()==1?ids.iterator().next():fallback;
    }
    static byte[] replacement(Source source,long target,long donor)throws Exception{
        String donorName=name(donor),targetName=name(target);byte[] bytes=source.original(donorName);TextureBundle.crypt(bytes,source.key(),source.seed(donorName));
        BundleArchive home=new BundleArchive(bytes);Set<String> seen=new HashSet<>();ArrayDeque<String> queue=new ArrayDeque<>(source.dependencies(donorName));
        while(!queue.isEmpty()){
            String resource=queue.removeFirst();if(resource.equals("shader")||resource.equals(donorName)||!seen.add(resource))continue;
            byte[] raw=source.original(resource);TextureBundle.crypt(raw,source.key(),source.seed(resource));BundleArchive dependency=new BundleArchive(raw);
            for(Map.Entry<String,byte[]> entry:dependency.files.entrySet()){
                byte[] existing=home.files.get(entry.getKey());
                if(existing!=null&&!Arrays.equals(existing,entry.getValue()))throw new IOException("主界面依赖文件重名且内容不同");
                home.files.put(entry.getKey(),entry.getValue());home.flags.put(entry.getKey(),dependency.flags.get(entry.getKey()));
            }
            queue.addAll(source.dependencies(resource));
        }
        HomeBundleFlattener.flatten(home);
        boolean root=false,container=false;
        for(String file:new ArrayList<>(home.files.keySet()))if((home.flags.get(file)&4)!=0){
            SerializedAssets assets=new SerializedAssets(home.files.get(file));
            root|=assets.rename(1,"hi_"+donor,"hi_"+target);
            container|=assets.rename(142,donorName.toLowerCase(Locale.ROOT),targetName.toLowerCase(Locale.ROOT));
            assets.rename(142,donorName+".a",targetName+".a");container|=assets.rename(142,donorName,targetName);
            for(SerializedAssets.Entry entry:assets.objects)if(entry.type==49)entry.changed=rebindText(assets.raw(entry),target,donor);
            home.files.put(file,assets.encode());
        }
        if(!root||!container)throw new IOException("主界面入口或根对象校验失败，未写入游戏");
        // Fresh CAB identities avoid sharing a source atlas with an already loaded home.
        Map<String,String> names=new LinkedHashMap<>();Pattern cab=Pattern.compile("CAB-[a-fA-F0-9]{32}");
        for(String file:home.files.keySet()){Matcher match=cab.matcher(file);while(match.find())names.putIfAbsent(match.group(),"CAB-"+UUID.randomUUID().toString().replace("-",""));}
        Map<String,byte[]> renamed=new LinkedHashMap<>();Map<String,Integer> flags=new HashMap<>();
        for(Map.Entry<String,byte[]> entry:home.files.entrySet()){
            String file=entry.getKey();byte[] raw=entry.getValue();
            for(Map.Entry<String,String> item:names.entrySet()){
                file=file.replace(item.getKey(),item.getValue());
                if((home.flags.get(entry.getKey())&4)!=0)raw=replaceFixed(raw,item.getKey(),item.getValue());
            }
            renamed.put(file,raw);flags.put(file,home.flags.get(entry.getKey()));
        }
        home.files.clear();home.files.putAll(renamed);home.flags.clear();home.flags.putAll(flags);
        byte[] result=home.encode();TextureBundle.crypt(result,source.key(),source.seed(targetName));return result;
    }
    static byte[] replaceFixed(byte[] input,String from,String to){
        byte[] old=from.getBytes(StandardCharsets.UTF_8),next=to.getBytes(StandardCharsets.UTF_8),out=input.clone();
        for(int i=0;i<=out.length-old.length;i++){
            boolean same=true;for(int j=0;j<old.length;j++)if(out[i+j]!=old[j]){same=false;break;}
            if(same){System.arraycopy(next,0,out,i,next.length);i+=old.length-1;}
        }
        return out;
    }
    private static byte[] varint(int n){ByteArrayOutputStream out=new ByteArrayOutputStream();while(n>127){out.write((n&127)|128);n>>>=7;}out.write(n);return out.toByteArray();}
    private static byte[] rebindText(byte[] raw,long target,long donor)throws IOException{
        ByteBuffer in=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);if(raw.length<8)return raw;int length=in.getInt();
        if(length<0||length>raw.length-8)return raw;String name=new String(raw,4,length,StandardCharsets.UTF_8);int offset=BundleArchive.align(4+length,4);
        if(!name.endsWith(".skel")&&!name.endsWith(".json"))return raw;
        if(offset>raw.length-4)throw new IOException("主界面文本字段不完整");int size=in.getInt(offset);offset+=4;
        if(size<0||size>raw.length-offset)throw new IOException("主界面动作数据不完整");
        byte[] content=Arrays.copyOfRange(raw,offset,offset+size);
        String binary=new String(content,StandardCharsets.ISO_8859_1);Pattern event=Pattern.compile("(?:(?:1_JP|2_US)/)?(?:Play_)?dx_home_"+donor+"_[A-Za-z0-9_]+(?:\\.mp3)?");
        Matcher matcher=event.matcher(binary);List<int[]> positions=new ArrayList<>();while(matcher.find())positions.add(new int[]{matcher.start(),matcher.end()});
        for(int n=positions.size()-1;n>=0;n--){
            int[] range=positions.get(n);String before=binary.substring(range[0],range[1]),after=before.replace("dx_home_"+donor+"_","dx_home_"+target+"_");
            byte[] oldLength=name.endsWith(".skel")?varint(before.length()+1):new byte[0];int start=range[0]-oldLength.length;
            if(start<0)throw new IOException("主界面语音字符串格式不兼容");
            for(int i=0;i<oldLength.length;i++)if(content[start+i]!=oldLength[i])throw new IOException("主界面语音字符串格式不兼容");
            ByteArrayOutputStream out=new ByteArrayOutputStream();out.write(content,0,start);if(oldLength.length>0)out.write(varint(after.length()+1));out.write(after.getBytes(StandardCharsets.US_ASCII));out.write(content,range[1],content.length-range[1]);content=out.toByteArray();
        }
        if(positions.isEmpty())return raw;
        ByteArrayOutputStream out=new ByteArrayOutputStream();out.write(raw,0,offset-4);out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(content.length).array());out.write(content);while(out.size()%4!=0)out.write(0);
        int end=BundleArchive.align(offset+size,4);if(end<raw.length)out.write(raw,end,raw.length-end);return out.toByteArray();
    }
}
