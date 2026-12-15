package com.atelier.android;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.IOException;

/** Shizuku game reads and creation of new exported ZIP files in shared storage. */
public final class GameReadService extends Binder {
    public static final String TOKEN="com.atelier.android.GameReadService";
    private final java.util.Set<String> created=new java.util.HashSet<>();
    public GameReadService(){}
    @Override protected boolean onTransact(int code,Parcel data,Parcel reply,int flags){
        if(code==IBinder.INTERFACE_TRANSACTION){reply.writeString(TOKEN);return true;}
        if(code==16777115){System.exit(0);return true;}
        if(code==4){
            java.util.Map<File,File> originals=new java.util.LinkedHashMap<>(),replacements=new java.util.LinkedHashMap<>();
            java.util.List<File> committed=new java.util.ArrayList<>();
            java.util.Set<File> retained=new java.util.HashSet<>();
            try{
                data.enforceInterface(TOKEN);
                File root=new File(data.readString()).getCanonicalFile();
                if(!GameDirectories.supported(root))throw new SecurityException("仅允许写入已支持的游戏 files 目录");
                ParcelFileDescriptor fd=ParcelFileDescriptor.CREATOR.createFromParcel(data);long total=0;
                try(java.util.zip.ZipInputStream zip=new java.util.zip.ZipInputStream(new ParcelFileDescriptor.AutoCloseInputStream(fd))){
                    java.util.zip.ZipEntry entry;
                    while((entry=zip.getNextEntry())!=null){
                        String name=entry.getName();if(!name.startsWith("dat/"))continue;
                        if(!name.matches("dat/[A-Za-z0-9]{2}/[A-Za-z0-9]{16,128}"))throw new IOException("无效资源路径");
                        File target=new File(root,name).getCanonicalFile();
                        if(!target.getPath().startsWith(root.getPath()+"/dat/")||!target.isFile()||replacements.containsKey(target))throw new IOException("资源不存在或重复");
                        File incoming=File.createTempFile(".atelier-new-",".tmp",target.getParentFile());replacements.put(target,incoming);
                        long size=0;
                        try(java.io.FileOutputStream out=new java.io.FileOutputStream(incoming)){
                            byte[] buffer=new byte[65536];int count;
                            while((count=zip.read(buffer))!=-1){
                                total+=count;size+=count;
                                if(size>512L*1024*1024||total>2L*1024*1024*1024)throw new IOException("单次资源过大，请分批写入");
                                out.write(buffer,0,count);
                            }
                            out.getFD().sync();
                        }
                        if(size==0)throw new IOException("资源文件为空");
                        File original=File.createTempFile(".atelier-rollback-",".tmp",target.getParentFile());originals.put(target,original);
                        try(java.io.FileInputStream in=new java.io.FileInputStream(target);java.io.FileOutputStream out=new java.io.FileOutputStream(original)){
                            byte[] buffer=new byte[65536];int count;while((count=in.read(buffer))!=-1)out.write(buffer,0,count);out.getFD().sync();
                        }
                    }
                }
                if(replacements.isEmpty())throw new IOException("没有可写入的资源");
                for(File target:replacements.keySet())if(!java.util.Arrays.equals(hash(target),hash(originals.get(target))))throw new IOException("游戏资源正在变化，请关闭游戏后重试");
                for(java.util.Map.Entry<File,File> item:replacements.entrySet()){
                    move(item.getValue(),item.getKey());committed.add(item.getKey());
                }
                reply.writeNoException();reply.writeInt(committed.size());
            }catch(Exception e){
                String rollback="";
                for(int i=committed.size()-1;i>=0;i--){
                    File target=committed.get(i),original=originals.get(target);
                    try{move(original,target);}catch(Exception failure){retained.add(original);rollback+="；恢复副本保留于 "+original.getPath();}
                }
                reply.writeException(new IllegalStateException(e.getMessage()+rollback));
            }finally{
                for(File file:replacements.values())file.delete();
                for(File file:originals.values())if(!retained.contains(file))file.delete();
            }
            return true;
        }
        if(code==2||code==3){
            try{
                data.enforceInterface(TOKEN);
                File root=new File("/storage/emulated/0").getCanonicalFile(),file=new File(data.readString()).getCanonicalFile();
                if(!file.getPath().startsWith(root.getPath()+"/")||file.getPath().startsWith(root.getPath()+"/Android/")||
                    !file.getName().matches("影之工坊-.*[.]zip"))throw new SecurityException("导出位置须位于共享存储，且不能位于 Android 目录");
                if(code==3){
                    if(!created.remove(file.getPath()))throw new SecurityException("仅可清理本服务新建的导出文件");
                    if(file.exists()&&!file.delete())throw new IOException("无法清理未完成导出");
                    reply.writeNoException();return true;
                }
                File parent=file.getParentFile();
                if(!parent.isDirectory()&&!parent.mkdirs())throw new IOException("无法创建导出目录");
                if(!file.createNewFile())throw new IOException("导出文件已存在");
                created.add(file.getPath());
                try(ParcelFileDescriptor fd=ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_WRITE_ONLY)){
                    reply.writeNoException();fd.writeToParcel(reply,0);
                }
            }catch(Exception e){reply.writeException(e instanceof RuntimeException?(RuntimeException)e:new IllegalStateException(e.getMessage()));}
            return true;
        }
        if(code==5){
            try{
                data.enforceInterface(TOKEN);
                java.util.List<String> found=new java.util.ArrayList<>();
                for(String path:GameDirectories.ROOTS){
                    File root=new File(path).getCanonicalFile();
                    if(new File(root,"meta").isFile()&&new File(root,"dat").isDirectory())found.add(path);
                }
                reply.writeNoException();reply.writeStringArray(found.toArray(new String[0]));
            }catch(Exception e){reply.writeException(new IllegalStateException(e.getMessage()));}
            return true;
        }
        if(code!=1)return false;
        try{
            data.enforceInterface(TOKEN);
            File file=new File(data.readString()).getCanonicalFile();
            GameDirectories.resourceRoot(file);
            try(ParcelFileDescriptor fd=ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)){
                reply.writeNoException();fd.writeToParcel(reply,0);
            }
        }catch(Exception e){reply.writeException(e instanceof RuntimeException?(RuntimeException)e:new IllegalStateException(e.getMessage()));}
        return true;
    }
    private static byte[] hash(File file)throws Exception{
        java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");
        try(java.io.FileInputStream in=new java.io.FileInputStream(file)){byte[] buffer=new byte[65536];int count;while((count=in.read(buffer))!=-1)digest.update(buffer,0,count);}
        return digest.digest();
    }
    private static void move(File source,File target)throws IOException{
        java.nio.file.Files.move(source.toPath(),target.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
}
