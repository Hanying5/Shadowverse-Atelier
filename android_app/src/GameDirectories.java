package com.atelier.android;
import java.io.*;

/** Explicit channel roots, shared by discovery and privileged read/write validation. */
final class GameDirectories {
    static final String OFFICIAL="/storage/emulated/0/Android/data/com.netease.yzs/files";
    static final String BILI="/storage/emulated/0/Android/data/com.netease.yzs.bili/files";
    static final String[] ROOTS={OFFICIAL,BILI};
    static boolean supported(File root)throws IOException{
        String path=root.getCanonicalPath();
        for(String allowed:ROOTS)if(path.equals(new File(allowed).getCanonicalPath()))return true;
        return false;
    }
    static File resourceRoot(File file)throws IOException{
        String canonical=file.getCanonicalPath().replace(File.separatorChar,'/');
        for(String allowed:ROOTS){
            File root=new File(allowed).getCanonicalFile();
            String prefix=root.getPath().replace(File.separatorChar,'/')+"/";
            if(!canonical.startsWith(prefix))continue;
            String relative=canonical.substring(prefix.length()-1);
            if(relative.equals("/meta")||relative.matches("/dat/[A-Za-z0-9]{2}/[A-Za-z0-9]{16,128}"))return root;
        }
        throw new SecurityException("仅允许读取已支持游戏的资源索引和 dat 文件");
    }
    static boolean bili(String path){return BILI.equals(path!=null?path.replaceAll("/+$",""):"");}
    static String label(String path){return bili(path)?"B服（哔哩哔哩）":"官服";}
    static File stateDirectory(File files,String path){return bili(path)?new File(files,"channels/bili"):files;}
}
