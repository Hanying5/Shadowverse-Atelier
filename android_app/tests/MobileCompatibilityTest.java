package com.atelier.android;

import java.io.*;
import java.util.*;

public class MobileCompatibilityTest {
    static byte[] fixture(int version,boolean tail,boolean overlap)throws IOException{
        ByteArrayOutputStream body=new ByteArrayOutputStream(),dir=new ByteArrayOutputStream();
        DataOutputStream data=new DataOutputStream(body),index=new DataOutputStream(dir);
        index.write(new byte[16]);index.writeInt(1);index.writeInt(8);index.writeInt(8);index.writeShort(0);
        index.writeInt(2);
        for(int i=0;i<2;i++){
            index.writeLong(overlap?0:4*i);index.writeLong(4);index.writeInt(0);index.writeBytes("file"+i);index.writeByte(0);
        }
        data.writeBytes("UnityFS");data.writeByte(0);data.writeInt(version);data.writeBytes("Unity");data.writeByte(0);data.writeBytes("test");data.writeByte(0);
        int head=body.size()+20;if(version>=7)head=BundleArchive.align(head,16);
        data.writeLong(head+dir.size()+8);data.writeInt(dir.size());data.writeInt(dir.size());data.writeInt(tail?192:64);
        data.write(new byte[head-body.size()]);
        if(!tail)dir.writeTo(data);
        data.writeLong(0x0102030405060708L);
        if(tail)dir.writeTo(data);
        return body.toByteArray();
    }
    public static void main(String[] args)throws Exception{
        for(int version=6;version<=8;version++)for(boolean tail:new boolean[]{false,true}){
            BundleArchive b=new BundleArchive(fixture(version,tail,false));
            if(!Arrays.equals(new BundleArchive(b.encode()).files.get("file1"),new byte[]{5,6,7,8}))throw new AssertionError();
            try{new BundleArchive(fixture(version,tail,true));throw new AssertionError();}catch(IOException ok){}
        }
        byte[] red={0,(byte)248,0,0,0,0,0,0};
        if(BlockColors.decode(red,3,2,false)[5]!=0xffff0000)throw new AssertionError();
        byte[] block=new byte[16];block[0]=77;System.arraycopy(red,0,block,8,8);
        if(BlockColors.decode(block,4,4,true)[0]!=0x4dff0000)throw new AssertionError();
        try{BlockColors.decode(red,4,4,true);throw new AssertionError();}catch(IOException ok){}
        System.out.println("PASS UnityFS 6/7/8 front + tail, overlap rejection, BC1/3 and truncation");
    }
}
