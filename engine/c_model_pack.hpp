#pragma once
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <limits>
#include <stdexcept>
#include <string_view>

namespace kb::cpack {
struct SelectedC {static constexpr uint32_t words=173374,context=12288,dim=64,network=6850560;};
inline uint32_t u32(const uint8_t* p){return uint32_t(p[0])|(uint32_t(p[1])<<8)|(uint32_t(p[2])<<16)|(uint32_t(p[3])<<24);}
inline float f32(const uint8_t* p){static_assert(sizeof(float)==4&&std::numeric_limits<float>::is_iec559);uint32_t x=u32(p);float v;std::memcpy(&v,&x,4);return v;}
inline void check(bool good){if(!good)throw std::runtime_error("Invalid selected C model pack");}
inline bool valid(std::string_view w){
 if(w.empty()||w.size()>64||w.front()=='\''||w.back()=='\'')return false;
 char last=0;for(char c:w){if(!(c>='a'&&c<='z')&&!(c=='\''&&last!='\''))return false;last=c;}return true;
}
// Borrowed immutable bytes; caller owns verified catalog file for full lifetime.
// No float expansion of the large bank, no string duplication, no hash table.
template<class Spec=SelectedC> struct View {
 static constexpr uint32_t n=Spec::words,k=Spec::context-2,dim=Spec::dim;
 static constexpr size_t header=68;
 const uint8_t *offsets{},*lex{},*sort{},*prior{},*bank{},*ctx{},*rev{},*network{},*checkpoint{};
 std::string_view word(uint32_t id)const{check(id<n);auto a=u32(offsets+4*id),b=u32(offsets+4*(id+1));return {reinterpret_cast<const char*>(lex+a),b-a};}
 uint32_t find(std::string_view w)const{
  uint32_t a=0,b=n;
  while(a<b){auto m=a+(b-a)/2;auto id=u32(sort+4*m);if(word(id)<w)a=m+1;else b=m;}
  if(a==n)return n;
  auto id=u32(sort+4*a);return word(id)==w?id:n;
 }
 uint32_t contextId(uint32_t id)const{
  uint32_t a=0,b=k;
  while(a<b){auto m=a+(b-a)/2;auto pos=u32(rev+4*m);if(u32(ctx+4*pos)<id)a=m+1;else b=m;}
  if(a==k)return 1;
  auto pos=u32(rev+4*a);return u32(ctx+4*pos)==id?pos+2:1;
 }
 int signedKey(uint32_t id,uint32_t j)const{check(id<n&&j<dim);auto v=bank[size_t(id)*dim+j];return v<128?int(v):int(v)-256;}
 float wordPrior(uint32_t id)const{check(id<n);return f32(prior+4*id);}
 static View parse(const uint8_t* bytes,size_t size){
  check(bytes&&size>=header&&size<32u*1024u*1024u);
  check(std::memcmp(bytes,"MYKBC001",8)==0&&u32(bytes+8)==2&&u32(bytes+12)==n&&u32(bytes+16)==Spec::context&&u32(bytes+20)==dim);
  auto length=u32(bytes+24);check(length>=n&&uint64_t(length)<=uint64_t(n)*64&&u32(bytes+28)==Spec::network&&u32(bytes+32)==size);
  size_t pos=header;auto take=[&](size_t count){check(count<=size-pos);auto p=bytes+pos;pos+=count;return p;};
  View v;v.checkpoint=bytes+36;v.offsets=take(size_t(n+1)*4);v.lex=take(length);auto pad=take((4-length%4)%4);
  for(uint32_t i=0;i<(4-length%4)%4;++i)check(pad[i]==0);
  v.sort=take(size_t(n)*4);v.prior=take(size_t(n)*4);v.bank=take(size_t(n)*dim);v.ctx=take(size_t(k)*4);v.rev=take(size_t(k)*4);v.network=take(Spec::network);check(pos==size);
  check(u32(v.offsets)==0&&u32(v.offsets+size_t(n)*4)==length);
  for(uint32_t i=0;i<n;++i){auto a=u32(v.offsets+4*i),b=u32(v.offsets+4*(i+1));check(a<b&&b<=length&&valid(v.word(i)));check(std::isfinite(v.wordPrior(i)));}
  // Strict ascending spelling proves sorted permutation is unique and complete.
  std::string_view prev;for(uint32_t i=0;i<n;++i){auto id=u32(v.sort+4*i);check(id<n);auto w=v.word(id);check(i==0||prev<w);prev=w;}
  for(size_t i=0;i<size_t(n)*dim;++i)check(v.bank[i]!=128); // int8 quantizer never emits -128
  for(uint32_t i=0;i<k;++i)check(u32(v.ctx+4*i)<n);
  uint32_t last=0;for(uint32_t i=0;i<k;++i){auto j=u32(v.rev+4*i);check(j<k);auto id=u32(v.ctx+4*j);check(i==0||last<id);last=id;}
  for(size_t i=0;i<Spec::network;i+=4)check(std::isfinite(f32(v.network+i)));
  return v;
 }
};
static_assert(SelectedC::network==1712640*4&&SelectedC::words*SelectedC::dim==11095936);
inline View<SelectedC> parseSelected(const uint8_t* bytes,size_t size){
 auto v=View<SelectedC>::parse(bytes,size);
 constexpr std::array<uint8_t,32> selected={0x6f,0x87,0x47,0xd7,0x6b,0x97,0x80,0x44,0x1d,0xd5,0xd9,0xdb,0xe5,0xd3,0x84,0x24,0x45,0x80,0xae,0xa1,0xf4,0xcb,0x52,0x12,0x29,0xfc,0x9a,0xca,0x15,0xc9,0xf9,0xe7};
 check(std::equal(selected.begin(),selected.end(),v.checkpoint));return v;
}
}
