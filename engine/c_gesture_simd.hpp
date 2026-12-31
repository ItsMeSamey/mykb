#pragma once
#include "c_query.hpp"
#if (defined(__x86_64__) || defined(__i386__)) && (defined(__GNUC__) || defined(__clang__))
#include <immintrin.h>
#define MYKB_C_X86_TIME_SIMD 1
#endif
#if defined(__aarch64__) || defined(__ARM_NEON)
#include <arm_neon.h>
#define MYKB_C_NEON_TIME_SIMD 1
#endif

namespace kb::cgesture {
// Scope: selected C temporal stem/residual only. No product wiring, no changes
// to scalar oracle, quantization, score, or model. Channel-major activations
// [channel][32] in the same two worker scratch arrays. Weight memory remains
// original exported [out][in][kernel]; no repack, no third tensor, no heap.
// Vector lanes represent independent time positions, NOT reduction terms.
// Thus each lane adds terms in exact scalar i,k order, skips padding at edges,
// and requires -ffp-contract=off plus no fast-math in both paired builds.
enum class Kernel { Scalar, Automatic };
inline const char* availableKernel(){
#if MYKB_C_X86_TIME_SIMD
 static const bool avx2=__builtin_cpu_supports("avx2");
 if(avx2)return "avx2-time-lanes";
#endif
#if MYKB_C_NEON_TIME_SIMD
 return "neon-time-lanes";
#endif
 return "scalar-channel-major";
}

template<int In,int Out,int K>
inline float scalarPosition(const cquery::Conv& t,const float* x,int o,int j){
 constexpr int Pad=K/2;
 float sum=t.b[o];const float* w=t.w+size_t(o)*In*K;
 for(int i=0;i<In;++i)for(int k=0;k<K;++k){int at=j+k-Pad;if(at>=0&&at<32)sum+=w[i*K+k]*x[i*32+at];}
 return sum;
}
template<int In,int Out,int K>
inline void scalar32(const cquery::Conv& t,const float* x,float* y){
 for(int o=0;o<Out;++o)for(int j=0;j<32;++j)y[o*32+j]=scalarPosition<In,Out,K>(t,x,o,j);
}

#if MYKB_C_X86_TIME_SIMD
// Explicitly prohibit FMA in this target clone; scalar baseline still must be
// built with -ffp-contract=off so bit parity is a well-defined test.
template<int In,int Out,int K>
__attribute__((target("avx2,no-fma"))) inline void avx32(const cquery::Conv& t,const float* x,float* y){
 constexpr int Pad=K/2,Lanes=8,Blocks=(32-2*Pad)/Lanes,Stop=Pad+Blocks*Lanes;
 static_assert(Blocks>0);
 for(int o=0;o<Out;++o){
  __m256 acc[Blocks];for(int b=0;b<Blocks;++b)acc[b]=_mm256_set1_ps(t.b[o]);
  const float* w=t.w+size_t(o)*In*K;
  // All full interior time blocks share each loaded/broadcast weight.
  for(int i=0;i<In;++i)for(int k=0;k<K;++k){
   const __m256 coeff=_mm256_set1_ps(w[i*K+k]);const float* src=x+i*32+k;
   for(int b=0;b<Blocks;++b)acc[b]=_mm256_add_ps(acc[b],_mm256_mul_ps(coeff,_mm256_loadu_ps(src+b*Lanes)));
  }
  for(int b=0;b<Blocks;++b)_mm256_storeu_ps(y+o*32+Pad+b*Lanes,acc[b]);
  for(int j=0;j<Pad;++j)y[o*32+j]=scalarPosition<In,Out,K>(t,x,o,j);
  for(int j=Stop;j<32;++j)y[o*32+j]=scalarPosition<In,Out,K>(t,x,o,j);
 }
}
#endif
#if MYKB_C_NEON_TIME_SIMD
template<int In,int Out,int K>
inline void neon32(const cquery::Conv& t,const float* x,float* y){
 constexpr int Pad=K/2,Lanes=4,Blocks=(32-2*Pad)/Lanes,Stop=Pad+Blocks*Lanes;
 static_assert(Blocks>0);
 for(int o=0;o<Out;++o){
  float32x4_t acc[Blocks];for(int b=0;b<Blocks;++b)acc[b]=vdupq_n_f32(t.b[o]);
  const float* w=t.w+size_t(o)*In*K;
  for(int i=0;i<In;++i)for(int k=0;k<K;++k){
   const float32x4_t coeff=vdupq_n_f32(w[i*K+k]);const float* src=x+i*32+k;
   for(int b=0;b<Blocks;++b)acc[b]=vaddq_f32(acc[b],vmulq_f32(coeff,vld1q_f32(src+b*Lanes)));
  }
  for(int b=0;b<Blocks;++b)vst1q_f32(y+o*32+Pad+b*Lanes,acc[b]);
  for(int j=0;j<Pad;++j)y[o*32+j]=scalarPosition<In,Out,K>(t,x,o,j);
  for(int j=Stop;j<32;++j)y[o*32+j]=scalarPosition<In,Out,K>(t,x,o,j);
 }
}
#endif

template<int In,int Out,int K>
inline void conv32(const cquery::Conv& t,const float* x,float* y,Kernel choice=Kernel::Automatic){
 static_assert((In==6&&Out==256&&K==5)||(In==256&&Out==256&&K==3));
 cpack::check(t.input==In&&t.output==Out&&t.kernel==K&&x&&y&&t.w&&t.b&&x!=y);
 if(choice==Kernel::Automatic){
#if MYKB_C_X86_TIME_SIMD
  static const bool avx2=__builtin_cpu_supports("avx2");if(avx2){avx32<In,Out,K>(t,x,y);return;}
#endif
#if MYKB_C_NEON_TIME_SIMD
  neon32<In,Out,K>(t,x,y);return;
#endif
 }
 scalar32<In,Out,K>(t,x,y);
}
// Same accumulation order as scalar time-major pool. Caller invokes after
// exact residual addition/ReLU (scalar std::max to keep signed-zero behavior).
inline void pool32(const float* x,float suffix,float* y){
 for(int c=0;c<256;++c){auto row=x+c*32;float sum=0,largest=row[0];for(int t=0;t<32;++t){sum+=row[t];largest=std::max(largest,row[t]);}
  y[c]=sum/32.0f;y[256+c]=largest;y[512+c]=row[0];y[768+c]=row[31];
 }
 y[1024]=suffix;
}
}
