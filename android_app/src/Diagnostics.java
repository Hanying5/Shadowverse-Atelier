package com.atelier.android;
import android.content.*;
import android.app.ActivityManager;
import android.os.*;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.zip.*;
import org.json.*;

final class Diagnostics {
    private final Context context;private final File directory;final String session=UUID.randomUUID().toString().substring(0,12);private final boolean previousUnclean;
    private static volatile Diagnostics active;private static boolean handlerInstalled;
    Diagnostics(Context context){this.context=context.getApplicationContext();directory=new File(context.getFilesDir(),"diagnostics");directory.mkdirs();previousUnclean=context.getSharedPreferences("diagnostic-session",0).getBoolean("foreground",false);active=this;synchronized(Diagnostics.class){if(!handlerInstalled){Thread.UncaughtExceptionHandler previous=Thread.getDefaultUncaughtExceptionHandler();Thread.setDefaultUncaughtExceptionHandler((thread,error)->{try{Diagnostics now=active;if(now!=null)now.record("ERROR","crash","未捕获异常",error);}finally{if(previous!=null)previous.uncaughtException(thread,error);}});handlerInstalled=true;}}}
    static void textureDecode(String name,int width,int height,int format,int bytes){
        Diagnostics now=active;if(now!=null)now.record("DEBUG","texture","开始解码 texture="+name+"; width="+width+"; height="+height+"; format="+format+"; bytes="+bytes,null);
    }
    void foreground(boolean active){context.getSharedPreferences("diagnostic-session",0).edit().putBoolean("foreground",active).putString(active?"last_start":"last_normal_stop",OffsetDateTime.now().toString()).apply();}
    static String redact(String text){return text.replaceAll("(?i)((?:token|password|authorization|secret|cookie)[\\\"'\\s:=]+)[^\\s,;\\\"']+","$1[REDACTED]").replaceAll("(?i)(/storage/emulated/)[0-9]+/","$1[USER]/").replaceAll("(?i)(https?://[^?\\s]+)\\?[^\\s]+","$1?[REDACTED]");}
    synchronized String record(String level,String module,String message,Throwable error){
        String id=UUID.randomUUID().toString().substring(0,12);
        try{
            File log=new File(directory,"app.log");if(log.length()>1024*1024){new File(directory,"app.2.log").delete();File previous=new File(directory,"app.1.log");if(previous.exists())Files.move(previous.toPath(),new File(directory,"app.2.log").toPath());Files.move(log.toPath(),previous.toPath());}
            JSONObject row=new JSONObject().put("time",OffsetDateTime.now().format(DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSXXX"))).put("level",level).put("id",id).put("session",session).put("module",module).put("thread",Thread.currentThread().getName()).put("message",redact(String.valueOf(message)));
            if(error!=null){StringWriter stack=new StringWriter();error.printStackTrace(new PrintWriter(stack));row.put("type",error.getClass().getName()).put("stack",redact(stack.toString())).put("code","E_ANDROID_OPERATION");}
            try(FileOutputStream out=new FileOutputStream(log,true)){out.write((row.toString()+"\n").getBytes(StandardCharsets.UTF_8));}
        }catch(Exception ignored){}return id;
    }
    private JSONArray historicalExits(){
        JSONArray result=new JSONArray();if(Build.VERSION.SDK_INT<30)return result;
        try{
            ActivityManager manager=(ActivityManager)context.getSystemService(Context.ACTIVITY_SERVICE);
            for(android.app.ApplicationExitInfo exit:manager.getHistoricalProcessExitReasons(context.getPackageName(),0,6)){
                result.put(new JSONObject().put("time",Instant.ofEpochMilli(exit.getTimestamp()).toString()).put("process",redact(String.valueOf(exit.getProcessName()))).put("reason",exit.getReason()).put("status",exit.getStatus()).put("importance",exit.getImportance()).put("pss_kb",exit.getPss()).put("rss_kb",exit.getRss()).put("description",redact(String.valueOf(exit.getDescription()))));
            }
        }catch(Exception e){record("WARN","diagnostics","无法读取系统进程退出原因",e);}return result;
    }
    private String exitTraces(){
        if(Build.VERSION.SDK_INT<30)return "";StringBuilder text=new StringBuilder();
        try{
            ActivityManager manager=(ActivityManager)context.getSystemService(Context.ACTIVITY_SERVICE);
            int budget=256*1024;
            for(android.app.ApplicationExitInfo exit:manager.getHistoricalProcessExitReasons(context.getPackageName(),0,4)){
                if(exit.getTimestamp()<System.currentTimeMillis()-7L*86400000||budget<=0)continue;
                if(exit.getReason()!=android.app.ApplicationExitInfo.REASON_CRASH_NATIVE&&exit.getReason()!=android.app.ApplicationExitInfo.REASON_ANR)continue;
                try(InputStream input=exit.getTraceInputStream()){
                    if(input==null)continue;text.append("Time: ").append(Instant.ofEpochMilli(exit.getTimestamp())).append(" Reason: ").append(exit.getReason()).append("\n");
                    ByteArrayOutputStream bytes=new ByteArrayOutputStream();byte[] buffer=new byte[4096];int n;while(budget>0&&(n=input.read(buffer,0,Math.min(buffer.length,budget)))!=-1){bytes.write(buffer,0,n);budget-=n;}
                    text.append(redact(new String(bytes.toByteArray(),StandardCharsets.UTF_8))).append("\n");
                }
            }
        }catch(Exception e){record("WARN","diagnostics","无法读取系统退出堆栈",e);}return text.toString();
    }
    JSONObject environment()throws Exception{
        android.content.pm.PackageInfo info=context.getPackageManager().getPackageInfo(context.getPackageName(),0);ActivityManager.MemoryInfo mem=new ActivityManager.MemoryInfo();((ActivityManager)context.getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(mem);StatFs disk=new StatFs(context.getFilesDir().getPath());
        String shizuku="not-installed";try{shizuku=context.getPackageManager().getPackageInfo("moe.shizuku.privileged.api",0).versionName;}catch(Exception ignored){}
        return new JSONObject().put("app","影之工坊").put("version",info.versionName).put("build",BuildInfo.ID).put("version_code",info.versionCode).put("os","Android "+Build.VERSION.RELEASE).put("sdk",Build.VERSION.SDK_INT).put("abis",new JSONArray(Arrays.asList(Build.SUPPORTED_ABIS))).put("device",Build.MANUFACTURER+" "+Build.MODEL).put("locale",Locale.getDefault().toLanguageTag()).put("runtime",System.getProperty("java.vm.name")+" "+System.getProperty("java.vm.version")).put("cpu",Build.HARDWARE).put("cpu_count",Runtime.getRuntime().availableProcessors()).put("memory_total",mem.totalMem).put("memory_available",mem.availMem).put("heap_limit",Runtime.getRuntime().maxMemory()).put("disk_available",disk.getAvailableBytes()).put("install_path",context.getApplicationInfo().sourceDir).put("mode","Android/Shizuku/CN").put("shizuku_version",shizuku).put("previous_unclean_foreground_exit",previousUnclean).put("last_normal_stop",context.getSharedPreferences("diagnostic-session",0).getString("last_normal_stop","")).put("session",session).put("historical_process_exits",historicalExits());
    }
    synchronized void export(OutputStream output,String description,JSONObject state)throws Exception{
        try(ZipOutputStream zip=new ZipOutputStream(output)){
            List<String> names=new ArrayList<>();
            for(String name:new String[]{"app.2.log","app.1.log","app.log"}){File file=new File(directory,name);if(file.isFile()&&System.currentTimeMillis()-file.lastModified()<7L*86400000){zip.putNextEntry(new ZipEntry(name));Files.copy(file.toPath(),zip);zip.closeEntry();names.add(name);}}
            JSONObject env=environment().put("state",state);put(zip,"env.json",env.toString(2));names.add("env.json");
            String traces=exitTraces();if(!traces.isEmpty()){put(zip,"exit-traces.txt",traces);names.add("exit-traces.txt");}
            put(zip,"problem.txt",redact(description));names.add("problem.txt");put(zip,"manifest.txt","影之工坊 v1.1.1\nExported: "+OffsetDateTime.now()+"\nSession: "+session+"\nFiles: "+names+"\nLimits: recent 7 days / 3 MiB logs\nNo game data, images or audio included.\n");
        }
    }
    private static void put(ZipOutputStream zip,String name,String value)throws IOException{zip.putNextEntry(new ZipEntry(name));zip.write(value.getBytes(StandardCharsets.UTF_8));zip.closeEntry();}
}
