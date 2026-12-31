#include "frozen_c_qt.h"
#include "model_cache.h"
#include "../engine/frozen_c.hpp"
#include <openssl/evp.h>
#include <openssl/x509.h>
#include <fcntl.h>
#include <unistd.h>

namespace keyboardModels::frozen {
using namespace kb::frozen_c;
namespace {
struct Fd{
 int value=-1;
 explicit Fd(const QString& name){value=open(QFile::encodeName(name).constData(),O_RDONLY|O_CLOEXEC|O_NOFOLLOW);kb::cpack::check(value>=0);}
 ~Fd(){if(value>=0)close(value);}
 Fd(const Fd&)=delete;Fd& operator=(const Fd&)=delete;
};
std::string_view view(const QByteArray& a){return {a.constData(),size_t(a.size())};}
bool signature(std::string_view bytes,std::string_view sig,const QByteArray& key){
 if(key.isEmpty()||sig.size()!=256)return false;
 using Key=std::unique_ptr<EVP_PKEY,decltype(&EVP_PKEY_free)>;
 using Context=std::unique_ptr<EVP_MD_CTX,decltype(&EVP_MD_CTX_free)>;
 auto ptr=reinterpret_cast<const unsigned char*>(key.constData());
 Key k(d2i_PUBKEY(nullptr,&ptr,key.size()),EVP_PKEY_free);
 Context ctx(EVP_MD_CTX_new(),EVP_MD_CTX_free);
 return k&&EVP_PKEY_base_id(k.get())==EVP_PKEY_RSA&&ctx&&EVP_DigestVerifyInit(ctx.get(),nullptr,EVP_sha256(),nullptr,k.get())==1&&
  EVP_DigestVerify(ctx.get(),reinterpret_cast<const unsigned char*>(sig.data()),sig.size(),reinterpret_cast<const unsigned char*>(bytes.data()),bytes.size())==1;
}
bool same(const struct stat& a,const struct stat& b){
 return a.st_dev==b.st_dev&&a.st_ino==b.st_ino&&a.st_size==b.st_size&&a.st_mtim.tv_sec==b.st_mtim.tv_sec&&a.st_mtim.tv_nsec==b.st_mtim.tv_nsec&&
  a.st_ctim.tv_sec==b.st_ctim.tv_sec&&a.st_ctim.tv_nsec==b.st_ctim.tv_nsec;
}
bool privateDigest(const QString& path,qint64 size,QByteArrayView expected){
 try{
  Fd fd(path);struct stat before{},after{};
  if(fstat(fd.value,&before)||!S_ISREG(before.st_mode)||before.st_uid!=geteuid()||(before.st_mode&0777)!=0400||before.st_nlink!=1||before.st_size!=size)return false;
  QFile input;if(!input.open(fd.value,QIODevice::ReadOnly,QFileDevice::DontCloseHandle))return false;
  QCryptographicHash hash(QCryptographicHash::Sha256);
  if(!hash.addData(&input)||fstat(fd.value,&after)||!same(before,after))return false;
  return QByteArrayView(hash.result().toHex())==expected;
 }catch(...){return false;}
}
bool privateDir(const QString& path){
 if(!QDir().mkpath(path))return false;
 struct stat st{};auto native=QFile::encodeName(path);
 if(lstat(native.constData(),&st)||!S_ISDIR(st.st_mode)||st.st_uid!=geteuid())return false;
 return (st.st_mode&0777)==0700||chmod(native.constData(),0700)==0;
}
bool privateWrite(const QString& path,const QByteArray& bytes){
 QSaveFile file(path);return file.open(QIODevice::WriteOnly)&&file.setPermissions(QFileDevice::ReadOwner)&&file.write(bytes)==bytes.size()&&file.commit();
}
bool exactMetadata(const QString& path,const QByteArray& bytes){
 return privateDigest(path,bytes.size(),QCryptographicHash::hash(bytes,QCryptographicHash::Sha256).toHex());
}
std::shared_ptr<const Model> openModel(const QString& dir,const kb::frozen_c::Catalog& c){
 kb::cpack::check(privateDigest(dir+"/NOTICE.txt",qint64(c.noticeBytes()),QByteArrayView(c.noticeSha().data(),qsizetype(c.noticeSha().size()))));
 Fd fd(dir+"/selected-c.pack");
 return cache().open(fd.value,[](const uint8_t* bytes,size_t size,const char* expected){
  return QCryptographicHash::hash(QByteArrayView(reinterpret_cast<const char*>(bytes),qsizetype(size)),QCryptographicHash::Sha256).toHex()==expected;
 });
}
}
struct Candidate::Owner{
 Query query;quint64 generation;std::atomic<quint64> wanted{0};std::mutex gate;
 Owner(std::shared_ptr<const Model> m,quint64 g):query(std::move(m)),generation(g){}
};
Candidate::Candidate(std::unique_ptr<Owner> owner):owner_(std::move(owner)){}
Candidate::~Candidate()=default; // worker only after original outstanding query joined
void Candidate::cancel(quint64 ticket){if(owner_&&ticket){std::lock_guard<std::mutex> lock(owner_->gate);quint64 active=ticket;owner_->wanted.compare_exchange_strong(active,0);owner_->query.cancel(ticket);}}
std::optional<Result> Candidate::query(quint64 ticket,Head head,const QString& prefix,const std::array<QString,3>& history,const std::array<float,65>* trace){
 if(!owner_||!ticket)return {};
 auto& owner=*owner_;
 {std::lock_guard<std::mutex> lock(owner.gate);if(!owner.query.begin(ticket))return {};
 owner.wanted.store(ticket,std::memory_order_release);}
 // Platform owner must retire cancelled callback/generation before publish.
 auto p=prefix.toUtf8();std::array<QByteArray,3> h{};std::array<std::string_view,3> views{};
 for(size_t i=0;i<3;++i){h[i]=history[i].toUtf8();views[i]=view(h[i]);}
 auto value=owner.query.rank(ticket,Mode(head),view(p),views,trace);
 quint64 expected=ticket;if(!owner.wanted.compare_exchange_strong(expected,0)||value.state==State::Cancelled)return {};
 Result result{owner.generation,ticket,value.state==State::Complete,{}};
 if(result.supported)for(auto hit:value.hits){auto word=owner.query.word(hit.id,Mode(head));result.hits.append({hit.id,QString::fromLatin1(word.data(),qsizetype(word.size())),hit.score});}
 return result;
}
std::unique_ptr<Candidate> prepareCandidate(QString root,QByteArray manifest,QByteArray sig,QByteArray trustedKey,quint64 generation){
 try{
  kb::cpack::check(generation&&privateDir(root));
  auto catalog=kb::frozen_c::Catalog::verified(view(manifest),view(sig),[&](auto m,auto s){return signature(m,s,trustedKey);});
  QLockFile lock(root+"/download.lock");kb::cpack::check(lockCache(root,lock));
  const QString target=root+"/keyboard-model-c-v2",stage=target+".part";
  auto candidate=[&](const QString& directory){return std::unique_ptr<Candidate>(new Candidate(std::make_unique<Candidate::Owner>(openModel(directory,catalog),generation)));};
  if(QFileInfo::exists(target)){
   auto encoded=QFile::encodeName(target);struct stat st{};
   kb::cpack::check(!lstat(encoded.constData(),&st)&&S_ISDIR(st.st_mode)&&st.st_uid==geteuid()&&!(st.st_mode&077));
   kb::cpack::check(exactMetadata(target+"/catalog.txt",manifest)&&exactMetadata(target+"/catalog.sig",sig));
   return candidate(target);
  }
  kb::cpack::check(privateDir(stage));
  const QList<Part> parts={{"selected-c.pack",qint64(packBytes),QByteArray(packSha)},{"NOTICE.txt",qint64(catalog.noticeBytes()),QByteArray(catalog.noticeSha().data(),qsizetype(catalog.noticeSha().size()))}};
  QNetworkAccessManager manager;
  for(const auto& part:parts){
   if(QThread::currentThread()->isInterruptionRequested())return {};
   auto path=stage+"/"+part.name;
   if(privateDigest(path,part.size,part.sha))continue;
   // Never remove an unrelated or foreign object; a failed stage retains
   // data for explicit recovery, ordinary V1 loader stays usable.
   kb::cpack::check(!QFileInfo::exists(path)&&!QFileInfo(path).isSymLink());
   QSaveFile file(path);
   kb::cpack::check(file.open(QIODevice::WriteOnly)&&file.setPermissions(QFileDevice::ReadOwner)&&
    get(manager,QUrl("https://raw.githubusercontent.com/ItsMeSamey/mykb/main/models/keyboard-model-c-v2/"+part.name),part.size,file,part.sha,part.size)&&file.commit());
  }
  auto result=candidate(stage);
  kb::cpack::check((exactMetadata(stage+"/catalog.txt",manifest)||(!QFileInfo::exists(stage+"/catalog.txt")&&privateWrite(stage+"/catalog.txt",manifest)))&&
   (exactMetadata(stage+"/catalog.sig",sig)||(!QFileInfo::exists(stage+"/catalog.sig")&&privateWrite(stage+"/catalog.sig",sig)))&&
   !QFileInfo::exists(target)&&QDir().rename(stage,target));
  return result;
 }catch(...){return {};}
}

std::unique_ptr<Candidate> official(){
 if(!supplementEnabled)return {};
 const auto root=cacheRoot()+QStringLiteral("-supplement");
 const auto dir=root+"/keyboard-model-c-v2";
 const bool cached=QFileInfo::exists(dir);
 const auto key=QByteArray::fromBase64("MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAugd0gP85LHTVe3To22XcnaYbjcEHw1OamVZQiw5UEJsbfIHwFnUg7WNOQ8Be73PwYpN2wKSXH2hMjEZCm/cadgnnlCbH4B931C6U0y1ZPRqCP+y2tULoE6x1H01girnzEbxPXR9x7xRRpa5Hgk7hzaiVoGBDjzJd/MIW8u6M5Kc0YE1DkIAebmj2PgK71U4zsFWv/d7BB6CDkY8LyFlhwPkyNwBUqVpCFpHFVPPYcD2vYubRvTtfVoNWV5gEw+hVoIYkQY/5kApkmCe1KB2bE6lEZRDE8Gcq7uReqWJTx2nKpvCrKz/chYv88CzLVqp1cnpbLfMg0IUreF/H3zwqpwIDAQAB");
 QNetworkAccessManager manager;
 auto read=[&](QString name,qint64 limit)->QByteArray{
  if(cached){
   QFile file(dir+"/"+name);
   if(!QFileInfo(file).isFile()||QFileInfo(file).isSymLink()||!file.open(QIODevice::ReadOnly))return {};
   auto data=file.read(limit+1);
   return data.size()<=limit?data:QByteArray{};
  }
  QByteArray data;QBuffer buffer(&data);buffer.open(QIODevice::WriteOnly);
  const QUrl url("https://raw.githubusercontent.com/ItsMeSamey/mykb/main/models/keyboard-model-c-v2/"+name);
  return get(manager,url,limit,buffer)?data:QByteArray{};
 };
 auto raw=read("catalog.txt",1024);
 if(raw.isEmpty()||QCryptographicHash::hash(raw,QCryptographicHash::Sha256).toHex()!=approvedCatalogSha256)return {};
 return prepareCandidate(root,raw,read("catalog.sig",256),key,1);
}
}
