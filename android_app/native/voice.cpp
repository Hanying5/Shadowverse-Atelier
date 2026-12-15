#include <jni.h>
#include <fstream>
#include <string>
#include <sstream>
#include "wwriff.h"

static std::string path(JNIEnv* env,jstring text) {
    const char* value=env->GetStringUTFChars(text,nullptr);
    if(!value)throw std::bad_alloc();
    std::string result(value);
    env->ReleaseStringUTFChars(text,value);
    return result;
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_atelier_android_MainActivity_decodeWem(
    JNIEnv* env,jclass,jstring source,jstring books,jstring output) {
    try {
        Wwise_RIFF_Vorbis decoder(path(env,source),path(env,books),false,false,kNoForcePacketFormat);
        std::ofstream target(path(env,output),std::ios::binary);
        if(!target)return JNI_FALSE;
        decoder.generate_ogg(target);
        target.close();
        return target.good()?JNI_TRUE:JNI_FALSE;
    } catch(const Parse_error& error) {
        std::ostringstream details;details<<error;
        env->ThrowNew(env->FindClass("java/io/IOException"),details.str().c_str());return JNI_FALSE;
    } catch(const std::exception& error) {
        env->ThrowNew(env->FindClass("java/io/IOException"),error.what());return JNI_FALSE;
    } catch(...) {return JNI_FALSE;}
}
