#include "net.hpp"
#include <iostream>
#include <fstream>
#include <chrono>
using namespace kb;
int main(int argc,char **argv){
    Engine e;
    auto bank=std::make_shared<Bank>([&](string name){
        std::ifstream f((argc>1?string(argv[1])+"/":"app/src/main/assets/")+name,std::ios::binary);
        return string(std::istreambuf_iterator<char>(f),{});
    });
    // Optional development-only word list. Extend before publishing the
    // immutable bank, using the same int8 storage precision as words.bin.
    if(argc==3){
        std::ifstream extra(argv[2]);
        if(!extra || bank->prior.empty())return 2;
        auto priors=bank->prior;
        auto low=priors.begin()+(priors.size()-1)/20;
        std::nth_element(priors.begin(),low,priors.end());
        for(string word;extra>>word;){
            if(word.size()>20 || word.find_first_not_of("abcdefghijklmnopqrstuvwxyz")!=string::npos)return 2;
            int i=bank->words.size();
            if(!bank->ids.emplace(word,i).second)return 2;
            auto key=bank->key.word(word,0);
            for(auto &value:key)value=std::clamp(std::lround(value*127.f),-127L,127L)/127.f;
            bank->words.push_back(word);
            bank->prior.push_back(*low);
            bank->vectors.push_back(key);
            auto token=bank->lm.find(word);
            bank->index.push_back(token==bank->lm.end()?-1:token->second);
            if(token!=bank->lm.end())bank->nextWords.push_back(i);
        }
        if(!extra.eof())return 2;
    }
    e.bank=std::move(bank);
    string line;
    while(std::getline(std::cin,line)){
        std::istringstream s(line);
        int mode;if(!(s>>mode))continue;
        string p;if(!(s>>p))continue;
        vector<string> ctx;
        Trace t{};
        if(mode==4){
            // Real gesture, no spelling hint or context.
            if(p!="_")return 2;
            for(float &v:t)if(!(s>>v)||!std::isfinite(v))return 2;
            string extra;
            if(s>>extra)return 2;
            mode=2;
            line="4 _";
        }else for(string w;s>>w;)ctx.push_back(w);
        if(mode==3){e.learn(ctx,p,"",1,false);continue;}
        if(mode==2 && p!="_"){
            string keys[]={"qwertyuiop","asdfghjkl","zxcvbnm"};
            vector<float> x,y;
            for(char c:p)for(int j=0;j<3;j++)if(keys[j].find(c)!=string::npos){
                x.push_back(keys[j].find(c)+(10-keys[j].size())*.5);y.push_back(j);
            }
            for(int i=0;i<32;i++){
                if(x.empty())break;
                float f=(x.size()-1)*i/31.f;int a=f,b=std::min(a+1,int(x.size()-1));
                t[i]=x[a]+(x[b]-x[a])*(f-a);t[32+i]=y[a]+(y[b]-y[a])*(f-a);
            }
            t[64]=.08*(x.size()-1);
        }
        auto start=std::chrono::steady_clock::now();
        auto hits=e.rank(ctx,p=="_"?"":p,mode,{},t);
        auto elapsed=std::chrono::steady_clock::now()-start;
        std::cout<<line<<"\t";
        for(auto &h:hits)std::cout<<h.word<<" "<<h.score<<" ";
        std::cout<<"\t"<<std::chrono::duration<double,std::milli>(elapsed).count()<<"\n";
    }
}
