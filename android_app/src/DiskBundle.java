package com.atelier.android;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Disk-backed UnityFS reader for large shader packages; only one compressed block lives in RAM. */
final class DiskBundle implements Closeable {
    static final class Part{String name;long offset,size;int flags;}
    final List<Part> parts=new ArrayList<>();private final File file;final RandomAccessFile data;
    DiskBundle(InputStream source,byte[] key,long seed,File cache)throws IOException{
        file=File.createTempFile("unity-blocks-",".bin",cache);data=new RandomAccessFile(file,"rw");
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FilterInputStream(source){
            long pos;public int read()throws IOException{int b=super.read();if(b>=0){if(pos>=256)b^=(key[(int)((pos/8)%key.length)]^(byte)(seed>>>(8*(pos%8))))&255;pos++;}return b;}
            public int read(byte[] b,int off,int len)throws IOException{int n=super.read(b,off,len);for(int j=0;j<n;j++,pos++)if(pos>=256)b[off+j]^=key[(int)((pos/8)%key.length)]^(byte)(seed>>>(8*(pos%8)));return n;}
        }))){
            if(!string(in).equals("UnityFS")||in.readInt()!=8)throw new IOException("不支持的资源包版本");
            String engine=string(in),version=string(in);long position=8+4+engine.getBytes(StandardCharsets.UTF_8).length+1+version.getBytes(StandardCharsets.UTF_8).length+1;
            long fileSize=in.readLong();int packed=in.readInt(),plain=in.readInt(),flags=in.readInt();position+=20;
            if((flags&128)!=0||fileSize<position)throw new IOException("不支持的资源包目录");
            int pad=(int)((16-position%16)%16);skip(in,pad);position+=pad;
            byte[] info=block(in,packed,plain,flags&63);position+=packed;
            if((flags&512)!=0)skip(in,(int)((16-position%16)%16));
            DataInputStream meta=new DataInputStream(new ByteArrayInputStream(info));skip(meta,16);int count=meta.readInt();
            if(count<1||count>65536)throw new IOException("资源区块计数异常");
            int[] sizes=new int[count],compressed=new int[count],modes=new int[count];long total=0;
            for(int i=0;i<count;i++){sizes[i]=meta.readInt();compressed[i]=meta.readInt();modes[i]=meta.readUnsignedShort()&63;total+=sizes[i];if(sizes[i]<0||total>1024L*1024*1024)throw new IOException("资源包过大");}
            int nodes=meta.readInt();if(nodes<1||nodes>65536)throw new IOException("资源目录异常");
            for(int i=0;i<nodes;i++){Part p=new Part();p.offset=meta.readLong();p.size=meta.readLong();p.flags=meta.readInt();p.name=string(meta);if(p.offset<0||p.size<0||p.offset>total-p.size)throw new IOException("资源文件越界");parts.add(p);}
            for(int i=0;i<count;i++)data.write(block(in,compressed[i],sizes[i],modes[i]));
            if(data.length()!=total)throw new IOException("展开资源长度不一致");
        }catch(Exception e){data.close();file.delete();if(e instanceof IOException)throw(IOException)e;throw new IOException(e);}
    }
    private static String string(DataInputStream in)throws IOException{ByteArrayOutputStream s=new ByteArrayOutputStream();int b;while((b=in.readUnsignedByte())!=0){if(s.size()>4096)throw new IOException("资源名称过长");s.write(b);}return new String(s.toByteArray(),StandardCharsets.UTF_8);}
    private static void skip(DataInputStream in,int n)throws IOException{for(int i=0;i<n;i++)in.readByte();}
    private static byte[] block(DataInputStream in,int packed,int plain,int method)throws IOException{
        if(packed<0||plain<0||packed>16*1024*1024||plain>16*1024*1024)throw new IOException("资源区块过大");byte[] bytes=new byte[packed];in.readFully(bytes);
        if(method==0&&packed==plain)return bytes;if(method==2||method==3)return MasterTable.unpackLz4(bytes,0,plain);throw new IOException("不支持的区块压缩格式");
    }
    SerializedAssets metadata(Part part)throws IOException{
        data.seek(part.offset);byte[] header=new byte[48];data.readFully(header);long size=ByteBuffer.wrap(header).getLong(32);
        if(size<48||size>16*1024*1024||size>part.size)throw new IOException("资源元数据过大");byte[] bytes=new byte[(int)size];data.seek(part.offset);data.readFully(bytes);return new SerializedAssets(bytes,part.size);
    }
    byte[] object(Part part,SerializedAssets.Entry entry)throws IOException{if(entry.length>16*1024*1024)throw new IOException("资源对象过大");byte[] bytes=new byte[entry.length];data.seek(part.offset+entry.start);data.readFully(bytes);return bytes;}
    public void close()throws IOException{try{data.close();}finally{file.delete();}}
}
