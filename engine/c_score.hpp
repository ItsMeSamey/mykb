#pragma once
#include "c_query.hpp"
#include <array>
#include <limits>
namespace kb::cscore {
using View=cpack::View<cpack::SelectedC>;
struct Hit{uint32_t id=UINT32_MAX;float score=-std::numeric_limits<float>::infinity();};
inline bool better(Hit a,Hit b){return a.score>b.score||(a.score==b.score&&a.id<b.id);}
template<size_t K> struct Top{
 std::array<Hit,K> hits{};
 void push(Hit h){if(!better(h,hits.back()))return;size_t i=K-1;while(i&&better(h,hits[i-1])){hits[i]=hits[i-1];--i;}hits[i]=h;}
};
inline float dot(const View& v,uint32_t id,const cquery::Vec& q){
 float sum=0;const auto* row=v.bank+size_t(id)*64;
 for(size_t j=0;j<64;++j){const int code=row[j]<128?int(row[j]):int(row[j])-256;const float key=float(code)/127.0f;sum+=q[j]*key;}
 return sum;
}
inline uint32_t count(bool context){return context?12286:View::n;}
inline uint32_t rankId(uint32_t i,bool context){return context?i+2:i;}
inline float score(const View& v,const cquery::Network& n,const cquery::Vec& q,uint32_t i,bool context,float scale){
 const auto id=rankId(i,context);
 const auto bankId=context?cpack::u32(v.ctx+4*i):id;
 return scale*dot(v,bankId,q)+(context?n.contextBias(id):v.wordPrior(id));
}
template<size_t K> Top<K> retrieve(const View& v,const cquery::Network& n,const cquery::Vec& q,bool context){
 Top<K> result;const float scale=context?n.contextScale():n.retrievalScale();
 for(uint32_t i=0;i<count(context);++i)result.push({rankId(i,context),score(v,n,q,i,context,scale)});
 return result;
}
}
