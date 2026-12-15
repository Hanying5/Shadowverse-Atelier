package com.atelier.android;

import java.io.*;
import java.nio.*;
import java.util.*;

/** External WEM streams in an Android AKPK sound bank. */
final class VoiceBank {
    private final byte[] original;
    private final List<Entry> entries=new ArrayList<>();
    final List<Entry> clips=new ArrayList<>();
    static final class Entry{
        final int pos,size,index,alignment;
        final long id;
        Entry bank;
        Entry(int p,int size,int index,int alignment,long id){this.pos=p;this.size=size;this.index=index;this.alignment=alignment;this.id=id;}
    }
    VoiceBank(byte[] data)throws IOException{
        original=data;
        if(data.length<28||read(data,0)!=0x4b504b41)throw new IOException("语音包格式无效");
        int start=28+read(data,12);
        for(int i=0;i<3;i++){
            int len=read(data,16+i*4);
            if(len==0)continue;
            if(start<28||len<4||start>data.length-len)throw new IOException("语音包索引损坏");
            int count=read(data,start);
            if(count<0||4L+20L*count!=len)throw new IOException("语音包条目无效");
            for(int n=0;n<count;n++){
                int off=start+4+n*20,align=read(data,off+4),size=read(data,off+8);
                long pos=Integer.toUnsignedLong(read(data,off+12))*align;
                if(align<=0||align>65536||size<0||pos<0||pos>data.length-size)throw new IOException("语音包范围无效");
                entries.add(new Entry((int)pos,size,off,align,Integer.toUnsignedLong(read(data,off))));
            }
            start+=len;
        }
        entries.sort(Comparator.comparingInt(e->e.pos));
        int end=start;
        for(Entry e:entries){
            if(e.pos<end)throw new IOException("语音数据重叠");end=e.pos+e.size;
            if(e.size>=12&&read(data,e.pos)==0x46464952&&read(data,e.pos+8)==0x45564157)clips.add(e);
        }
        // Some homes store WEMs inside a BKHD bank (DIDX/DATA), others use external AKPK media.
        for(Entry bank:entries)if(bank.size>=8&&read(data,bank.pos)==0x44484b42){
            int index=-1,indexSize=0,pixels=-1,pixelSize=0;
            for(int at=bank.pos;at+8<=bank.pos+bank.size;){int size=read(data,at+4);if(size<0||size>bank.pos+bank.size-at-8)throw new IOException("语音银行区块损坏");int tag=read(data,at);if(tag==0x58444944){index=at+8;indexSize=size;}if(tag==0x41544144){pixels=at+8;pixelSize=size;}at+=8+size;}
            if(index<0&&pixels<0)continue;
            if(index<0||pixels<0||indexSize%12!=0)throw new IOException("内嵌语音索引损坏");
            for(int at=index;at<index+indexSize;at+=12){int offset=read(data,at+4),size=read(data,at+8);if(offset<0||size<12||offset>pixelSize-size)throw new IOException("内嵌语音范围无效");int pos=pixels+offset;if(read(data,pos)!=0x46464952||read(data,pos+8)!=0x45564157)throw new IOException("不支持的内嵌语音数据");Entry clip=new Entry(pos,size,at,1,Integer.toUnsignedLong(read(data,at)));clip.bank=bank;clips.add(clip);}
        }
    }
    private static int read(byte[] data,int offset){return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getInt(offset);}
    byte[] clip(int index){Entry e=clips.get(index);return Arrays.copyOfRange(original,e.pos,e.pos+e.size);}
    Map<Integer,String> labels(Map<String,String> events){
        Map<Long,byte[]> objects=new HashMap<>();
        for(Entry entry:entries){
            int start=entry.pos,end=start+entry.size;
            if(entry.size<8||read(original,start)!=0x44484b42)continue;
            for(int k=start;k+8<=end;){
                int len=read(original,k+4);if(len<0||len>end-k-8)break;
                if(read(original,k)==0x43524948&&len>=4){
                    int at=k+12,stop=k+8+len;
                    while(at+5<=stop){
                        int size=read(original,at+1);
                        if(size<4||size>stop-at-5)break;
                        byte[] item=Arrays.copyOfRange(original,at+5,at+5+size);
                        objects.put(Integer.toUnsignedLong(read(item,0)),item);at+=5+size;
                    }
                }
                k+=8+len;
            }
        }
        Map<Integer,String> result=new HashMap<>();
        for(Map.Entry<String,String> event:events.entrySet()){
            long hash=2166136261L;for(byte c:event.getKey().toLowerCase(Locale.ROOT).getBytes(java.nio.charset.StandardCharsets.UTF_8))hash=((hash*16777619L)&0xffffffffL)^(c&255);
            try{
                byte[] e=objects.get(hash),action=objects.get(Integer.toUnsignedLong(read(e,5))),sound=objects.get(Integer.toUnsignedLong(read(action,6)));
                long media=Integer.toUnsignedLong(read(sound,9));
                for(int i=0;i<clips.size();i++)if(clips.get(i).id==media){
                    String previous=result.get(i),label=event.getValue();
                    result.put(i,previous==null?label:Arrays.asList(previous.split(" / ")).contains(label)?previous:previous+" / "+label);
                }
            }catch(Exception ignored){}
        }
        return result;
    }
    private static void integer(ByteArrayOutputStream out,int value)throws IOException{out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array());}
    private byte[] replaceEmbedded(Entry target,byte[] wem)throws IOException{
        Entry bank=target.bank;int index=-1,indexSize=0,pixels=-1;
        for(int at=bank.pos;at+8<=bank.pos+bank.size;at+=8+read(original,at+4)){if(read(original,at)==0x58444944){index=at+8;indexSize=read(original,at+4);}if(read(original,at)==0x41544144)pixels=at+8;}
        if(index<0||pixels<0)throw new IOException("内嵌语音银行缺少 DIDX/DATA");
        byte[] table=Arrays.copyOfRange(original,index,index+indexSize);ByteBuffer directory=ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN);ByteArrayOutputStream data=new ByteArrayOutputStream();
        for(int at=0;at<table.length;at+=12){int offset=directory.getInt(at+4),size=directory.getInt(at+8);while(data.size()%16!=0)data.write(0);directory.putInt(at+4,data.size());if(Integer.toUnsignedLong(directory.getInt(at))==target.id){directory.putInt(at+8,wem.length);data.write(wem);}else data.write(original,pixels+offset,size);}
        ByteArrayOutputStream result=new ByteArrayOutputStream();
        for(int at=bank.pos;at+8<=bank.pos+bank.size;at+=8+read(original,at+4)){int tag=read(original,at),size=read(original,at+4);integer(result,tag);byte[] changed=tag==0x58444944?table:tag==0x41544144?data.toByteArray():null;integer(result,changed==null?size:changed.length);if(changed==null)result.write(original,at+8,size);else result.write(changed);}
        return result.toByteArray();
    }
    byte[] replace(int index,byte[] wem)throws IOException{
        if(wem.length<24||read(wem,0)!=0x46464952||read(wem,8)!=0x45564157||read(wem,4)!=wem.length-8)
            throw new IOException("请选择 Wwise WEM 文件");
        int from=12;
        while(from<=wem.length-8&&read(wem,from)!=0x20746d66){
            int size=read(wem,from+4);if(size<0||size>wem.length-from-8)throw new IOException("语音区块损坏");from+=8+size+(size%2);
        }
        if(from>wem.length-10||wem[from+8]!=(byte)255||wem[from+9]!=(byte)255)throw new IOException("语音需为 Wwise Vorbis 格式");
        Entry target=clips.get(index);
        byte[] bankBytes=target.bank==null?null:replaceEmbedded(target,wem);
        Entry packTarget=target.bank==null?target:target.bank;
        byte[] replacement=bankBytes==null?wem:bankBytes;
        int headerSize=entries.get(0).pos;
        long length=headerSize;
        for(Entry e:entries){
            length+=(e.alignment-length%e.alignment)%e.alignment;
            length+=e==packTarget?replacement.length:e.size;
            if(length>192L*1024*1024)throw new IOException("替换后的语音包超过 192 MB，请缩短音轨");
        }
        Runtime runtime=Runtime.getRuntime();long available=runtime.maxMemory()-runtime.totalMemory()+runtime.freeMemory();
        if(length>available-8L*1024*1024)throw new IOException("当前内存不足以重建语音包，请保存其他修改并重启工坊后重试");
        byte[] result=new byte[(int)length];
        System.arraycopy(original,0,result,0,headerSize);
        ByteBuffer directory=ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN);
        int pos=headerSize;
        for(Entry e:entries){
            pos+=(e.alignment-pos%e.alignment)%e.alignment;
            directory.putInt(e.index+8,e==packTarget?replacement.length:e.size);directory.putInt(e.index+12,pos/e.alignment);
            int size=e==packTarget?replacement.length:e.size;
            System.arraycopy(e==packTarget?replacement:original,e==packTarget?0:e.pos,result,pos,size);pos+=size;
        }
        return result;
    }
}
