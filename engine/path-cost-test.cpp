// V1 path geometry equivalence; uses only synthetic traces, no model files.
#include "net.hpp"
#include <cassert>
#include <cstdint>
#include <cstring>
#include <iostream>
using kb::Trace;
using kb::pathCost;
using std::string;
static float pathCostOracle(const Trace &t,const string &word){
    static constexpr char keys[]="qwertyuiopasdfghjklzxcvbnm";
    float row[33],x=0,y=0,ends=0;
    std::fill_n(row,33,1e6f);
    row[0]=0;
    int steps=0;
    for(char c:word){
        auto key=std::strchr(keys,c);
        if(!key || !c)return 12;
        int k=key-keys;
        float u=k<10?k:k<19?k-9.5f:k-17.5f,v=k<10?0:k<19?1:2;
        auto cost=[&](int i,float a,float b){
            float dx=t[i]-a,dy=t[i+32]-b;
            return dx*dx+dy*dy;
        };
        if(!steps){x=u;y=v;ends=cost(0,x,y);}
        else if(x==u && y==v)continue;
        int n=std::max(1,int(std::ceil(std::max(std::abs(u-x),std::abs(v-y))*2)));
        steps+=n;
        for(int j=1;j<=n;j++){
            float a=x+(u-x)*j/n,b=y+(v-y)*j/n;
            float diagonal=row[0];row[0]=1e6f;
            for(int i=1;i<=32;i++){
                float old=row[i];
                row[i]=cost(i-1,a,b)+std::min({old,diagonal,row[i-1]});
                diagonal=old;
            }
        }
        x=u;y=v;
    }
    return 32*row[32]/(32+steps)+1.4f*(ends+((t[31]-x)*(t[31]-x)+(t[63]-y)*(t[63]-y)));
}

static uint32_t bits(float x){uint32_t v; std::memcpy(&v,&x,sizeof v); return v;}
static constexpr char keys[]="qwertyuiopasdfghjklzxcvbnm";
static uint32_t rand32(uint32_t &x){x^=x<<13;x^=x>>17;x^=x<<5;return x;}
static float randomUnit(uint32_t &x){return (rand32(x)%65536)/65536.f;}
static int pick(uint32_t &x,int n){return rand32(x)%n;}
struct Case{Trace trace;std::array<string,32> words;std::array<float,32> score,prior;};
static std::array<float,2> position(char c){
 const int k=std::strchr(keys,c)-keys;
 return {k<10?float(k):k<19?k-9.5f:k-17.5f,k<10?0.f:k<19?1.f:2.f};
}
static Case make(uint32_t seed,int length,int kind){
 Case c{}; string target;
 for(int i=0;i<length;i++)target+=keys[pick(seed,26)];
 if(kind==2&&length>3)target[2]=target[1];
 for(int i=0;i<32;i++){
  float f=(length-1)*i/31.f; int a=f,b=std::min(a+1,length-1);
  auto x=position(target[a]),y=position(target[b]);
  float noise=kind==0?.15f:kind==1?.7f:.25f;
  c.trace[i]=x[0]+(y[0]-x[0])*(f-a)+(randomUnit(seed)-.5f)*noise;
  c.trace[i+32]=x[1]+(y[1]-x[1])*(f-a)+(randomUnit(seed)-.5f)*noise;
 }
 c.trace[64]=randomUnit(seed);
 for(int i=0;i<32;i++){
  auto &w=c.words[i];w=target;
  if(i){
   for(int q=0;q<1+kind;q++){int at=pick(seed,length);w[at]=keys[pick(seed,26)];}
   if(kind==1&&i%5==0)w+=keys[pick(seed,26)];
   if(kind==2&&i%7==0&&length>2)w.erase(pick(seed,length),1);
  }
  c.score[i]=100.f-i*.125f; c.prior[i]=.5f*randomUnit(seed);
 }
 return c;
}
static void compare(const Case& c){
 std::array<size_t,32> a{},b{};std::array<float,32> ax{},bx{};
 for(size_t i=0;i<32;i++){
  float x=pathCostOracle(c.trace,c.words[i]),y=pathCost(c.trace,c.words[i]);assert(bits(x)==bits(y));
  ax[i]=c.score[i]-c.prior[i]*x;bx[i]=c.score[i]-c.prior[i]*y;assert(bits(ax[i])==bits(bx[i]));
  a[i]=b[i]=i;
 }
 auto cmp=[](const auto &v){return [&v](size_t i,size_t j){return v[i]>v[j]||(v[i]==v[j]&&i<j);};};
 std::sort(a.begin(),a.end(),cmp(ax));std::sort(b.begin(),b.end(),cmp(bx));assert(a==b);
}
int main(){
 size_t comparisons=0;
 for(int k=0;k<3;k++)for(int n=1;n<=28;n++)for(int rep=0;rep<6;rep++){
   auto c=make(0x9ab3271u+uint32_t(101*n+17*k+8191*rep),n,k);
   compare(c);comparisons+=32;
 }
 auto c=make(12345,9,0);
 std::array<string,9> invalid={"", "'", "'abc", "a'b", "abc'", "a  b", "AB", "a1", string("ab\0c",4)};
 for(auto &w:invalid){assert(bits(pathCostOracle(c.trace,w))==bits(pathCost(c.trace,w)));comparisons++;}
 // finite extreme coordinates and exact wrong geometry/control.
 for(float scale:{0.f,1e-5f,1.f,1024.f}){auto scaled=c;for(int i=0;i<64;i++)scaled.trace[i]*=scale;compare(scaled);comparisons+=32;}
 std::cout<<"CORRECTNESS "<<comparisons<<" exact raw cost bits, adjusted score bits, and 32-order ties\n";
 return 0;
}
