#pragma once
#include "batch.hpp"
#include <array>
#include <algorithm>
#include <cmath>
#include <cstring>
#include <memory>
#include <sstream>
#include <stdexcept>
#include <string>
#include <unordered_map>
#include <vector>

namespace kb {
using std::string;
using std::vector;

using Trace=std::array<float,65>;
using Params=std::array<float,79>;
inline float dot(const float *a,const float *b,int n){
    float v[4]={};int i=0;
    for(;i+4<=n;i+=4)for(int j=0;j<4;j++)v[j]+=a[i+j]*b[i+j];
    float s=(v[0]+v[1])+(v[2]+v[3]);
    for(;i<n;i++)s+=a[i]*b[i];
    return s;
}
struct Reader {
    string data;
    size_t pos=0;
    void take(void *p,size_t n){
        if(n>data.size()-pos)throw std::runtime_error("Truncated neural weights");
        memcpy(p,data.data()+pos,n);pos+=n;
    }
    vector<float> floats(size_t n){
        if(n>(data.size()-pos)/4)throw std::runtime_error("Invalid neural weight length");
        vector<float> v(n);take(v.data(),4*n);
        if(std::any_of(v.begin(),v.end(),[](float f){return !std::isfinite(f);}))throw std::runtime_error("Nonfinite neural weight");
        return v;
    }
    void complete()const{if(pos!=data.size())throw std::runtime_error("Unexpected neural weights suffix");}
    vector<string> names(){
        unsigned n,len;take(&n,4);take(&len,4);
        if(n==0 || n>1000000 || len>data.size()-pos || n>len)throw std::runtime_error("Invalid vocabulary");
        string s(len,' ');take(s.data(),len);
        std::istringstream in(s);
        vector<string> words(n);
        for(auto &w:words)if(!std::getline(in,w) || w.empty())throw std::runtime_error("Invalid vocabulary entry");
        string extra;if(std::getline(in,extra))throw std::runtime_error("Unexpected vocabulary entry");
        return words;
    }
};
struct Linear {
    vector<float> w,b;
    int in;
    void load(Reader &r,int n,int m){
        in=n;w=r.floats(n*m);b=r.floats(m);
    }
    void run(const float *x,float *out,bool relu=true)const{
        for(size_t i=0;i<b.size();i++){
            float v=b[i]+dot(&w[i*in],x,in);
            out[i]=relu?std::max(0.f,v):v;
        }
    }
};
struct Tower {
    Linear a,b,c,d;
    void load(Reader &r,int n){
        if(n==127){
            a.load(r,127,512);b.load(r,512,384);c.load(r,384,256);d.load(r,256,64);
            return;
        }
        a.load(r,n,256);b.load(r,256,192);c.load(r,192,64);
        if(n!=127){
            auto t=a.w;
            for(int i=0;i<n;i++)for(int j=0;j<256;j++)a.w[i*256+j]=t[j*n+i];
        }
    }
    Vec finish(float *x)const{
        float h[192];Vec y;
        b.run(x,h);c.run(h,y.data(),false);
        float z=1/std::sqrt(std::max(1e-12f,dot(y.data(),y.data(),64)));
        for(auto &v:y)v*=z;
        return y;
    }
    Vec word(const string &s,int mode)const{
        int codes[20],n=0;
        for(unsigned char ch:s){
            if(ch>='a' && ch<='z')codes[n++]=ch-'a';
            else if(ch==39)codes[n++]=26;
            if(n==20)break;
        }
        float x[256];std::copy_n(a.b.data(),256,x);
        auto add=[&](int j){for(int i=0;i<256;i++)x[i]+=a.w[j*256+i];};
        for(int i=0;i<n;i++){
            add(27*i+codes[i]);add(27*(19+n-i)+codes[i]);add(1080+codes[i]);
            if(i)add(1107+27*codes[i-1]+codes[i]);
        }
        if(n)add(1835+n);
        if(mode)add(1855+mode);
        for(float &v:x)v=std::max(0.f,v);
        return finish(x);
    }
    Vec stroke(const Trace &t)const{
        float x[127],h[512],mid[384],out[256];
        for(int i=0;i<32;i++){
            x[i]=t[i]/5-.9f;x[32+i]=t[32+i]-1;
            if(i){x[64+i]=x[i]-x[i-1];x[95+i]=x[32+i]-x[31+i];}
        }
        x[64]=t[64];a.run(x,h);
        b.run(h,mid);c.run(mid,out);
        Vec v;d.run(out,v.data(),false);
        float z=1/std::sqrt(std::max(1e-12f,dot(v.data(),v.data(),64)));
        for(auto &f:v)f*=z;
        return v;
    }
};
struct Bank {
    std::string modelId="batch1-06b71c5e26474955";
    Tower key,letters,swipe;
    vector<float> table,prior,fusion;
    vector<Vec> vectors;
    Linear a,b,out;
    vector<string> words;
    std::unordered_map<string,int> ids,lm;
    vector<int> index,nextWords;
    template<class Read> explicit Bank(Read read){
        Reader r{read("context.bin")};
        auto names=r.names();
        if(names.size()<2)throw std::runtime_error("Missing language tokens");
        for(int i=0;i<int(names.size());i++)if(!lm.emplace(names[i],i).second)throw std::runtime_error("Duplicate language token");
        table=r.floats(names.size()*32);a.load(r,96,192);b.load(r,192,64);out.load(r,64,names.size());r.complete();
        r={read("letters.bin")};key.load(r,1858);letters.load(r,1858);r.complete();
        r={read("trace.bin")};swipe.load(r,127);r.complete();
        r={read("fusion.bin")};fusion=r.floats(16);r.complete();
        r={read("words.bin")};words=r.names();prior=r.floats(words.size());
        vectors.resize(words.size());
        index.reserve(words.size());
        nextWords.reserve(std::min(words.size(),lm.size()));
        for(int i=0;i<int(words.size());i++){
            auto &w=words[i];
            if(!ids.emplace(w,i).second)throw std::runtime_error("Duplicate predictor token");
            auto token=lm.find(w);
            index.push_back(token==lm.end()?-1:token->second);
            // Keep dictionary order for tied scores.
            if(token!=lm.end())nextWords.push_back(i);
            signed char v[64];r.take(v,64);
            for(int j=0;j<64;j++)vectors[i][j]=v[j]/127.f;
        }
        r.complete();
    }
    using Tokens=std::array<int,3>;
    Tokens tokens(const vector<string> &ctx)const{
        Tokens ids{};
        size_t n=std::min(ctx.size(),ids.size());
        for(size_t j=0;j<n;j++){
            auto it=lm.find(ctx[ctx.size()-n+j]);
            ids[ids.size()-n+j]=it==lm.end()?1:it->second;
        }
        return ids;
    }
    void language(const Tokens &ids,vector<float> &p)const{
        float x[96],h[192],z[64];
        for(int j=0;j<3;j++)std::copy_n(&table[ids[j]*32],32,x+j*32);
        a.run(x,h);b.run(h,z,false);for(auto &v:z)v=std::tanh(v);
        p.resize(lm.size());out.run(z,p.data(),false);
        float peak=*std::max_element(p.begin(),p.end()),sum=0;
        for(float f:p)sum+=std::exp(f-peak);
        peak+=std::log(sum);
        for(auto &f:p)f=std::max(-15.f,f-peak);
    }
};
// Align the trace to each shortlisted spelling. A finger can pause on a
// key or cross several keys quickly. Repeated letters need no extra motion.
inline float pathCost(const Trace &t,const string &word){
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
            alignas(32) float distance[32];
            for(int i=0;i<32;i++)distance[i]=cost(i,a,b);
            float diagonal=row[0];row[0]=1e6f;
            for(int i=1;i<=32;i++){
                float old=row[i];
                row[i]=distance[i-1]+std::min({old,diagonal,row[i-1]});
                diagonal=old;
            }
        }
        x=u;y=v;
    }
    return 32*row[32]/(32+steps)+1.4f*(ends+((t[31]-x)*(t[31]-x)+(t[63]-y)*(t[63]-y)));
}
inline float gestureScore(const Vec &q,const Vec &k,const Params &delta,std::array<float,6> &x){
    float score=0;
    for(int j=0;j<6;j++){
        int start=j*64/6;
        x[j]=8*dot(&q[start],&k[start],(j+1)*64/6-start);
        score+=(5+delta[9+j])*x[j];
    }
    return score;
}
struct Hit {
    string word;
    float score=-1e8;
    std::array<float,6> x{};
};
struct Personal {
    Vec key{},motion{},typed{};
    float bias=0;
    // Bounded logistic SGD on a unit hidden vector.
    static void step(Vec &row,const Vec &x,float label,float rate){
        float grad=rate*(label-1/(1+std::exp(-dot(row.data(),x.data(),64))));
        for(int j=0;j<64;j++)row[j]=.995f*row[j]+grad*x[j];
    }
};
struct Engine {
    std::shared_ptr<const Bank> bank;
    std::unordered_map<string,Personal> learned;
    std::unordered_map<string,std::unordered_map<string,float>> context;
    vector<unsigned char> replaced;
    Vec adapter{};
    int examples=0;
    Vec previous(const string &word)const{
        auto i=bank->ids.find(word);
        return i==bank->ids.end()?bank->key.word(word,0):bank->vectors[i->second];
    }
    std::shared_ptr<const Projection> shared;
    bool install(const string &blob){
        auto fresh=std::make_shared<Projection>();
        if(!blob.empty()&&!fresh->decode(blob))return false;
        shared=blob.empty()?nullptr:fresh;
        cache.word.clear();
        return true;
    }
    string evidence(string before,string word,string old,int weight,const Trace *path=nullptr)const{
        if(!bank)return {};
        Vec target=previous(word);
        if(path){
            Vec rejected=previous(old);
            for(int i=0;i<64;i++)target[i]-=rejected[i];
            return sample(Gesture,bank->swipe.stroke(*path),target,3);
        }
        if(!old.empty()){
            if(weight<0)for(auto &v:target)v=-v;
            return sample(Correction,bank->letters.word(old,2),target,std::abs(weight));
        }
        if(!before.empty())return sample(Context,previous(before),target,weight);
        static thread_local size_t position=0;
        auto length=word.size()>1?1+position++%(word.size()-1):word.size();
        return sample(Prefix,bank->letters.word(word.substr(0,length),1),target,weight);
    }
    Personal &ensure(const string &word){
        auto [it,added]=learned.try_emplace(word);
        if(added){
            // A swipe repair can add a spelling without going through learn().
            cache.word.clear();
            auto idx=bank->ids.find(word);
            if(idx!=bank->ids.end()){
                if(replaced.empty())replaced.resize(bank->words.size());
                replaced[idx->second]=1;
                it->second.key=bank->vectors[idx->second];
            }else{
                it->second.key=bank->key.word(word,0);
                vector<float> x,y;
                string rows[]={"qwertyuiop","asdfghjkl","zxcvbnm"};
                for(char c:word)for(int j=0;j<3;j++){
                    auto i=rows[j].find(c);
                    if(i==string::npos)continue;
                    x.push_back(i+(10-rows[j].size())*.5f);y.push_back(j);
                }
                if(x.size()>=2){
                    Trace t{};
                    for(int i=0;i<32;i++){
                        float f=(x.size()-1)*i/31.f;
                        int a=f,b=std::min(a+1,int(x.size()-1));
                        t[i]=x[a]+(x[b]-x[a])*(f-a);
                        t[32+i]=y[a]+(y[b]-y[a])*(f-a);
                    }
                    t[64]=.08f*(x.size()-1);
                    Personal::step(it->second.motion,bank->swipe.stroke(t),1,20);
                }
            }
        }
        return it->second;
    }
    void learn(const vector<string> &ctx,const string &w,const string &old,int weight,bool peer){
        if(!bank)return;
        cache.word.clear();
        auto &u=ensure(w);
        float rate=std::min(3,weight);
        u.bias+=rate*4/(1+std::exp(u.bias));
        if(!old.empty())Personal::step(u.typed,bank->letters.word(old,2),1,22*rate);
        if(peer || ctx.empty())return;
        auto z=previous(ctx.back());
        for(int i=0;i<64;i++)z[i]*=8*u.key[i];
        Personal::step(adapter,z,1,.16f*rate);
        for(float &v:adapter)v=std::clamp(v,-.5f,.5f);
        examples=std::min(256,examples+1);
        auto update=[&](string key,float lr){
            auto &v=context[key][w];
            v+=lr*rate/(1+std::exp(v));
        };
        update(ctx.back(),ctx.size()>1?10:24);
        if(ctx.size()>1)update(ctx[ctx.size()-2]+" "+ctx.back(),18);
    }
    void repair(const Trace &t,const string &yes,const string &no){
        if(!bank)return;
        auto z=bank->swipe.stroke(t);
        // A synthetic spelling can already yield a positive logit. Train to
        // a margin so it cannot saturate before outranking the rejected word.
        auto &motion=ensure(yes).motion;
        float gap=std::max(0.f,18.f-dot(motion.data(),z.data(),64));
        for(int i=0;i<64;i++)motion[i]+=gap*z[i];
        Personal::step(ensure(no).motion,z,0,36);
    }
    struct Cache {
        vector<string> ctx;
        string word;
        Params delta;
        vector<Hit> hits;
        std::weak_ptr<const Bank> source;
    };
    mutable Cache cache;
    // Only the frozen language head depends exclusively on the last three
    // token IDs. Recompute personal and shared adjustments on every ranking.
    struct LanguageCache {
        std::weak_ptr<const Bank> bank;
        Bank::Tokens ids{};
        vector<float> scores;
    };
    const float *languageScores(const vector<string> &ctx)const{
        // A worker owns one entry even if it copies or switches engines.
        // A retired model can be released while the worker remains idle.
        static thread_local LanguageCache last;
        auto ids=bank->tokens(ctx);
        if(last.ids!=ids || last.bank.lock()!=bank){
            bank->language(ids,last.scores);
            last.ids=ids;
            last.bank=bank;
        }
        return last.scores.data();
    }
    // 0 completion, 1 correction, 2 gesture. All vocabulary entries compete.
    vector<Hit> rank(const vector<string> &ctx,const string &p,int mode,const Params &delta={},const Trace &t={},const string &only={})const{
        if(!bank)return {};
        auto &b=*bank;
        const bool swipe=mode==2,next=p.empty()&&!swipe;
        if(mode==1 && (b.ids.count(p)||learned.count(p)||p.size()<2))return {};
        if(mode==1 && cache.word==p && cache.ctx==ctx && cache.delta==delta && cache.source.lock()==bank)return cache.hits;
        const float *lm=swipe?nullptr:languageScores(ctx);
        Vec q=swipe?b.swipe.stroke(t):next?Vec{}:b.letters.word(p,2);
        Vec pre=mode==0&&!next?b.letters.word(p,1):Vec{};
        auto weights=b.fusion.data()+(mode==0?6:0);
        std::array<Hit,3> top,fix;
        std::array<Hit,32> candidates;
        auto offer=[](auto &best,const string &w,float score,const auto &x){
            if(score<=best.back().score)return;
            int j=best.size()-1;
            while(j && score>best[j-1].score){best[j]=std::move(best[j-1]);--j;}
            best[j]={w,score,x};
        };
        Vec residual{};
        // Skip spelling a previously unseen context when there is no
        // adapter to consume it. A shared projection reuses the same key.
        if(!ctx.empty()&&!swipe && (shared || std::any_of(delta.begin()+15,delta.end(),[](float x){return x!=0;}))){
            auto key=previous(ctx.back());
            for(int i=0;i<64;i++)residual[i]=key[i]*(8*delta[i+15]);
            if(shared){
                auto c=shared->run(Context,key);
                for(int j=0;j<64;j++)residual[j]+=c[j];
            }
        }
        if(shared){
            if(!next){
                auto z=shared->run(swipe?Gesture:Correction,q);
                for(int j=0;j<64;j++)q[j]+=z[j]/(swipe?40.f:b.fusion[0]);
                if(!swipe && mode==0){
                    auto v=shared->run(Prefix,pre);
                    for(int j=0;j<64;j++)pre[j]+=v[j]/b.fusion[7];
                }
            }
        }
        const bool hasResidual=std::any_of(residual.begin(),residual.end(),[](float v){return v!=0;});
        auto one=context.find(ctx.empty()?"":ctx.back());
        auto two=context.find(ctx.size()<2?"":ctx[ctx.size()-2]+" "+ctx.back());
        auto score=[&](const string &w,const Vec &k,int id,float freq,const Personal *u){
            float s=0;
            std::array<float,6>x{};
            if(swipe){
                s=gestureScore(q,k,delta,x)+freq;
                if(u)s+=dot(q.data(),u->motion.data(),64)+u->bias;
            }else{
                float l=id<0?-13:lm[id];
                if(next)s=l;
                else{
                    bool prefix=w.compare(0,p.size(),p)==0;
                    x={dot(q.data(),k.data(),64),mode==0?dot(pre.data(),k.data(),64):0.f,(l+10)/5,freq/3,float(prefix),float(w==p)};
                    float corrected=0;
                    for(int i=0;i<6;i++){
                        corrected+=(b.fusion[i]+delta[i])*x[i];
                        s+=(weights[i]+delta[i])*x[i];
                    }
                    if(u){
                        float v=dot(q.data(),u->typed.data(),64);
                        float learnedLogit=std::max(0.f,v)*std::max(0.f,x[0]);
                        corrected+=learnedLogit;
                        s+=learnedLogit;
                        if(prefix)s+=u->bias;
                    }
                    if(p.size()>=2)offer(fix,w,corrected,x);
                }
                if(hasResidual && (next||x[4]))s+=dot(k.data(),residual.data(),64);
                if(u && (next||x[4])){
                    for(auto it:{one,two})if(it!=context.end()){
                        auto f=it->second.find(w);
                        if(f!=it->second.end())s+=f->second;
                    }
                }
            }
            if(swipe)offer(candidates,w,s,x);
            else if(mode!=1)offer(top,w,s,x);
        };
        if(!only.empty()){
            score(only,b.key.word(only,0),-1,0,nullptr);
        }else{
            if(next){
                // Base words have no personal context bonus. Avoid touching
                // their 64-float keys entirely when the residual is zero.
                for(int i:b.nextWords){
                    if(!replaced.empty() && replaced[i])continue;
                    float s=lm[b.index[i]];
                    if(hasResidual)s+=dot(b.vectors[i].data(),residual.data(),64);
                    offer(top,b.words[i],s,std::array<float,6>{});
                }
            }else for(size_t i=0;i<b.words.size();i++){
                if(!replaced.empty()&&replaced[i])continue;
                score(b.words[i],b.vectors[i],b.index[i],b.prior[i],nullptr);
            }
            for(auto &[w,u]:learned){
                auto it=b.ids.find(w);
                int i=it==b.ids.end()?-1:it->second;
                score(w,i<0?u.key:b.vectors[i],i<0?-1:b.index[i],i<0?0:b.prior[i],&u);
            }
        }
        if(swipe)for(auto &h:candidates){
            // Candidates descend by score and alignment only subtracts a
            // nonnegative penalty. Equal scores never displace earlier hits.
            if(h.word.empty() || h.score<=top.back().score)break;
            // Explicit repairs train a personal swipe neuron. Let its positive
            // response override the generic key geometry on similar strokes.
            auto it=learned.find(h.word);
            float response=it==learned.end()?0:dot(q.data(),it->second.motion.data(),64);
            float prior=0.5f*std::clamp(1.f-response/18.f,0.f,1.f);
            offer(top,h.word,h.score-prior*pathCost(t,h.word),h.x);
        }
        if(!next && !swipe && p.size()>=2){
            auto &a=fix.front();
            float margin=a.score-fix[1].score;
            auto cal=b.fusion.data()+12;
            float logit=cal[0]*margin+cal[1]*a.x[0]+cal[2]*a.x[3]+cal[3];
            a.score=1/(1+std::exp(-logit-delta[6]-delta[7]*a.x[0]-delta[8]*a.x[3]));
            cache={ctx,p,delta,vector<Hit>(fix.begin(),fix.end()),bank};
            if(mode==1)return cache.hits;
            // Reserve the first completion slot for a matching prefix. If none
            // leads, use the noisy-input head, including multi-error candidates.
            if(!top[0].x[4])top=fix;
            else if(a.word!=top[0].word && a.word!=top[1].word)top[2]=a;
        }
        vector<Hit> result;
        for(auto &h:top)if(!h.word.empty())result.push_back(h);
        return result;
    }
};
}
