package com.atelier.android;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** Durable semantic edits, independent of the game's mutable resource hashes. */
final class EditJournal {
    private final File file;
    EditJournal(File directory){file=new File(directory,"applied-edits-v1.1.json");}
    synchronized JSONObject read()throws Exception{return file.isFile()?new JSONObject(new String(Files.readAllBytes(file.toPath()),StandardCharsets.UTF_8)):new JSONObject().put("schema",1);}
    synchronized void write(JSONObject value)throws Exception{
        File temporary=File.createTempFile("edits-",".tmp",file.getParentFile());
        try{try(FileOutputStream out=new FileOutputStream(temporary)){out.write(value.toString(2).getBytes(StandardCharsets.UTF_8));out.getFD().sync();}Files.move(temporary.toPath(),file.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}finally{temporary.delete();}
    }
    private static JSONObject section(JSONObject root,String name)throws JSONException{JSONObject value=root.optJSONObject(name);if(value==null){value=new JSONObject();root.put(name,value);}return value;}
    synchronized void master(MasterTable master)throws Exception{
        write(snapshot(master));
    }
    synchronized JSONObject snapshot(MasterTable master)throws Exception{
        JSONObject root=read(),names=section(root,"names"),fields=section(root,"fields");
        for(Map.Entry<Long,String> card:master.cardKeys.entrySet())if(!Objects.equals(master.name(card.getKey()),master.originalLabels.get(card.getValue())))names.put(Long.toString(card.getKey()),master.name(card.getKey()));
        for(Map.Entry<Long,float[]> entry:master.changedResourceFields().entrySet()){JSONArray values=new JSONArray();for(float n:entry.getValue())values.put((double)n);fields.put(Long.toString(entry.getKey()),values);}
        return root;
    }
    synchronized void home(long target,long donor,boolean restore)throws Exception{JSONObject root=read(),homes=section(root,"homes");if(restore)homes.remove(Long.toString(target));else homes.put(Long.toString(target),Long.toString(donor));write(root);}
    synchronized void stage(int target,boolean compatible,int size,float exposure,boolean neutral,boolean restore)throws Exception{stage(target,compatible,size,exposure,neutral,restore,0);}
    synchronized void stage(int target,boolean compatible,int size,float exposure,boolean neutral,boolean restore,double white)throws Exception{if(!Double.isFinite(white)||white<0||white>100)throw new IOException("白化程度须在 0 到 100 之间");JSONObject root=read(),stages=section(root,"stages");if(restore)stages.remove(Integer.toString(target));else stages.put(Integer.toString(target),new JSONObject().put("compatible",compatible).put("size",size).put("exposure",exposure).put("neutral",neutral).put("white",white));write(root);}
    synchronized int replay(MasterTable current,MasterTable original)throws Exception{
        return replay(read(),current,original);
    }
    static int replay(JSONObject root,MasterTable current,MasterTable original)throws Exception{
        JSONObject names=section(root,"names"),fields=section(root,"fields"),homes=section(root,"homes");int count=0;
        for(Iterator<String> it=names.keys();it.hasNext();){String key=it.next();long card=Long.parseLong(key);if(current.cardKeys.containsKey(card)){current.rename(card,names.getString(key));count++;}}
        for(Iterator<String> it=fields.keys();it.hasNext();){String key=it.next();long resource=Long.parseLong(key);JSONArray values=fields.getJSONArray(key);if(values.length()!=12)throw new IOException("取景日志数据无效");try{for(int state=0;state<3;state++){float[] row=new float[4];for(int i=0;i<4;i++)row[i]=(float)values.getDouble(state*4+i);for(long peer:current.fieldPeers(resource)){
                    // An explicit saved row always wins over a legacy sibling.
                    if(peer==resource||!fields.has(Long.toString(peer)))current.setResourceField(peer,state,row);
                }}count++;}catch(IOException e){if(!e.getMessage().contains("没有战场取景"))throw e;}}
        for(Iterator<String> it=homes.keys();it.hasNext();){String key=it.next();long target=Long.parseLong(key),donor=Long.parseLong(homes.getString(key));if(current.homeNames.containsKey(target)&&original.homeNames.containsKey(donor)){current.setHomeMessages(target,original.homeMessages(donor));count++;}}
        return count;
    }
    synchronized void removeCard(long card,Set<Long> resources)throws Exception{JSONObject root=read();section(root,"names").remove(Long.toString(card));JSONObject fields=section(root,"fields");for(long resource:resources)fields.remove(Long.toString(resource));write(root);}
    static void restore(JSONObject root,MasterTable current,MasterTable original)throws Exception{
        JSONObject names=section(root,"names"),fields=section(root,"fields"),homes=section(root,"homes");
        for(Iterator<String> it=names.keys();it.hasNext();){long card=Long.parseLong(it.next());if(current.cardKeys.containsKey(card)&&original.cardKeys.containsKey(card))current.rename(card,original.name(card));}
        for(Iterator<String> it=fields.keys();it.hasNext();){long resource=Long.parseLong(it.next());for(int state=0;state<3;state++)try{for(long peer:current.fieldPeers(resource))current.setResourceField(peer,state,original.resourceField(peer,state,false));}catch(IOException e){if(!e.getMessage().contains("没有战场取景"))throw e;}}
        for(Iterator<String> it=homes.keys();it.hasNext();){long target=Long.parseLong(it.next());if(current.homeNames.containsKey(target))current.setHomeMessages(target,original.homeMessages(target));}
    }
}
