#include <iostream>
#include "swipe_supplement.h"
#include <openssl/x509.h>
#include <fstream>
#include "frozen_c_qt.h"
#include "../engine/frozen_c.hpp"
#include <cassert>
#include <openssl/evp.h>
using namespace keyboardModels::frozen;
int main(int argc,char** argv){
 QCoreApplication app(argc,argv);
 assert(argc==2);
 if(!supplementEnabled)assert(!official());
 QTemporaryDir root;assert(root.isValid());
 const QString dir=root.path()+"/keyboard-model-c-v2";
 assert(QDir().mkdir(dir,QFileDevice::ReadOwner|QFileDevice::WriteOwner|QFileDevice::ExeOwner));
 const QByteArray notice="Fixture for signed local cache test only.\n";
 QByteArray manifest=QByteArray::fromStdString(std::string(kb::frozen_c::Catalog::header))+QByteArray::number(notice.size())+":"+QCryptographicHash::hash(notice,QCryptographicHash::Sha256).toHex()+"\n";
 auto key=EVP_PKEY_Q_keygen(nullptr,nullptr,"RSA",size_t(2048));assert(key);
 QByteArray sig(256,0),pub(i2d_PUBKEY(key,nullptr),0);
 auto ptr=reinterpret_cast<unsigned char*>(pub.data());
 assert(i2d_PUBKEY(key,&ptr)==pub.size());
 auto ctx=EVP_MD_CTX_new();size_t n=256;
 assert(EVP_DigestSignInit(ctx,nullptr,EVP_sha256(),nullptr,key)==1);
 assert(EVP_DigestSign(ctx,(unsigned char*)sig.data(),&n,(const unsigned char*)manifest.data(),manifest.size())==1&&n==256);
 EVP_MD_CTX_free(ctx);EVP_PKEY_free(key);
 auto put=[&](QString name,QByteArray value){
  QFile out(dir+"/"+name);assert(out.open(QIODevice::WriteOnly));
  assert(out.write(value)==value.size()&&out.setPermissions(QFileDevice::ReadOwner));
 };
 put("catalog.txt",manifest);put("catalog.sig",sig);put("NOTICE.txt",notice);
 assert(QFile::copy(argv[1],dir+"/selected-c.pack"));
 assert(!prepareCandidate(root.path(),manifest,QByteArray(256,0),pub,1));
 auto model=prepareCandidate(root.path(),manifest,sig,pub,7);assert(model);
 std::array<float,65> t{};for(auto& v:t)assert(std::cin>>v);
 auto result=model->query(1,Head::Gesture,"",{},&t);
 assert(result&&result->supported&&result->generation==7&&result->hits.size()==3);
 for(auto h:result->hits)std::cout<<h.word.toStdString()<<" ";
 assert(!model->query(1,Head::Gesture,"",{},&t));
 assert(prepareCandidate(root.path(),manifest,sig,pub,8));

 kb::Engine base;
 base.bank=std::make_shared<kb::Bank>([](const std::string& name){
   std::ifstream f("models/keyboard-model-v1/"+name,std::ios::binary);
   return std::string(std::istreambuf_iterator<char>(f),{});
 });
 auto top=base.rank({},"",2,{},t);
 assert(top.size()==3);
 SwipeSupplement lane;
 lane.warm([&]{return prepareCandidate(root.path(),manifest,sig,pub,10);});
 QElapsedTimer timer;timer.start();
 auto until=[&](auto finished){while(!finished() && timer.elapsed()<15000){app.processEvents();QThread::msleep(1);}assert(finished());};
 until([&]{return lane.ready();});
 int callbacks=0;
 lane.submit(t,[&](QString){assert(false);});
 lane.invalidate();
 lane.submit(t,[&](QString extra){
   assert(extra=="mineralizes");
   std::array<std::string,3> prior{top[0].word,top[1].word,top[2].word};
   assert(kb::improvesThird(base,t,prior,extra.toStdString()));
   assert(!kb::improvesThird(base,t,prior,top[0].word));
   ++callbacks;
 });
 until([&]{return callbacks==1;});
 std::cout<<"stale cancellation and protected alternative passed\n";
}
