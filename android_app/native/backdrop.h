#pragma once
#include <cstdint>
#include <cmath>
#include <algorithm>
#include <limits>

namespace backdrop {
inline uint16_t rgb565(int r,int g,int b){return uint16_t(((r*31+127)/255)<<11|((g*63+127)/255)<<5|((b*31+127)/255));}
inline void rgb(uint16_t v,int* c){c[0]=((v>>11)&31)*255/31;c[1]=((v>>5)&63)*255/63;c[2]=(v&31)*255/31;}
inline void bc1(const uint8_t* rgba,uint8_t* out){
 int lo[3]={255,255,255},hi[3]={0,0,0};
 for(int p=0;p<16;p++)for(int c=0;c<3;c++){lo[c]=std::min(lo[c],int(rgba[p*4+c]));hi[c]=std::max(hi[c],int(rgba[p*4+c]));}
 uint16_t a=rgb565(hi[0],hi[1],hi[2]),b=rgb565(lo[0],lo[1],lo[2]);
 if(a<b)std::swap(a,b);if(a==b){if(a<65535)a++;else b--;}
 int palette[4][3];rgb(a,palette[0]);rgb(b,palette[1]);
 for(int c=0;c<3;c++){palette[2][c]=(2*palette[0][c]+palette[1][c])/3;palette[3][c]=(palette[0][c]+2*palette[1][c])/3;}
 uint32_t indices=0;
 for(int p=0;p<16;p++){int best=0,score=std::numeric_limits<int>::max();for(int i=0;i<4;i++){int error=0;for(int c=0;c<3;c++){int d=int(rgba[p*4+c])-palette[i][c];error+=d*d;}if(error<score){score=error;best=i;}}indices|=uint32_t(best)<<(p*2);}
 out[0]=a;out[1]=a>>8;out[2]=b;out[3]=b>>8;for(int i=0;i<4;i++)out[4+i]=indices>>(8*i);
}
inline void sample(const uint32_t* source,int w,int h,const float* basis,int face,int size,int x,int y,uint8_t* pixel){
 float u=(x+.5f)*2/size-1,v=(y+.5f)*2/size-1,dir[3];
 switch(face){case 0:dir[0]=1;dir[1]=-v;dir[2]=-u;break;case 1:dir[0]=-1;dir[1]=-v;dir[2]=u;break;case 2:dir[0]=u;dir[1]=1;dir[2]=v;break;case 3:dir[0]=u;dir[1]=-1;dir[2]=-v;break;case 4:dir[0]=u;dir[1]=-v;dir[2]=1;break;default:dir[0]=-u;dir[1]=-v;dir[2]=-1;}
 float d[3]={0,0,0};for(int i=0;i<3;i++)for(int k=0;k<3;k++)d[i]+=dir[k]*basis[k*3+i];
 float depth=std::max(d[2],.0001f)*.57735026919f;
 float sx=std::max(0.f,std::min(float(w-1),(.5f+d[0]/(2*depth*w/h))*w)),sy=std::max(0.f,std::min(float(h-1),(.5f-d[1]/(2*depth))*h));
 int x0=int(sx),y0=int(sy),x1=std::min(x0+1,w-1),y1=std::min(y0+1,h-1);float fx=sx-x0,fy=sy-y0;
 uint32_t a=source[y0*w+x0],b=source[y0*w+x1],c=source[y1*w+x0],e=source[y1*w+x1];
 for(int i=0;i<3;i++){int shift=16-i*8;float top=((a>>shift)&255)*(1-fx)+((b>>shift)&255)*fx,bottom=((c>>shift)&255)*(1-fx)+((e>>shift)&255)*fx;pixel[i]=uint8_t(top*(1-fy)+bottom*fy+.5f);}pixel[3]=255;
}
inline void face(const uint32_t* source,int w,int h,const float* basis,int face,int size,bool compatible,uint8_t* output){
 if(compatible){for(int y=0;y<size;y++)for(int x=0;x<size;x++)sample(source,w,h,basis,face,size,x,y,output+(y*size+x)*4);}
 else for(int y=0;y<size;y+=4)for(int x=0;x<size;x+=4){uint8_t block[64];for(int j=0;j<4;j++)for(int i=0;i<4;i++)sample(source,w,h,basis,face,size,x+i,y+j,block+(j*4+i)*4);bc1(block,output+((y/4)*(size/4)+x/4)*8);}
}
}
