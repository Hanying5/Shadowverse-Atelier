/* aoTuV encoding adapter. Upstream libraries retain their BSD licenses. */
#include <jni.h>
#include <stdio.h>
#include <stdint.h>
#include <math.h>
#include <ogg/ogg.h>
#include <vorbis/vorbisenc.h>

static int page(FILE *file, ogg_page *p){return fwrite(p->header,1,p->header_len,file)==(size_t)p->header_len&&fwrite(p->body,1,p->body_len,file)==(size_t)p->body_len;}
JNIEXPORT jboolean JNICALL Java_com_atelier_android_AudioEncoder_encodePcm(JNIEnv *env,jclass cls,jstring input,jstring output,jint channels,jint rate,jint targetChannels,jint targetRate){
 const char *src=(*env)->GetStringUTFChars(env,input,0),*dst=(*env)->GetStringUTFChars(env,output,0);
 FILE *in=NULL,*out=NULL;int ok=0,ready=0,stream=0,dsp=0,block=0;
 vorbis_info vi;vorbis_comment vc;vorbis_dsp_state vd;vorbis_block vb;ogg_stream_state os;ogg_page pg;ogg_packet packet,h1,h2,h3;
 if(channels<1||channels>2||targetChannels<1||targetChannels>2||rate<8000||rate>192000||targetRate<8000||targetRate>96000)goto done;
 in=fopen(src,"rb");out=fopen(dst,"wb");if(!in||!out)goto done;
 if(fseek(in,0,SEEK_END))goto done;long bytes=ftell(in);rewind(in);
 if(bytes<=0||bytes%(channels*2)||bytes/(double)(channels*2*rate)>120.0)goto done;
 long frames=bytes/(channels*2),count=(long)ceil(frames*(double)targetRate/rate);
 vorbis_info_init(&vi);vorbis_comment_init(&vc);ready=1;
 if(vorbis_encode_init_vbr(&vi,targetChannels,targetRate,0.4f))goto done;
 vorbis_comment_add_tag(&vc,"ENCODER","Shadowverse Atelier Android");
 if(vorbis_analysis_init(&vd,&vi))goto done;dsp=1;
 if(vorbis_block_init(&vd,&vb))goto done;block=1;
 if(ogg_stream_init(&os,0x4154454c))goto done;stream=1;
 vorbis_analysis_headerout(&vd,&vc,&h1,&h2,&h3);ogg_stream_packetin(&os,&h1);ogg_stream_packetin(&os,&h2);ogg_stream_packetin(&os,&h3);
 while(ogg_stream_flush(&os,&pg))if(!page(out,&pg))goto done;
 int16_t previous[2]={0},next[2]={0};long current=0;
 if(fread(previous,2,channels,in)!=(size_t)channels)goto done;
 if(frames>1){if(fread(next,2,channels,in)!=(size_t)channels)goto done;}else{next[0]=previous[0];next[1]=previous[1];}
 for(long at=0;at<=count;){
  int n=(int)((count-at)>1024?1024:count-at);float **buffer=vorbis_analysis_buffer(&vd,n?n:1);
  for(int j=0;j<n;j++){
   double position=(at+j)*(double)rate/targetRate;long index=(long)position;double fraction=position-index;
   while(current<index&&current<frames-1){previous[0]=next[0];previous[1]=next[1];current++;if(current<frames-1&&fread(next,2,channels,in)!=(size_t)channels)goto done;}
   float a=(previous[0]+(next[0]-previous[0])*fraction)/32768.f;
   float b=channels==2?(previous[1]+(next[1]-previous[1])*fraction)/32768.f:a;
   if(targetChannels==1)buffer[0][j]=(a+b)*0.5f;else{buffer[0][j]=a;buffer[1][j]=b;}
  }
  vorbis_analysis_wrote(&vd,n);at+=n;
  while(vorbis_analysis_blockout(&vd,&vb)==1){vorbis_analysis(&vb,NULL);vorbis_bitrate_addblock(&vb);while(vorbis_bitrate_flushpacket(&vd,&packet)){ogg_stream_packetin(&os,&packet);while(ogg_stream_pageout(&os,&pg))if(!page(out,&pg))goto done;}}
  if(!n)break;
 }
 while(ogg_stream_flush(&os,&pg))if(!page(out,&pg))goto done;
 ok=!ferror(out)&&!fflush(out);
done:
 if(stream)ogg_stream_clear(&os);if(block)vorbis_block_clear(&vb);if(dsp)vorbis_dsp_clear(&vd);if(ready){vorbis_comment_clear(&vc);vorbis_info_clear(&vi);}
 if(in)fclose(in);if(out&&fclose(out))ok=0;if(!ok)remove(dst);
 (*env)->ReleaseStringUTFChars(env,input,src);(*env)->ReleaseStringUTFChars(env,output,dst);return ok?JNI_TRUE:JNI_FALSE;
}
