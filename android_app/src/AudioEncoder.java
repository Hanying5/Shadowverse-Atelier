package com.atelier.android;

import android.content.Context;
import android.media.*;
import android.net.Uri;
import java.io.*;
import java.nio.*;
import java.util.concurrent.TimeUnit;

/** Local decode -> aoTuV -> separate WEM packer process. No network service. */
final class AudioEncoder {
    private static native boolean encodePcm(String input,String output,int channels,int rate,int targetChannels,int targetRate);
    static void unpack(Context context,byte[] clip,File output)throws Exception{
        System.loadLibrary("atelier_voice");
        File src=File.createTempFile("preview-",".wem",context.getCacheDir());
        File books=File.createTempFile("books-",".bin",context.getCacheDir());
        try{
            java.nio.file.Files.write(src.toPath(),clip);
            try(InputStream in=context.getAssets().open("packed_codebooks_aoTuV_603.bin")){
                java.nio.file.Files.copy(in,books.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            if(!MainActivity.decodeWem(src.getPath(),books.getPath(),output.getPath()))throw new IOException("无法解码此音轨");
        }finally{src.delete();books.delete();}
    }
    static byte[] replacement(Context context,Uri uri,byte[] template,int percent)throws Exception {
        if(percent<0||percent>200)throw new IOException("音量超出范围");
        if(uri==null&&percent==100)return template;
        File input=File.createTempFile("voice-input-",".audio",context.getCacheDir());
        File pcm=File.createTempFile("voice-pcm-",".raw",context.getCacheDir());
        File ogg=File.createTempFile("voice-encoded-",".ogg",context.getCacheDir());
        File wem=File.createTempFile("voice-encoded-",".wem",context.getCacheDir());
        File errors=File.createTempFile("voice-encoder-",".log",context.getCacheDir());
        Process process=null;
        try{
            if(uri==null)unpack(context,template,input);
            else try(InputStream in=context.getContentResolver().openInputStream(uri);OutputStream out=new FileOutputStream(input)){
                byte[] buffer=new byte[65536];int n;long total=0;
                while((n=in.read(buffer))!=-1){total+=n;if(total>64L*1024*1024)throw new IOException("音频文件超过 64 MB，请先缩短音轨");out.write(buffer,0,n);}
            }
            // WEM input remains lossless; ordinary WAV is decoded and converted below.
            if(isWem(input)){if(input.length()>16*1024*1024)throw new IOException("WEM 音轨超过 16 MB");return java.nio.file.Files.readAllBytes(input.toPath());}
            int[] target=vorbisInfo(template,true);
            int[] source=decode(input,pcm,percent);
            System.loadLibrary("atelier_encoder");
            if(!encodePcm(pcm.getPath(),ogg.getPath(),source[0],source[1],target[0],target[1]))throw new IOException("本机 Vorbis 编码失败，请使用 120 秒以内的单声道或双声道音频");
            File tool=new File(context.getApplicationInfo().nativeLibraryDir,"libatelier_wemtool.so");
            process=new ProcessBuilder(tool.getPath(),ogg.getPath(),wem.getPath()).redirectErrorStream(true).redirectOutput(errors).start();
            if(!process.waitFor(90,TimeUnit.SECONDS)){process.destroyForcibly();throw new IOException("语音转换超时");}
            if(process.exitValue()!=0||wem.length()<24||wem.length()>16*1024*1024)throw new IOException("WEM 封装失败："+new String(java.nio.file.Files.readAllBytes(errors.toPath()),"UTF-8"));
            byte[] result=java.nio.file.Files.readAllBytes(wem.toPath());vorbisInfo(result,true);
            File books=new File(context.getCacheDir(),"packed_codebooks_aoTuV_603.bin");
            try(InputStream in=context.getAssets().open(books.getName());OutputStream out=new FileOutputStream(books)){byte[] buffer=new byte[65536];int n;while((n=in.read(buffer))!=-1)out.write(buffer,0,n);}
            System.loadLibrary("atelier_voice");
            if(!MainActivity.decodeWem(wem.getPath(),books.getPath(),ogg.getPath()))throw new IOException("生成的 WEM 未通过反向解码校验，未应用修改");
            return result;
        }finally{
            if(process!=null&&process.isAlive())process.destroyForcibly();
            for(File file:new File[]{input,pcm,ogg,wem,errors})file.delete();
        }
    }
    private static boolean isWem(File file)throws IOException{
        try(RandomAccessFile in=new RandomAccessFile(file,"r")){
            if(in.length()<12||in.readInt()!=0x52494646)return false;
            in.seek(8);if(in.readInt()!=0x57415645)return false;
            while(in.getFilePointer()<=in.length()-8){int tag=in.readInt();long size=Integer.toUnsignedLong(Integer.reverseBytes(in.readInt()));long start=in.getFilePointer();if(size>in.length()-start)return false;if(tag==0x666d7420&&size>=16)return in.readUnsignedByte()==255&&in.readUnsignedByte()==255;in.seek(start+size+(size&1));}
            return false;
        }
    }
    private static int[] vorbisInfo(byte[] bytes,boolean required)throws IOException{
        if(bytes.length>=12&&ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(0)==0x46464952){
            ByteBuffer b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            for(int at=12;at<=bytes.length-8;){
                int size=b.getInt(at+4);if(size<0||size>bytes.length-at-8)break;
                if(b.getInt(at)==0x20746d66&&size>=16){
                    int codec=b.getShort(at+8)&65535,channels=b.getShort(at+10)&65535,rate=b.getInt(at+12);
                    if(codec==65535&&channels>=1&&channels<=2&&rate>=8000&&rate<=96000)return new int[]{channels,rate};
                    break;
                }at+=8+size+(size&1);
            }
        }
        if(required)throw new IOException("当前语音槽不是支持的 Wwise Vorbis 音轨");return null;
    }
    private static int[] decode(File input,File output,int percent)throws Exception{
        MediaExtractor extractor=new MediaExtractor();MediaCodec codec=null;
        try(FileOutputStream out=new FileOutputStream(output)){
            extractor.setDataSource(input.getPath());int track=-1;MediaFormat format=null;
            for(int n=0;n<extractor.getTrackCount();n++){MediaFormat f=extractor.getTrackFormat(n);if(f.getString(MediaFormat.KEY_MIME).startsWith("audio/")){track=n;format=f;break;}}
            if(track<0)throw new IOException("文件没有可解码的音轨");extractor.selectTrack(track);
            if(format.containsKey(MediaFormat.KEY_DURATION)&&format.getLong(MediaFormat.KEY_DURATION)>120000000L)throw new IOException("语音不能超过 120 秒");
            int channels=format.getInteger(MediaFormat.KEY_CHANNEL_COUNT),rate=format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            format.setInteger(MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_16BIT);
            codec=MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));codec.configure(format,null,null,0);codec.start();
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();boolean inputDone=false,outputDone=false;long total=0,deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(90);
            while(!outputDone){
                if(System.nanoTime()>deadline)throw new IOException("音频解码超时");
                if(!inputDone){int index=codec.dequeueInputBuffer(10000);if(index>=0){ByteBuffer b=codec.getInputBuffer(index);int n=extractor.readSampleData(b,0);if(n<0){codec.queueInputBuffer(index,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputDone=true;}else{codec.queueInputBuffer(index,0,n,extractor.getSampleTime(),0);extractor.advance();}}}
                int index=codec.dequeueOutputBuffer(info,10000);
                if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){MediaFormat f=codec.getOutputFormat();channels=f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);rate=f.getInteger(MediaFormat.KEY_SAMPLE_RATE);if(f.containsKey(MediaFormat.KEY_PCM_ENCODING)&&f.getInteger(MediaFormat.KEY_PCM_ENCODING)!=AudioFormat.ENCODING_PCM_16BIT)throw new IOException("设备未输出 16 位 PCM");}
                else if(index>=0){try{if(info.size>0){if(channels<1||channels>2||rate<8000||rate>192000)throw new IOException("仅支持单声道或双声道音频");total+=info.size;if(total>120L*rate*channels*2)throw new IOException("语音不能超过 120 秒");ByteBuffer b=codec.getOutputBuffer(index);b.position(info.offset);b.limit(info.offset+info.size);byte[] buffer=new byte[Math.min(65536,info.size)];while(b.hasRemaining()){int n=Math.min(buffer.length,b.remaining());b.get(buffer,0,n);
                    if(percent!=100){
                        ShortBuffer samples=ByteBuffer.wrap(buffer,0,n).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
                        for(int i=0;i<samples.limit();i++){
                            int sample=Math.round(samples.get(i)*percent/100f);
                            samples.put(i,(short)Math.max(-32768,Math.min(32767,sample)));
                        }
                    }
                    out.write(buffer,0,n);}}outputDone=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;}finally{codec.releaseOutputBuffer(index,false);}}
            }
            if(total==0)throw new IOException("音轨没有音频内容");return new int[]{channels,rate};
        }finally{if(codec!=null)codec.release();extractor.release();}
    }
}
