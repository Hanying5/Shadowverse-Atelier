package com.atelier.android;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.json.*;

/** Persistent first-seen Android CN resources keyed by their manifest hash, retained across master updates. */
final class CardBackups {
    private final File root;
    CardBackups(File directory)throws IOException{root=directory;if(!root.isDirectory()&&!root.mkdirs())throw new IOException("无法建立原始资源备份");}
    synchronized void migrate(File legacy)throws Exception{
        File[] folders=legacy.listFiles();if(folders==null)return;Arrays.sort(folders,Comparator.comparingLong(File::lastModified));
        for(File folder:folders)if(folder.isDirectory()&&!folder.getCanonicalFile().equals(root.getCanonicalFile())){
            File[] files=folder.listFiles();if(files==null)continue;
            for(File original:files)if(original.isFile()&&original.getName().matches("[A-Za-z0-9]{16,128}")&&!file(original.getName()).exists()){File temp=File.createTempFile("migrate-",".tmp",root);try{Files.copy(original.toPath(),temp.toPath(),StandardCopyOption.REPLACE_EXISTING);Files.move(temp.toPath(),file(original.getName()).toPath());}finally{temp.delete();}}
            File oldIndex=new File(folder,"cards.json");if(oldIndex.isFile()){JSONObject old=new JSONObject(new String(Files.readAllBytes(oldIndex.toPath()),java.nio.charset.StandardCharsets.UTF_8));Map<Long,Set<String>> owners=new LinkedHashMap<>();for(Iterator<String> keys=old.keys();keys.hasNext();){String key=keys.next();JSONArray values=old.getJSONArray(key);Set<String> hashes=new LinkedHashSet<>();for(int i=0;i<values.length();i++){String hash=values.getString(i);if(file(hash).isFile())hashes.add(hash);}owners.put(Long.parseLong(key),hashes);}record(owners);}
        }
    }
    private File file(String hash)throws IOException{if(!hash.matches("[A-Za-z0-9]{16,128}"))throw new IOException("备份资源编号无效");return new File(root,hash);}
    synchronized byte[] capture(String hash,byte[] bytes)throws IOException{
        File target=file(hash);
        if(!target.exists()){
            File temp=File.createTempFile("original-",".tmp",root);
            try{Files.write(temp.toPath(),bytes);Files.move(temp.toPath(),target.toPath());}finally{temp.delete();}
        }
        return Files.readAllBytes(target.toPath());
    }
    byte[] read(String hash)throws IOException{return Files.readAllBytes(file(hash).toPath());}
    boolean contains(String hash)throws IOException{return file(hash).isFile();}
    private JSONObject index()throws Exception{
        File index=new File(root,"cards.json");
        return index.isFile()?new JSONObject(new String(Files.readAllBytes(index.toPath()),java.nio.charset.StandardCharsets.UTF_8)):new JSONObject();
    }
    synchronized Set<String> hashes(long card)throws Exception{
        Set<String> hashes=new LinkedHashSet<>();JSONArray list=index().optJSONArray(Long.toString(card));
        if(list!=null)for(int i=0;i<list.length();i++){String hash=list.getString(i);file(hash);hashes.add(hash);}
        return hashes;
    }
    synchronized Set<Long> owners()throws Exception{Set<Long> result=new LinkedHashSet<>();JSONObject value=index();for(Iterator<String> keys=value.keys();keys.hasNext();)result.add(Long.parseLong(keys.next()));return result;}
    synchronized void record(Map<Long,Set<String>> owners)throws Exception{
        JSONObject index=index();
        for(Map.Entry<Long,Set<String>> entry:owners.entrySet()){
            Set<String> hashes=hashes(entry.getKey());hashes.addAll(entry.getValue());
            index.put(Long.toString(entry.getKey()),new JSONArray(hashes));
        }
        File temp=File.createTempFile("index-",".tmp",root);
        try{Files.write(temp.toPath(),index.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));Files.move(temp.toPath(),new File(root,"cards.json").toPath(),StandardCopyOption.REPLACE_EXISTING);}finally{temp.delete();}
    }
}
