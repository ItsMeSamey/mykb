#pragma once
#include "c_model_pack.hpp"
#include <array>
#include <cmath>
#include <vector>

namespace kb::cquery {
using Vec=std::array<float,64>;
using Trace=std::array<float,65>;
enum class Head : uint8_t { Key, Prefix, Correction };
struct ContextInput {
 enum class Kind:uint8_t { Start,Unknown,Known } kind=Kind::Unknown;
 std::array<int8_t,64> known{};
};
// Once per worker; do not share concurrently, allocate in a per-event callback,
// or keep three copies for separate heads. All query activations borrow this.
struct Scratch {
 std::array<float,8192> a{},b{};
 std::array<float,1025> pool{};
 std::array<float,384> hidden{};
};
struct Affine {const float* w{};const float* b{};int input{},output{};};
struct Conv {const float* w{};const float* b{};int input{},output{},kernel{};};
struct LexBlock {Conv depth,point;};
inline float relu(float v){return std::max(0.0f,v);}
inline void linear(const Affine& t,const float* x,float* y,bool activate=false){
 for(int o=0;o<t.output;++o){float s=t.b[o];auto w=t.w+size_t(o)*t.input;
  for(int i=0;i<t.input;++i)s+=w[i]*x[i];
  y[o]=activate?relu(s):s;
 }
}
inline bool normalize(Vec& v){float sq=0;for(float x:v){if(!std::isfinite(x))return false;sq+=x*x;}
 if(!std::isfinite(sq))return false;
 const float n=std::max(1e-12f,std::sqrt(sq));for(float& x:v)x/=n;return true;}
// Cross-correlation, not reversed convolution. N=1, time-major scratch.
inline void conv(const Conv& t,const float* x,float* y,int length,bool depthwise=false){
 const int pad=t.kernel/2;
 for(int j=0;j<length;++j)for(int o=0;o<t.output;++o){
  float s=t.b[o];
  if(depthwise){auto w=t.w+size_t(o)*t.kernel;
   for(int c=0;c<t.kernel;++c){int at=j+c-pad;if(at>=0&&at<length)s+=w[c]*x[size_t(at)*t.input+o];}
  }else{auto w=t.w+size_t(o)*t.input*t.kernel;
   for(int i=0;i<t.input;++i)for(int c=0;c<t.kernel;++c){int at=j+c-pad;if(at>=0&&at<length)s+=w[size_t(i)*t.kernel+c]*x[size_t(at)*t.input+i];}
  }
  y[size_t(j)*t.output+o]=s;
 }
}
inline void pool(const float* x,int length,int ch,float suffix,float* y){
 for(int c=0;c<ch;++c){float sum=0,max=x[c];for(int t=0;t<length;++t){float z=x[size_t(t)*ch+c];sum+=z;max=std::max(max,z);}
  y[c]=sum/float(length);y[ch+c]=max;y[2*ch+c]=x[c];y[3*ch+c]=x[size_t(length-1)*ch+c];
 }
 y[4*ch]=suffix;
}
class Network {
 // One selected 6.53 MiB network copy, now native float objects. Bank remains
 // borrowed signed bytes in CPack. Do not bind float pointers directly to raw
 // mapped bytes (alignment, lifetime/aliasing, endian). No per-query allocation.
 std::vector<float> weights;
 const float *bias{},*retrieval_log_scale{},*context_log_scale{},*chars{},*start{},*end{},*special{};
 std::array<LexBlock,3> lex{};
 Affine latent{},key{},prefix{},correction{},gesture_hidden{},gesture_out{},context_project{},context_hidden{},context_out{};
 Conv stem{};std::array<Conv,5> temporal{};
 struct Cursor {
  const std::vector<float>& data;size_t i=0;
  const float* take(size_t n){cpack::check(n<=data.size()-i);auto p=data.data()+i;i+=n;return p;}
  Affine affine(int input,int output){return {take(size_t(input)*output),take(output),input,output};}
  Conv conv(int input,int output,int k,bool depthwise=false){return {take(size_t(output)*(depthwise?1:input)*k),take(output),input,output,k};}
 };
 public:
 explicit Network(const uint8_t* bytes,size_t size){
  cpack::check(bytes&&size==cpack::SelectedC::network);weights.resize(size/4);
  for(size_t i=0;i<weights.size();++i){weights[i]=cpack::f32(bytes+4*i);cpack::check(std::isfinite(weights[i]));}
  Cursor c{weights};bias=c.take(12286);retrieval_log_scale=c.take(1);context_log_scale=c.take(1);
  chars=c.take(28*64);start=c.take(64*16);end=c.take(64*16);
  int in=96;for(auto& l:lex){l.depth=c.conv(in,in,3,true);l.point=c.conv(in,128,1);in=128;}
  latent=c.affine(513,192);key=c.affine(192,64);prefix=c.affine(192,64);correction=c.affine(192,64);
  stem=c.conv(6,256,5);for(auto& l:temporal)l=c.conv(256,256,3);
  gesture_hidden=c.affine(1025,384);gesture_out=c.affine(384,64);
  context_project=c.affine(64,64);special=c.take(2*64);context_hidden=c.affine(192,384);context_out=c.affine(384,64);
  cpack::check(c.i==weights.size());
 }
 explicit Network(const cpack::View<cpack::SelectedC>& v):Network(v.network,cpack::SelectedC::network){}
 Network(const Network&)=delete;Network& operator=(const Network&)=delete;Network(Network&&)=delete;Network& operator=(Network&&)=delete;
 float retrievalScale()const{return std::exp(std::clamp(*retrieval_log_scale,0.0f,std::log(100.0f)));}
 float contextScale()const{return std::exp(std::clamp(*context_log_scale,0.0f,std::log(100.0f)));}
 float contextBias(uint32_t id)const{cpack::check(id>=2&&id<12288);return bias[id-2];}
 // Returns false for unsupported input; caller preserves literal and uses
 // independent V1/fallback policy, never silently truncates or drops Unicode.
 bool word(std::string_view w,Head mode,Scratch& s,Vec& out)const{
  // The original input is capped before prefix normalization. One terminal
  // apostrophe is a valid unfinished word; two remain invalid, never stripped
  // into a different accepted spelling. Preserve literal/fallback for invalid.
  if(w.size()>64)return false;
  if(mode==Head::Prefix&&!w.empty()&&w.back()=='\'')w.remove_suffix(1);
  if(!cpack::valid(w))return false;
  int n=int(w.size());for(int i=0;i<n;++i){int token=w[i]=='\''?27:w[i]-'a'+1;auto dest=s.a.data()+size_t(i)*96;
   std::copy_n(chars+token*64,64,dest);std::copy_n(start+i*16,16,dest+64);std::copy_n(end+(n-1-i)*16,16,dest+80);
  }
  for(const auto& l:lex){conv(l.depth,s.a.data(),s.b.data(),n,true);conv(l.point,s.b.data(),s.a.data(),n);
   for(int i=0;i<n*128;++i)s.a[i]=relu(s.a[i]);
  }
  // Unpadded n samples exactly implement masks before/between conv blocks.
  pool(s.a.data(),n,128,float(n)/64.0f,s.pool.data());linear(latent,s.pool.data(),s.hidden.data(),true);
  const auto& head=mode==Head::Key?key:mode==Head::Prefix?prefix:correction;
  linear(head,s.hidden.data(),out.data());return normalize(out);
 }
 bool gesture(const Trace& trace,Scratch& s,Vec& out)const{
  for(float x:trace)if(!std::isfinite(x))return false;
  if(trace[64]<0)return false;
  float duration=std::log1p(trace[64]);float prevx=0,prevy=0;
  for(int i=0;i<32;++i){float x=trace[i]/5.0f-0.9f,y=trace[32+i]-1.0f;auto row=s.a.data()+i*6;
   row[0]=x;row[1]=y;row[2]=i?x-prevx:0;row[3]=i?y-prevy:0;row[4]=float(i)/31.0f;row[5]=duration;prevx=x;prevy=y;
  }
  conv(stem,s.a.data(),s.b.data(),32);for(float& v:s.b)v=relu(v);
  float* current=s.b.data();float* next=s.a.data();
  for(const auto& l:temporal){conv(l,current,next,32);for(int i=0;i<8192;++i)next[i]=relu(current[i]+next[i]);std::swap(current,next);}
  pool(current,32,256,duration,s.pool.data());linear(gesture_hidden,s.pool.data(),s.hidden.data(),true);
  linear(gesture_out,s.hidden.data(),out.data());return normalize(out);
 }
 // Explicit opt-in counterpart; original scalar path remains immutable.
 // Policy only changes the temporal activation layout, never the model.
 template<class TimeLanes>
 bool gestureTimeLanes(const Trace& trace,Scratch& s,Vec& out,const TimeLanes& lanes)const{
  for(float x:trace)if(!std::isfinite(x))return false;
  if(trace[64]<0)return false;
  float duration=std::log1p(trace[64]);float prevx=0,prevy=0;
  for(int i=0;i<32;++i){float x=trace[i]/5.0f-0.9f,y=trace[32+i]-1.0f;auto row=s.a.data()+i;
   row[0*32]=x;row[1*32]=y;row[2*32]=i?x-prevx:0;row[3*32]=i?y-prevy:0;
   row[4*32]=float(i)/31.0f;row[5*32]=duration;prevx=x;prevy=y;
  }
  lanes.stem(stem,s.a.data(),s.b.data());for(float& v:s.b)v=relu(v);
  float* current=s.b.data();float* next=s.a.data();
  for(const auto& l:temporal){lanes.residual(l,current,next);for(int i=0;i<8192;++i)next[i]=relu(current[i]+next[i]);std::swap(current,next);}
  lanes.pool(current,duration,s.pool.data());linear(gesture_hidden,s.pool.data(),s.hidden.data(),true);
  linear(gesture_out,s.hidden.data(),out.data());return normalize(out);
 }
 bool context(const std::array<ContextInput,3>& history,Scratch& s,Vec& out)const{
  for(int slot=0;slot<3;++slot){const auto& in=history[slot];auto dest=s.pool.data()+slot*64;
   if(in.kind==ContextInput::Kind::Known){for(int j=0;j<64;++j)s.a[j]=float(in.known[j])/127.0f;linear(context_project,s.a.data(),dest);}
   else{auto index=in.kind==ContextInput::Kind::Start?0:1;std::copy_n(special+index*64,64,dest);}
  }
  linear(context_hidden,s.pool.data(),s.hidden.data(),true);linear(context_out,s.hidden.data(),out.data());return normalize(out);
 }
 ContextInput contextInput(const cpack::View<cpack::SelectedC>& v,uint32_t id)const{
  ContextInput in;
  if(id<2){in.kind=id==0?ContextInput::Kind::Start:ContextInput::Kind::Unknown;return in;}
  cpack::check(id<12288);in.kind=ContextInput::Kind::Known;auto bankId=cpack::u32(v.ctx+4*(id-2));
  for(int j=0;j<64;++j)in.known[j]=static_cast<int8_t>(v.signedKey(bankId,j));return in;
 }
};
}
