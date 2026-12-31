#include "frozen_c.hpp"
#include <jni.h>
#include <iomanip>
#include <limits>
#include <sstream>

namespace {
using namespace kb::frozen_c;
std::string stringValue(JNIEnv* e,jstring value){
 if(!value)return {};
 const char* raw=e->GetStringUTFChars(value,nullptr);kb::cpack::check(raw);
 std::string out(raw);e->ReleaseStringUTFChars(value,raw);return out;
}
std::string arrayValue(JNIEnv* e,jbyteArray value,size_t cap){
 kb::cpack::check(value);
 auto n=e->GetArrayLength(value);kb::cpack::check(n>=0&&size_t(n)<=cap);
 std::string out(size_t(n),'\0');e->GetByteArrayRegion(value,0,n,reinterpret_cast<jbyte*>(out.data()));
 kb::cpack::check(!e->ExceptionCheck());return out;
}
bool invoke(JNIEnv* env,jobject owner,const char* name,const char* descriptor,jvalue* args){
 auto klass=env->GetObjectClass(owner);kb::cpack::check(klass);
 auto method=env->GetMethodID(klass,name,descriptor);env->DeleteLocalRef(klass);
 kb::cpack::check(method&&!env->ExceptionCheck());
 bool ok=env->CallBooleanMethodA(owner,method,args)==JNI_TRUE;
 return !env->ExceptionCheck()&&ok;
}
}
extern "C" JNIEXPORT jstring JNICALL Java_dev_mykb_FrozenCModel_inspectCatalogNative(JNIEnv* env,jobject owner,jbyteArray rawManifest,jbyteArray signature){
 try{
  const auto manifest=arrayValue(env,rawManifest,1024),sig=arrayValue(env,signature,256);
  auto catalog=Catalog::verified(manifest,sig,[&](std::string_view,std::string_view){
   jvalue a[2]{};a[0].l=rawManifest;a[1].l=signature;
   return invoke(env,owner,"verifyManifest","([B[B)Z",a);
  });
  auto text=std::to_string(catalog.noticeBytes())+" "+std::string(catalog.noticeSha());
  return env->NewStringUTF(text.c_str());
 }catch(...){return nullptr;}
}
extern "C" JNIEXPORT jlong JNICALL Java_dev_mykb_FrozenCModel_openNative(JNIEnv* env,jobject owner,jint fd,jbyteArray rawManifest,jbyteArray signature){
 try{
  const auto manifest=arrayValue(env,rawManifest,1024),sig=arrayValue(env,signature,256);
  auto catalog=Catalog::verified(manifest,sig,[&](std::string_view,std::string_view){
   jvalue a[2]{};a[0].l=rawManifest;a[1].l=signature;
   return invoke(env,owner,"verifyManifest","([B[B)Z",a);
  });
  const std::string notice(catalog.noticeSha());auto jsha=env->NewStringUTF(notice.c_str());
  kb::cpack::check(jsha);
  jvalue na[2]{};na[0].l=jsha;na[1].j=jlong(catalog.noticeBytes());
  const auto noticeOk=invoke(env,owner,"verifyNotice","(Ljava/lang/String;J)Z",na);
  env->DeleteLocalRef(jsha);kb::cpack::check(noticeOk);
  auto loaded=cache().open(fd,[&](const uint8_t* data,size_t size,const char* sha){
   auto buffer=env->NewDirectByteBuffer(const_cast<uint8_t*>(data),jlong(size));
   auto digest=env->NewStringUTF(sha);kb::cpack::check(buffer&&digest);
   jvalue a[2]{};a[0].l=buffer;a[1].l=digest;
   bool ok=invoke(env,owner,"verifyPack","(Ljava/nio/ByteBuffer;Ljava/lang/String;)Z",a);
   env->DeleteLocalRef(buffer);env->DeleteLocalRef(digest);return ok;
  });
  return reinterpret_cast<jlong>(new Query(std::move(loaded)));
 }catch(...){return 0;} // Java pending exception retained; no credential or path logged
}
extern "C" JNIEXPORT jboolean JNICALL Java_dev_mykb_FrozenCModel_beginNative(JNIEnv*,jobject,jlong ptr,jlong ticket){
 return ptr&&ticket>0&&reinterpret_cast<Query*>(ptr)->begin(uint64_t(ticket));
}
extern "C" JNIEXPORT void JNICALL Java_dev_mykb_FrozenCModel_cancelNative(JNIEnv*,jobject,jlong ptr,jlong ticket){
 if(ptr&&ticket>0)reinterpret_cast<Query*>(ptr)->cancel(uint64_t(ticket));
}
extern "C" JNIEXPORT void JNICALL Java_dev_mykb_FrozenCModel_closeNative(JNIEnv*,jobject,jlong ptr){delete reinterpret_cast<Query*>(ptr);}
extern "C" JNIEXPORT jstring JNICALL Java_dev_mykb_FrozenCModel_rankNative(JNIEnv* env,jobject,jlong ptr,jlong ticket,jint mode,jstring prefix,jobjectArray history,jfloatArray path){
 if(!ptr||ticket<=0)return nullptr;
 auto& q=*reinterpret_cast<Query*>(ptr);
 try{
  kb::cpack::check(mode>=0&&mode<=3&&history&&env->GetArrayLength(history)==3);
  std::array<std::string,3> owned;std::array<std::string_view,3> views{};
  for(jsize i=0;i<3;++i){auto item=(jstring)env->GetObjectArrayElement(history,i);owned[i]=stringValue(env,item);if(item)env->DeleteLocalRef(item);views[i]=owned[i];}
  kb::cquery::Trace t{};if(path){kb::cpack::check(env->GetArrayLength(path)==65);env->GetFloatArrayRegion(path,0,65,t.data());kb::cpack::check(!env->ExceptionCheck());}
  auto r=q.rank(uint64_t(ticket),Mode(mode),stringValue(env,prefix),views,path?&t:nullptr);
  std::ostringstream out;out<<unsigned(r.state)<<' '<<r.ticket<<'\n'<<std::setprecision(std::numeric_limits<float>::max_digits10);
  if(r.state==State::Complete)for(auto h:r.hits)out<<h.id<<' '<<h.score<<' '<<q.word(h.id,Mode(mode))<<'\n';
  return env->NewStringUTF(out.str().c_str());
 }catch(...){q.cancel(uint64_t(ticket));return nullptr;}
}
