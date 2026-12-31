#pragma once
#include "net.hpp"
#include <chrono>
#include <iostream>
#include <limits>
#include <locale>
#include <type_traits>

namespace kb {
// Shared by the public V1 probe and independent native model adapters.
// Scorers own loaded weights for the full replay. No target accompanies mode 4.
template<class Scorer> int replay(Scorer &e){
    std::locale::global(std::locale::classic());
    std::cout.imbue(std::locale::classic());
    std::cout.precision(std::numeric_limits<float>::max_digits10);
    string line;
    while(std::getline(std::cin,line)){
        std::istringstream s(line);
        int mode;if(!(s>>mode) || mode<0 || mode>4)return 2;
        string p;if(!(s>>p))return 2;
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
        if(mode==3){
            if constexpr(std::is_same_v<Scorer,Engine>)e.learn(ctx,p,"",1,false);
            else return 2; // Qualification adapters never learn from replay.
            continue;
        }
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
        for(const auto &h:hits){
            if(h.word.empty() || h.word.find_first_of(" \t\r\n")!=string::npos || !std::isfinite(h.score))return 2;
            std::cout<<h.word<<" "<<h.score<<" ";
        }
        std::cout<<"\t"<<std::chrono::duration<double,std::milli>(elapsed).count()<<"\n";
    }
    return std::cin.eof() && std::cout.good()?0:2;
}
}
