package com.atelier.android;
import java.io.*;
public final class GameDirectoriesTest {
    static int count;
    static void check(boolean ok){count++;if(!ok)throw new AssertionError("case "+count);}
    static void reject(String path)throws Exception{try{GameDirectories.resourceRoot(new File(path));throw new AssertionError(path);}catch(SecurityException expected){count++;}}
    public static void main(String[] args)throws Exception{
        for(String root:GameDirectories.ROOTS){
            check(GameDirectories.supported(new File(root+"/")));
            check(GameDirectories.resourceRoot(new File(root+"/meta")).equals(new File(root).getCanonicalFile()));
            check(GameDirectories.resourceRoot(new File(root+"/dat/MP/MPYO5KYC53KIW72ZJNPCGQBSYU")).equals(new File(root).getCanonicalFile()));
            reject(root+"/../secret");reject(root+"/dat/MP/../../../meta");reject(root+"/dat/MP/short");reject(root+"/config");
        }
        reject(GameDirectories.BILI+"-other/meta");reject("/storage/emulated/0/Android/data/unrelated/files/meta");
        check(!GameDirectories.supported(new File(GameDirectories.BILI+"/dat")));
        check(GameDirectories.bili(GameDirectories.BILI+"/"));
        File files=new File("user-files");
        check(GameDirectories.stateDirectory(files,GameDirectories.OFFICIAL).equals(files));
        check(!GameDirectories.stateDirectory(files,GameDirectories.BILI).equals(files));
        check(GameDirectories.stateDirectory(files,GameDirectories.BILI).equals(new File(files,"channels/bili")));
        System.out.println("PASS "+count+" channel roots, traversal rejection, read/write whitelist and state isolation checks");
    }
}
