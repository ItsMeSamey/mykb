#pragma once
#include "c_score.hpp"
#include "c_gesture_policy.hpp"
#include <atomic>
#include <cerrno>
#include <fcntl.h>
#include <memory>
#include <mutex>
#include <string>
#include <string_view>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

namespace kb::frozen_c {
inline constexpr char packSha[]="0cbf2175cb3188cda724b610317d0ad7fbda8243451d4df54d5f518821ecf064";
inline constexpr char checkpoint[]="6f8747d76b9780441dd5d9dbe5d384244580aea1f4cb521229fc9aca15c9f9e7";
inline constexpr char modelId[]="cpack2-0cbf2175cb3188cda724b610317d0ad7fbda8243451d4df54d5f518821ecf064";
inline constexpr size_t packBytes=21644452;
inline constexpr bool productionEnabled=false; // unrestricted raw C heads
inline bool canonicalDigest(std::string_view x){
 return x.size()==64&&std::all_of(x.begin(),x.end(),[](char c){return (c>='0'&&c<='9')||(c>='a'&&c<='f');});
}
// This token is available only after the exact manifest bytes passed a
// caller-supplied trusted-key signature verifier. No key from the manifest;
// runtime key provisioning and explicit activation remain separately held.
class Catalog final{
 uint64_t noticeBytes_=0;std::array<char,64> noticeSha_{};
 Catalog(uint64_t size,std::string_view sha):noticeBytes_(size){std::copy(sha.begin(),sha.end(),noticeSha_.begin());}
public:
 uint64_t noticeBytes()const{return noticeBytes_;}
 std::string_view noticeSha()const{return {noticeSha_.data(),noticeSha_.size()};}
 static constexpr std::string_view release="keyboard-model-c-v2";
 static constexpr std::string_view header=
  "format=2\nversion=2\nrelease=keyboard-model-c-v2\n"
  "modelId=cpack2-0cbf2175cb3188cda724b610317d0ad7fbda8243451d4df54d5f518821ecf064\n"
  "checkpoint=6f8747d76b9780441dd5d9dbe5d384244580aea1f4cb521229fc9aca15c9f9e7\n"
  "selected-c.pack=21644452:0cbf2175cb3188cda724b610317d0ad7fbda8243451d4df54d5f518821ecf064\n"
  "NOTICE.txt=";
 template<class Verify> static Catalog verified(std::string_view manifest,std::string_view sig,Verify&& verify){
  cpack::check(manifest.size()<=1024&&sig.size()==256&&manifest.size()>=header.size()&&manifest.substr(0,header.size())==header&&manifest.back()=='\n');
  auto rest=manifest.substr(header.size());rest.remove_suffix(1);
  auto colon=rest.find(':');cpack::check(colon!=rest.npos&&colon>0&&colon<=7);
  auto digits=rest.substr(0,colon);auto sha=rest.substr(colon+1);cpack::check(digits.front()!='0'&&canonicalDigest(sha));
  uint64_t size=0;for(char c:digits){cpack::check(c>='0'&&c<='9');size=size*10+unsigned(c-'0');}
  cpack::check(size>0&&size<=4*1024*1024&&verify(manifest,sig));
  return Catalog(size,sha);
 }
};
struct FileIdentity{
 using Stat=struct stat;
 decltype(Stat::st_dev) dev{}; decltype(Stat::st_ino) ino{}; decltype(Stat::st_size) size{}; decltype(Stat::st_uid) uid{}; decltype(Stat::st_mode) mode{}; decltype(Stat::st_nlink) links{}; timespec mtime{},ctime{};
 static FileIdentity read(int fd){
  struct stat st{};const auto flags=fcntl(fd,F_GETFL);
  cpack::check(flags>=0&&(flags&O_ACCMODE)==O_RDONLY&&fstat(fd,&st)==0&&S_ISREG(st.st_mode)&&
    st.st_uid==geteuid()&&(st.st_mode&0777)==0400&&st.st_nlink==1&&st.st_size==off_t(packBytes));
  return {st.st_dev,st.st_ino,st.st_size,st.st_uid,st.st_mode,st.st_nlink,st.st_mtim,st.st_ctim};
 }
 bool operator==(const FileIdentity& b)const{
  return dev==b.dev&&ino==b.ino&&size==b.size&&uid==b.uid&&mode==b.mode&&links==b.links&&
   mtime.tv_sec==b.mtime.tv_sec&&mtime.tv_nsec==b.mtime.tv_nsec&&ctime.tv_sec==b.ctime.tv_sec&&ctime.tv_nsec==b.ctime.tv_nsec;
 }
};
// Private cache owns all publication: chmod0400 before verification,
// atomically rename the directory, never reopen accepted files for writing.
// MAP_PRIVATE + mode0400 is not a same-UID hostile-writer integrity barrier;
// a stronger threat model needs fs-verity/sealed content independently.
class Mapping final{
 int fd_=-1;const uint8_t* data_=nullptr;FileIdentity identity_{};
public:
 explicit Mapping(int original){
  // The caller retains its descriptor; ownership of this duplicate is
  // released on every failure. No user path, writable mmap or file copy.
  fd_=fcntl(original,F_DUPFD_CLOEXEC,0);cpack::check(fd_>=0);
  try{
   identity_=FileIdentity::read(fd_);
   void* p=mmap(nullptr,packBytes,PROT_READ,MAP_PRIVATE,fd_,0);
   cpack::check(p!=MAP_FAILED);data_=static_cast<const uint8_t*>(p);
  }catch(...){close(fd_);fd_=-1;throw;}
 }
 ~Mapping(){if(data_)munmap(const_cast<uint8_t*>(data_),packBytes);if(fd_>=0)close(fd_);}
 Mapping(const Mapping&)=delete;Mapping& operator=(const Mapping&)=delete;
 const uint8_t* data()const{return data_;}
 const FileIdentity& identity()const{return identity_;}
 bool unchanged()const{return FileIdentity::read(fd_)==identity_;}
};
class Model final{
 Mapping mapping_;
 cscore::View view_;
 cquery::Network network_;
 template<class Verify> static cscore::View checked(Mapping& map,Verify&& verify){
  // Hash the very same mapped bytes used by parser and Network. The
  // platform verifier uses existing SHA-256, not a second model buffer.
  cpack::check(map.unchanged()&&verify(map.data(),packBytes,packSha)&&map.unchanged());
  return cpack::parseSelected(map.data(),packBytes);
 }
public:
 template<class Verify> Model(int fd,Verify&& verify):mapping_(fd),view_(checked(mapping_,verify)),network_(view_){
  cpack::check(mapping_.unchanged());
 }
 Model(const Model&)=delete;Model& operator=(const Model&)=delete;
 const FileIdentity& identity()const{return mapping_.identity();}
 bool unchanged()const{return mapping_.unchanged();}
 const cscore::View& view()const{return view_;}
 const cquery::Network& network()const{return network_;}
};
// Existing process shares immutable weights/mapping among stock/personal
// handles. Distinct inode of this same released identity cannot silently
// replace a live owner or create a second Network. Explicit owner retirement
// must happen first; same private published inode is never modified in place.
class Cache final{
 std::mutex lock_;std::weak_ptr<const Model> current_;
public:
 template<class Verify> std::shared_ptr<const Model> open(int fd,Verify&& verify){
  std::lock_guard<std::mutex> lock(lock_);
  auto identity=FileIdentity::read(fd);
  if(auto existing=current_.lock()){
   cpack::check(existing->identity()==identity&&existing->unchanged());return existing;
  }
  auto fresh=std::make_shared<const Model>(fd,std::forward<Verify>(verify));
  cpack::check(fresh->identity()==identity);current_=fresh;return fresh;
 }
};
inline Cache& cache(){static Cache value;return value;}
enum class Mode:uint8_t{Prefix,Correction,Gesture,Context};
enum class State:uint8_t{Complete,Unsupported,Cancelled};
struct Result{
 uint64_t ticket=0;State state=State::Cancelled;
 std::array<cscore::Hit,3> hits{};
};
// One existing input worker, no new worker or polling. Queue/generation
// owner issues monotonically increasing nonzero tickets and retires them
// on model/editor replacement. No V1 calibration, learned-vector mixing,
// auto correction or training API on this frozen raw-score model.
class Query final{
 std::shared_ptr<const Model> model_;
 cquery::Scratch scratch_{};
 std::atomic<uint64_t> active_{0};
 uint64_t last_=0; // begin/rank/close on single existing worker
 bool current(uint64_t t)const{return t&&active_.load(std::memory_order_acquire)==t;}
 Result settle(uint64_t t,State state,std::array<cscore::Hit,3> hits={}){
  uint64_t wanted=t;
  if(!active_.compare_exchange_strong(wanted,0,std::memory_order_acq_rel))return {t,State::Cancelled,{}};
  return {t,state,hits};
 }
public:
 explicit Query(std::shared_ptr<const Model> model):model_(std::move(model)){cpack::check(bool(model_));}
 Query(const Query&)=delete;Query& operator=(const Query&)=delete;
 bool begin(uint64_t ticket){
  if(!ticket||ticket<=last_||active_.load(std::memory_order_acquire))return false;
  last_=ticket;active_.store(ticket,std::memory_order_release);return true;
 }
 void cancel(uint64_t ticket){if(ticket)active_.compare_exchange_strong(ticket,0,std::memory_order_acq_rel);}
 const Model& model()const{return *model_;}
 std::string_view word(uint32_t id,Mode mode)const{
  const auto& v=model_->view();
  if(mode==Mode::Context){cpack::check(id>=2&&id<12288);id=cpack::u32(v.ctx+4*(id-2));}
  return v.word(id);
 }
 Result rank(uint64_t ticket,Mode mode,std::string_view prefix,const std::array<std::string_view,3>& history,
             const cquery::Trace* trace){
  if(!current(ticket))return {ticket,State::Cancelled,{}};
  const auto& v=model_->view();const auto& n=model_->network();cquery::Vec q{};
  bool ok=false;
  if((mode==Mode::Prefix||mode==Mode::Correction)&&!trace)
   ok=n.word(prefix,mode==Mode::Prefix?cquery::Head::Prefix:cquery::Head::Correction,scratch_,q);
  else if(mode==Mode::Gesture&&trace&&prefix.empty())ok=n.gestureTimeLanes(*trace,scratch_,q,cgesture::TimeLanes{});
  else if(mode==Mode::Context&&prefix.empty()&&!trace){
   std::array<cquery::ContextInput,3> h{};
   for(size_t i=0;i<3;++i){
    auto word=history[i];uint32_t id=word.empty()?0:1;
    if(!word.empty()&&cpack::valid(word)){auto w=v.find(word);if(w<v.n)id=v.contextId(w);}
    h[i]=n.contextInput(v,id);
   }ok=n.context(h,scratch_,q);
  }
  if(!ok)return settle(ticket,State::Unsupported);
  const bool ctx=mode==Mode::Context;const auto scale=ctx?n.contextScale():n.retrievalScale();
  cscore::Top<3> top;
  for(uint32_t i=0;i<cscore::count(ctx);++i){
   // Check at a fixed row-block boundary, not per float/input event.
   if((i&255u)==0&&!current(ticket))return {ticket,State::Cancelled,{}};
   const float value=cscore::score(v,n,q,i,ctx,scale);
   if(!std::isfinite(value))return settle(ticket,State::Unsupported);
   top.push({cscore::rankId(i,ctx),value});
  }
  return settle(ticket,State::Complete,top.hits);
 }
};
}
