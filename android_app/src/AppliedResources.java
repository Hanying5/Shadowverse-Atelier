package com.atelier.android;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.json.*;

/** Full applied resource payloads keyed by logical name, never by a mutable game hash. */
final class AppliedResources {
    final File root;
    AppliedResources(File files)throws IOException{root=new File(files,"applied-resources-v1.1");if(!root.isDirectory()&&!root.mkdirs())throw new IOException("无法保存变更配置");}
    JSONObject index()throws Exception{File f=new File(root,"index.json");return f.isFile()?new JSONObject(new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8)):new JSONObject();}
    File blob(JSONObject row)throws Exception{String id=row.getString("blob");if(!id.matches("[a-f0-9]{32}"))throw new IOException("变更配置编号无效");return new File(root,id);}
    synchronized void record(String name,long seed,long owner,InputStream input)throws Exception{
        String id=UUID.randomUUID().toString().replace("-","");File f=new File(root,id);
        try{MessageDigest sha=MessageDigest.getInstance("SHA-256");try(InputStream in=input;FileOutputStream out=new FileOutputStream(f)){byte[] buffer=new byte[65536];int n;long total=0;while((n=in.read(buffer))!=-1){total+=n;if(total>512L*1024*1024)throw new IOException("变更资源过大");out.write(buffer,0,n);sha.update(buffer,0,n);}out.getFD().sync();}
            JSONObject data=index();JSONObject previous=data.optJSONObject(name);StringBuilder hex=new StringBuilder();for(byte b:sha.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));data.put(name,new JSONObject().put("blob",id).put("seed",Long.toString(seed)).put("owner",Long.toString(owner)).put("sha256",hex));save(data);discard(previous);
        }catch(Exception e){f.delete();throw e;}
    }
    synchronized void remove(String name)throws Exception{JSONObject data=index();JSONObject previous=data.optJSONObject(name);data.remove(name);save(data);discard(previous);}
    synchronized void clear()throws Exception{JSONObject data=index();save(new JSONObject());for(Iterator<String> it=data.keys();it.hasNext();)discard(data.optJSONObject(it.next()));}
    private void discard(JSONObject row){if(row!=null)try{blob(row).delete();}catch(Exception ignored){}}
    synchronized void metadata(String name,String key,Object value)throws Exception{JSONObject index=index();index.getJSONObject(name).put(key,value);save(index);}
    private void save(JSONObject data)throws Exception{File f=File.createTempFile("index-",".tmp",root);try{Files.write(f.toPath(),data.toString().getBytes(StandardCharsets.UTF_8));Files.move(f.toPath(),new File(root,"index.json").toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}finally{f.delete();}}
}
