package com.atelier.android;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** BC1/BC3 base mip, Unity bottom-up to Android ARGB. */
final class BlockColors {
    private static int rgb(int value){
        int r=value>>>11,g=value>>5&63,b=value&31;
        return (r*255/31<<16)|(g*255/63<<8)|b*255/31;
    }
    private static int mix(int a,int b,int weight,int total){
        int result=0;
        for(int shift=0;shift<=16;shift+=8){
            int channel=((a>>shift&255)*weight+(b>>shift&255)*(total-weight))/total;
            result|=channel<<shift;
        }
        return result;
    }
    static int[] decode(byte[] data,int w,int h,boolean bc3)throws IOException{
        if(w<=0||h<=0||(long)w*h>24*1024*1024||
                (long)((w+3)/4)*((h+3)/4)*(bc3?16:8)>data.length)
            throw new IOException("DXT 贴图尺寸或像素长度异常");
        ByteBuffer in=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int[] pixels=new int[w*h],colors=new int[4],alpha=new int[8];
        for(int y=0;y<h;y+=4)for(int x=0;x<w;x+=4){
            long indices=0;
            if(bc3){
                long word=in.getLong();
                indices=word>>>16;
                alpha[0]=(int)word&255;
                alpha[1]=(int)(word>>>8)&255;
                int n=alpha[0]>alpha[1]?7:5;
                alpha[6]=0;alpha[7]=255;
                for(int i=1;i<n;i++)alpha[i+1]=((n-i)*alpha[0]+i*alpha[1])/n;
            }
            int a=in.getShort()&65535,b=in.getShort()&65535,bits=in.getInt();
            colors[0]=rgb(a);colors[1]=rgb(b);
            boolean transparent=!bc3&&a<=b;
            colors[2]=mix(colors[0],colors[1],transparent?1:2,transparent?2:3);
            colors[3]=transparent?0:mix(colors[0],colors[1],1,3);
            for(int i=0;i<16;i++){
                int px=x+i%4,py=y+i/4;
                if(px>=w||py>=h)continue;
                int c=bits>>>(2*i)&3;
                int opacity=bc3?alpha[(int)(indices>>>(3*i))&7]:transparent&&c==3?0:255;
                pixels[(h-1-py)*w+px]=colors[c]|opacity<<24;
            }
        }
        return pixels;
    }
}
