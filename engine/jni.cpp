#include "net.hpp"
#include <jni.h>
#include <mutex>
using namespace kb;
static string str(JNIEnv *env,jstring s){
    auto p=env->GetStringUTFChars(s,nullptr);
    string v(p);env->ReleaseStringUTFChars(s,p);return v;
}
static vector<string> split(const string &s){
    std::istringstream in(s);vector<string> out;
    for(string w;in>>w;)out.push_back(w);
    return out;
}
extern "C" JNIEXPORT jlong JNICALL Java_dev_mykb_Model_openNet(JNIEnv *env,jobject,jobjectArray parts,jstring modelGeneration){
    static std::mutex lock;
    std::lock_guard<std::mutex> guard(lock);
    static std::weak_ptr<Bank> cached;
    static string generation;
    auto wanted=str(env,modelGeneration);
    auto bank=generation==wanted?cached.lock():nullptr;
    if(!bank){
        if(!parts)return 0;
        int i=0;
        try{
            bank=std::make_shared<Bank>([&](const char*){
                auto a=(jbyteArray)env->GetObjectArrayElement(parts,i++);
                string s(env->GetArrayLength(a),0);
                env->GetByteArrayRegion(a,0,s.size(),(jbyte*)s.data());return s;
            });
            bank->modelId=wanted;cached=bank;generation=wanted;
        }catch(...){env->ThrowNew(env->FindClass("java/lang/IllegalStateException"),"Cannot load keyboard model");return 0;}
    }
    auto e=new Engine;e->bank=bank;
    return reinterpret_cast<jlong>(e);
}
extern "C" JNIEXPORT void JNICALL Java_dev_mykb_Model_closeNet(JNIEnv*,jobject,jlong ptr){delete reinterpret_cast<Engine*>(ptr);}
extern "C" JNIEXPORT jboolean JNICALL Java_dev_mykb_Model_updateNet(JNIEnv *env,jobject,jlong ptr,jstring before,jstring word,jstring old,jint n,jboolean peer,jfloatArray path){
    auto &e=*reinterpret_cast<Engine*>(ptr);
    auto w=str(env,word);
    if(path){
        Trace t;env->GetFloatArrayRegion(path,0,65,t.data());
        e.repair(t,w,str(env,old));
    }else e.learn(split(str(env,before)),w,str(env,old),n,peer);
    return e.bank->ids.count(w)!=0;
}
extern "C" JNIEXPORT jstring JNICALL Java_dev_mykb_Model_rankNet(JNIEnv *env,jobject,jlong ptr,jstring before,jstring prefix,jint mode,jfloatArray params,jfloatArray path,jstring only){
    auto &e=*reinterpret_cast<Engine*>(ptr);
    Trace t{};Params d{};
    env->GetFloatArrayRegion(params,0,79,d.data());
    if(path)env->GetFloatArrayRegion(path,0,65,t.data());
    std::ostringstream out;
    out.precision(9);
    for(auto &h:e.rank(split(str(env,before)),str(env,prefix),mode,d,t,str(env,only))){
        out<<h.word<<' '<<h.score;
        for(auto x:h.x)out<<' '<<x;
        out<<'\n';
    }
    return env->NewStringUTF(out.str().c_str());
}

extern "C" JNIEXPORT jfloatArray JNICALL Java_dev_mykb_Model_adapter(JNIEnv *env,jobject,jlong ptr){
    auto &e=*reinterpret_cast<Engine*>(ptr);
    auto a=env->NewFloatArray(64);
    env->SetFloatArrayRegion(a,0,64,e.adapter.data());
    return a;
}

static string bytes(JNIEnv *env,jbyteArray a){
    string out(env->GetArrayLength(a),0);
    env->GetByteArrayRegion(a,0,out.size(),reinterpret_cast<jbyte*>(out.data()));
    return out;
}
static jbyteArray packed(JNIEnv *env,const string &v){
    auto a=env->NewByteArray(v.size());
    env->SetByteArrayRegion(a,0,v.size(),reinterpret_cast<const jbyte*>(v.data()));
    return a;
}
extern "C" JNIEXPORT jbyteArray JNICALL Java_dev_mykb_Model_evidenceNet(JNIEnv *env,jobject,jlong ptr,jstring prev,jstring word,jstring old,jint n,jfloatArray path){
    Trace t{};
    if(path)env->GetFloatArrayRegion(path,0,65,t.data());
    return packed(env,reinterpret_cast<Engine*>(ptr)->evidence(str(env,prev),str(env,word),str(env,old),n,path?&t:nullptr));
}
extern "C" JNIEXPORT jboolean JNICALL Java_dev_mykb_Model_installNet(JNIEnv *env,jobject,jlong ptr,jbyteArray blob){
    return reinterpret_cast<Engine*>(ptr)->install(bytes(env,blob));
}
extern "C" JNIEXPORT jbyteArray JNICALL Java_dev_mykb_Model_fitNet(JNIEnv *env,jobject,jbyteArray blob,jbyteArray batch){
    auto model=std::make_unique<Projection>();
    if(env->GetArrayLength(blob) && !model->decode(bytes(env,blob)))return nullptr;
    if(!model->fit(bytes(env,batch)))return nullptr;
    return packed(env,model->encode());
}

#include "supplement.hpp"
extern "C" JNIEXPORT jboolean JNICALL Java_dev_mykb_Model_improvesThirdNet(JNIEnv* env,jobject,jlong ptr,jfloatArray path,jstring a,jstring b,jstring c,jstring extra){
    if(!ptr||!path||env->GetArrayLength(path)!=65||!a||!b||!c||!extra)return false;
    Trace trace{};
    env->GetFloatArrayRegion(path,0,65,trace.data());
    if(env->ExceptionCheck())return false;
    return improvesThird(*reinterpret_cast<Engine*>(ptr),trace,{str(env,a),str(env,b),str(env,c)},str(env,extra));
}
