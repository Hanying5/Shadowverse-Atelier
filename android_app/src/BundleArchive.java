package com.atelier.android;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

class BundleArchive {
    static final int LIMIT=96*1024*1024;
    final Map<String,byte[]> files=new LinkedHashMap<>();
    final Map<String,Integer> flags=new HashMap<>();
    private final byte[] prefix;
    private final int headerEnd;
    private static String string(ByteBuffer in)throws IOException{
        int start=in.position();
        while(in.hasRemaining()&&in.get()!=0){}
        int end=in.position()-1;
        if(end<start||in.get(end)!=0)throw new IOException("无效资源名称");
        return new String(in.array(),start,end-start,StandardCharsets.UTF_8);
    }
    private static byte[] read(ByteBuffer in,int size)throws IOException{
        if(size<0||size>in.remaining()||size>LIMIT)throw new IOException("无效区块大小");
        byte[] bytes=new byte[size];in.get(bytes);return bytes;
    }
    private static byte[] block(ByteBuffer in,int compressed,int plain,int method)throws IOException{
        byte[] src=read(in,compressed);
        if(plain<0||plain>LIMIT)throw new IOException("资源区块过大");
        if(method==0&&plain==compressed)return src;
        if(method==2||method==3)return MasterTable.unpackLz4(src,0,plain);
        throw new IOException("不支持的资源压缩方式 "+method);
    }
    static int align(int value,int n){return (value+n-1)&-n;}

    BundleArchive(byte[] data)throws IOException{
        ByteBuffer in=ByteBuffer.wrap(data);
        int version="UnityFS".equals(string(in))?in.getInt():0;
        if(version<6||version>8)throw new IOException("不支持的资源包版本");
        string(in);string(in);prefix=Arrays.copyOf(data,in.position());
        if(in.getLong()!=data.length)throw new IOException("资源包长度不符");
        int compressed=in.getInt(),plain=in.getInt(),options=in.getInt();
        headerEnd=version>=7?align(in.position(),16):in.position();
        if(compressed<0||compressed>data.length-headerEnd)throw new IOException("资源目录越界");
        boolean tail=(options&128)!=0;
        in.position(tail?data.length-compressed:headerEnd);
        ByteBuffer info=ByteBuffer.wrap(block(in,compressed,plain,options&63));
        if(tail){in.position(headerEnd);in.limit(data.length-compressed);}
        if((options&512)!=0)in.position(align(in.position(),16));
        info.position(16);
        int count=info.getInt();
        if(count<1||count>65536)throw new IOException("无效区块数量");
        int[] sizes=new int[count],compressedSizes=new int[count],modes=new int[count];
        long total=0;
        for(int i=0;i<count;i++){
            sizes[i]=info.getInt();compressedSizes[i]=info.getInt();modes[i]=info.getShort()&63;
            total+=sizes[i];if(sizes[i]<0||total>192L*1024*1024)throw new IOException("资源包过大");
        }
        int nodes=info.getInt();
        if(nodes<1||nodes>65536||nodes>info.remaining()/21)throw new IOException("无效资源条目数量");
        long allocated=0;
        TreeMap<Integer,byte[]> sections=new TreeMap<>();
        for(int i=0;i<nodes;i++){
            long off=info.getLong(),len=info.getLong();int flag=info.getInt();String path=string(info);
            if(off<0||len<0||len>total||off>total-len||files.containsKey(path))throw new IOException("无效文件目录");
            allocated+=len;
            if(allocated>total)throw new IOException("资源目录长度异常");
            Map.Entry<Integer,byte[]> prior=sections.floorEntry((int)off);
            Integer next=sections.ceilingKey((int)off);
            if(len>0&&((prior!=null&&prior.getKey()+prior.getValue().length>off)||(next!=null&&next<off+len)))
                throw new IOException("资源条目重叠");
            byte[] section=new byte[(int)len];files.put(path,section);flags.put(path,flag);
            if(len>0)sections.put((int)off,section);
        }
        int pos=0;
        for(int i=0;i<count;i++){
            byte[] decoded;int decodedOffset=0;
            if(modes[i]==0&&compressedSizes[i]==sizes[i]){
                if(sizes[i]<0||sizes[i]>in.remaining())throw new IOException("资源区块越界");
                decoded=data;decodedOffset=in.position();in.position(in.position()+sizes[i]);
            }else decoded=block(in,compressedSizes[i],sizes[i],modes[i]);
            int end=pos+sizes[i];
            Map.Entry<Integer,byte[]> node=sections.floorEntry(pos);
            if(node==null||node.getKey()+node.getValue().length<=pos)node=sections.ceilingEntry(pos);
            while(node!=null&&node.getKey()<end){
                int start=Math.max(pos,node.getKey()),stop=Math.min(end,node.getKey()+node.getValue().length);
                System.arraycopy(decoded,decodedOffset+start-pos,node.getValue(),start-node.getKey(),stop-start);
                node=sections.higherEntry(node.getKey());
            }
            pos=end;
        }
    }
    byte[] encode()throws IOException{
        long size=0,directory=34;for(Map.Entry<String,byte[]> entry:files.entrySet()){size+=entry.getValue().length;directory+=21+entry.getKey().getBytes(StandardCharsets.UTF_8).length;}
        long length=align(headerEnd+(int)directory,16)+size;if(length>Integer.MAX_VALUE)throw new IOException("资源包过大");final byte[] result=new byte[(int)length];
        writeTo(new OutputStream(){int pos;public void write(int b){result[pos++]=(byte)b;}public void write(byte[] b,int off,int len){System.arraycopy(b,off,result,pos,len);pos+=len;}});return result;
    }
    void writeTo(OutputStream target)throws IOException{
        int length=0;
        for(byte[] b:files.values())length+=b.length;
        ByteArrayOutputStream dir=new ByteArrayOutputStream();
        DataOutputStream index=new DataOutputStream(dir);
        index.write(new byte[16]);index.writeInt(1);index.writeInt(length);index.writeInt(length);index.writeShort(0);
        index.writeInt(files.size());int offset=0;
        for(Map.Entry<String,byte[]> e:files.entrySet()){
            index.writeLong(offset);index.writeLong(e.getValue().length);index.writeInt(flags.get(e.getKey()));
            index.write(e.getKey().getBytes(StandardCharsets.UTF_8));index.writeByte(0);offset+=e.getValue().length;
        }
        int head=headerEnd,start=align(head+dir.size(),16);
        DataOutputStream out=new DataOutputStream(target);out.write(prefix);out.writeLong(start+length);
        out.writeInt(dir.size());out.writeInt(dir.size());out.writeInt(0x240);
        out.write(new byte[head-prefix.length-20]);dir.writeTo(out);out.write(new byte[start-head-dir.size()]);
        for(byte[] b:files.values())out.write(b);

    }
}
