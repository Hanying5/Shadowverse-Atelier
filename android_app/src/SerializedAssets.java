package com.atelier.android;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Bounded Unity serialized v22 object table editor. Unchanged type metadata is retained. */
final class SerializedAssets {
    final byte[] original;
    final int dataOffset;
    final List<Entry> objects=new ArrayList<>();
    final Map<Integer,UnityTree.Node> schemas=new HashMap<>();
    final List<String> externals=new ArrayList<>();
    final List<byte[]> typeRecords=new ArrayList<>();int typeCountOffset,objectCountOffset,objectsEnd,externalCountOffset,externalsEnd;
    final List<byte[]> externalRecords=new ArrayList<>();
    final List<Integer> dependencyOffsets=new ArrayList<>();
    final List<long[]> scriptReferences=new ArrayList<>();
    static final class Entry {
        final long id;final int type,slot,start,length;byte[] changed;
        UnityTree.Node schema;
        Entry(long id,int type,int slot,int start,int length){this.id=id;this.type=type;this.slot=slot;this.start=start;this.length=length;}
    }
    SerializedAssets(byte[] bytes)throws IOException{
        this(bytes,bytes.length);
    }
    SerializedAssets(byte[] bytes,long fileLength)throws IOException{
        original=bytes;
        try{
            ByteBuffer header=ByteBuffer.wrap(bytes);
            if(bytes.length<48||header.getInt(8)!=22||bytes[16]!=0||header.getLong(24)!=fileLength)throw new IOException("不支持的序列化资源版本");
            long offset=header.getLong(32);if(offset<48||offset>bytes.length)throw new IOException("序列化资源目录越界");dataOffset=(int)offset;
            ByteBuffer in=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);in.position(48);cstring(in);in.getInt();boolean tree=in.get()!=0;
            typeCountOffset=in.position();int count=count(in,65536);int[] types=new int[count];
            for(int i=0;i<count;i++){
                int recordStart=in.position();int type=types[i]=in.getInt();in.get();in.getShort();
                if(type==114)skip(in,16);skip(in,16);
                if(tree){int nodes=count(in,1000000),strings=count(in,16*1024*1024);schemas.put(i,UnityTree.schema(in,nodes,strings));int deps=count(in,65536);dependencyOffsets.add(in.position()-recordStart);skip(in,Math.multiplyExact(deps,4));}
                typeRecords.add(Arrays.copyOfRange(bytes,recordStart,in.position()));
            }
            objectCountOffset=in.position();int size=count(in,1000000);
            for(int i=0;i<size;i++){
                in.position(BundleArchive.align(in.position(),4));int slot=in.position();long id=in.getLong(),start=in.getLong();int length=in.getInt(),type=in.getInt();
                if(type<0||type>=types.length||start<0||length<0||start>fileLength-dataOffset-length||start>Integer.MAX_VALUE-dataOffset)throw new IOException("资源对象越界");
                Entry entry=new Entry(id,types[type],slot,dataOffset+(int)start,length);objects.add(entry);entry.schema=schemas.get(type);
            }
            objectsEnd=in.position();int scripts=count(in,65536);for(int i=0;i<scripts;i++){int fid=in.getInt();in.position(BundleArchive.align(in.position(),4));scriptReferences.add(new long[]{fid,in.getLong()});}
            externalCountOffset=in.position();int external=count(in,65536);for(int i=0;i<external;i++){int recordStart=in.position();cstring(in);skip(in,20);int begin=in.position();cstring(in);externals.add(new String(bytes,begin,in.position()-begin-1,StandardCharsets.UTF_8));externalRecords.add(Arrays.copyOfRange(bytes,recordStart,in.position()));}
            externalsEnd=in.position();if(in.position()>dataOffset)throw new IOException("资源对象目录越界");
        }catch(BufferUnderflowException|IndexOutOfBoundsException|ArithmeticException e){throw new IOException("序列化资源目录损坏",e);}
    }
    private static int count(ByteBuffer in,int max)throws IOException{int n=in.getInt();if(n<0||n>max)throw new IOException("资源计数异常");return n;}
    private static void skip(ByteBuffer in,int n)throws IOException{if(n<0||n>in.remaining())throw new IOException("资源字段越界");in.position(in.position()+n);}
    private static void cstring(ByteBuffer in)throws IOException{int count=0;while(in.hasRemaining()){if(in.get()==0)return;if(++count>4096)break;}throw new IOException("资源字符串异常");}
    byte[] raw(Entry entry){return entry.changed==null?Arrays.copyOfRange(original,entry.start,entry.start+entry.length):entry.changed;}
    UnityTree.Value tree(Entry entry)throws IOException{return UnityTree.read(entry.schema,raw(entry));}
    void save(Entry entry,UnityTree.Value tree)throws IOException{entry.changed=UnityTree.write(tree);}
    byte[] encode()throws IOException{
        List<Entry> ordered=new ArrayList<>(objects);ordered.sort(Comparator.comparingLong(e->e.id));
        long length=0;for(Entry entry:ordered){length=(length+7)&~7L;length+=entry.changed==null?entry.length:entry.changed.length;if(length>192L*1024*1024)throw new IOException("序列化资源过大");}
        byte[] result=new byte[Math.addExact(dataOffset,(int)length)];System.arraycopy(original,0,result,0,dataOffset);ByteBuffer slots=ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN);int position=0;
        List<Integer> directorySlots=new ArrayList<>();for(Entry entry:objects)directorySlots.add(entry.slot);Collections.sort(directorySlots);int directoryIndex=0;
        for(Entry entry:ordered){int slot=directorySlots.get(directoryIndex++);position=BundleArchive.align(position,8);int size=entry.changed==null?entry.length:entry.changed.length;slots.putLong(slot,entry.id);slots.putLong(slot+8,position);slots.putInt(slot+16,size);slots.putInt(slot+20,ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN).getInt(entry.slot+20));if(entry.changed==null)System.arraycopy(original,entry.start,result,dataOffset+position,size);else System.arraycopy(entry.changed,0,result,dataOffset+position,size);position+=size;}
        ByteBuffer.wrap(result).putLong(24,result.length);return result;
    }
    byte[] appendExternal(byte[] record)throws IOException{
        byte[] encoded=encode();SerializedAssets base=new SerializedAssets(encoded);int nextOffset=BundleArchive.align(base.dataOffset+record.length,16);byte[] result=new byte[nextOffset+encoded.length-base.dataOffset];System.arraycopy(encoded,0,result,0,base.externalsEnd);System.arraycopy(record,0,result,base.externalsEnd,record.length);System.arraycopy(encoded,base.externalsEnd,result,base.externalsEnd+record.length,base.dataOffset-base.externalsEnd);System.arraycopy(encoded,base.dataOffset,result,nextOffset,encoded.length-base.dataOffset);ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN).putInt(base.externalCountOffset,base.externals.size()+1);ByteBuffer be=ByteBuffer.wrap(result);be.putInt(20,be.getInt(20)+record.length);be.putLong(24,result.length);be.putLong(32,nextOffset);return result;
    }
    byte[] appendTexture(SerializedAssets source,Entry texture,byte[] body)throws IOException{
        byte[] encoded=encode();SerializedAssets base=new SerializedAssets(encoded);int type=-1;for(Entry e:base.objects)if(e.type==28){type=ByteBuffer.wrap(encoded).order(ByteOrder.LITTLE_ENDIAN).getInt(e.slot+20);break;}
        byte[] typeRecord=new byte[0];if(type<0){type=base.typeRecords.size();int sourceType=ByteBuffer.wrap(source.original).order(ByteOrder.LITTLE_ENDIAN).getInt(texture.slot+20);typeRecord=source.typeRecords.get(sourceType);}
        long id=2;Set<Long> ids=new HashSet<>();for(Entry e:base.objects)ids.add(e.id);while(ids.contains(id))id++;
        int dataSize=encoded.length-base.dataOffset,position=BundleArchive.align(dataSize,8),oldStart=BundleArchive.align(base.objectCountOffset+4,4),newStart=BundleArchive.align(base.objectCountOffset+typeRecord.length+4,4),paddingDelta=newStart-oldStart-typeRecord.length,delta=typeRecord.length+paddingDelta+24;
        int newOffset=BundleArchive.align(base.dataOffset+delta,16);byte[] result=new byte[newOffset+position+body.length];
        ByteArrayOutputStream metadata=new ByteArrayOutputStream();metadata.write(encoded,0,base.objectCountOffset);metadata.write(typeRecord);metadata.write(encoded,base.objectCountOffset,4);for(int pad=base.objectCountOffset+typeRecord.length+4;pad<newStart;pad++)metadata.write(0);metadata.write(encoded,oldStart,base.objectsEnd-oldStart);
        metadata.write(ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).putLong(id).putLong(position).putInt(body.length).putInt(type).array());metadata.write(encoded,base.objectsEnd,base.dataOffset-base.objectsEnd);byte[] header=metadata.toByteArray();System.arraycopy(header,0,result,0,header.length);
        ByteBuffer le=ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN);le.putInt(base.typeCountOffset,base.typeRecords.size()+(typeRecord.length==0?0:1));le.putInt(base.objectCountOffset+typeRecord.length,base.objects.size()+1);
        ByteBuffer be=ByteBuffer.wrap(result);be.putInt(20,be.getInt(20)+delta);be.putLong(24,result.length);be.putLong(32,newOffset);
        System.arraycopy(encoded,base.dataOffset,result,newOffset,dataSize);System.arraycopy(body,0,result,newOffset+position,body.length);return result;
    }
    static byte[] replaceAlignedString(byte[] raw,String before,String after)throws IOException{
        byte[] old=before.getBytes(StandardCharsets.UTF_8),next=after.getBytes(StandardCharsets.UTF_8);ByteArrayOutputStream out=new ByteArrayOutputStream();int copied=0;
        ByteBuffer input=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<=raw.length-4-old.length;i+=4){
            if(input.getInt(i)!=old.length)continue;boolean match=true;for(int j=0;j<old.length;j++)if(raw[i+4+j]!=old[j]){match=false;break;}if(!match)continue;
            int end=BundleArchive.align(i+4+old.length,4);if(end>raw.length)throw new IOException("字符串边界无效");
            out.write(raw,copied,i-copied);out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(next.length).array());out.write(next);for(int pad=next.length;pad%4!=0;pad++)out.write(0);
            copied=end;i=end-4;
        }
        if(copied==0)return raw;out.write(raw,copied,raw.length-copied);return out.toByteArray();
    }
    boolean rename(int classId,String before,String after)throws IOException{
        boolean changed=false;for(Entry entry:objects)if(entry.type==classId){byte[] raw=raw(entry),next=replaceAlignedString(raw,before,after);if(next!=raw){entry.changed=next;changed=true;}}return changed;
    }
}
