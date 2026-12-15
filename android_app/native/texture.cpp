#include <jni.h>
#include <cstdint>
#include <vector>
#include <algorithm>
#include "astc.h"
#include "backdrop.h"

extern "C" JNIEXPORT jbyteArray JNICALL Java_com_atelier_android_StageResources_projectFaceRgb(
        JNIEnv* env,jclass,jintArray input,jint w,jint h,jfloatArray matrix,jint size,jint face){
    if(!input||!matrix||w<1||h<1||int64_t(w)*h>16000000||env->GetArrayLength(input)!=w*h||env->GetArrayLength(matrix)!=9||(size!=1024&&size!=2048)||face<0||face>5)return nullptr;
    try{
        std::vector<uint32_t> source(size_t(w)*h);env->GetIntArrayRegion(input,0,w*h,reinterpret_cast<jint*>(source.data()));
        float basis[9];env->GetFloatArrayRegion(matrix,0,9,basis);for(float v:basis)if(!std::isfinite(v))return nullptr;
        std::vector<uint8_t> rgb(size_t(size)*size*3);uint8_t pixel[4];for(int y=0;y<size;y++)for(int x=0;x<size;x++){backdrop::sample(source.data(),w,h,basis,face,size,x,y,pixel);size_t p=(size_t(y)*size+x)*3;for(int c=0;c<3;c++)rgb[p+c]=pixel[c];}
        jbyteArray result=env->NewByteArray(rgb.size());if(result)env->SetByteArrayRegion(result,0,rgb.size(),reinterpret_cast<jbyte*>(rgb.data()));return result;
    }catch(...){return nullptr;}
}

extern "C" JNIEXPORT jbyteArray JNICALL Java_com_atelier_android_StageResources_projectFaces(
        JNIEnv* env,jclass,jintArray input,jint w,jint h,jfloatArray matrix,jint size,jboolean compatible){
    if(!input||!matrix||w<1||h<1||int64_t(w)*h>16000000||env->GetArrayLength(input)!=w*h||env->GetArrayLength(matrix)!=9||(size!=1024&&size!=2048))return nullptr;
    try{
        std::vector<uint32_t> source(size_t(w)*h);env->GetIntArrayRegion(input,0,w*h,reinterpret_cast<jint*>(source.data()));
        float basis[9];env->GetFloatArrayRegion(matrix,0,9,basis);for(float v:basis)if(!std::isfinite(v))return nullptr;
        int faceBytes=compatible?size*size*4:size*size/2;jbyteArray result=env->NewByteArray(faceBytes*6);if(!result)return nullptr;
        std::vector<uint8_t> pixels(faceBytes);
        for(int i=0;i<6;i++){backdrop::face(source.data(),w,h,basis,i,size,compatible,pixels.data());env->SetByteArrayRegion(result,i*faceBytes,faceBytes,reinterpret_cast<jbyte*>(pixels.data()));if(env->ExceptionCheck())return nullptr;}
        return result;
    }catch(...){return nullptr;}
}

extern "C" JNIEXPORT jintArray JNICALL Java_com_atelier_android_TextureBundle_decodeAstc(
        JNIEnv* env,jclass,jbyteArray encoded,jint w,jint h,jint block) {
    if(!encoded || w<1 || h<1 || int64_t(w)*h>16000000 || block<4 || block>12)return nullptr;
    size_t size=int64_t((w+block-1)/block)*((h+block-1)/block)*16;
    if(size>static_cast<size_t>(env->GetArrayLength(encoded)))return nullptr;
    try{
        std::vector<uint8_t> input(size);
        env->GetByteArrayRegion(encoded,0,size,reinterpret_cast<jbyte*>(input.data()));
        if(env->ExceptionCheck())return nullptr;
        std::vector<uint32_t> pixels(size_t(w)*h);
        if(!decode_astc(input.data(),w,h,block,block,pixels.data()))return nullptr;
        for(int y=0;y<h/2;y++)
            std::swap_ranges(pixels.begin()+y*w,pixels.begin()+(y+1)*w,pixels.begin()+(h-1-y)*w);
        jintArray result=env->NewIntArray(w*h);
        if(result)env->SetIntArrayRegion(result,0,w*h,reinterpret_cast<const jint*>(pixels.data()));
        return result;
    }catch(...){return nullptr;}
}
