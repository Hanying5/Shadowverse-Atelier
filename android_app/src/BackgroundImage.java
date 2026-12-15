package com.atelier.android;
import java.io.IOException;
/** Final sRGB white overlay, matching the PC canvas white percentage. */
final class BackgroundImage {
    static void whiten(int[] pixels,double percent)throws IOException{
        if(!Double.isFinite(percent)||percent<0||percent>100)throw new IOException("白化程度须在 0 到 100 之间");
        if(percent==0)return;
        double keep=1-percent/100;
        for(int i=0;i<pixels.length;i++){
            int color=pixels[i];int r=(int)Math.round(255-(255-((color>>>16)&255))*keep),g=(int)Math.round(255-(255-((color>>>8)&255))*keep),b=(int)Math.round(255-(255-(color&255))*keep);
            pixels[i]=0xff000000|(r<<16)|(g<<8)|b;
        }
    }
}
