// Synthetic timing regressions and optional dictionary evaluation, no saved inputs.
#include "glide.h"
#include <cassert>
#include <iostream>
#include <random>
#include <ctime>

int main(int argc,char **argv){
    if(argc==1){
        Trace p;
        p.point({1,0},500);p.point({2,1},500);
        p.point({2,1},580);p.point({4,1},660);p.point({5,2},660);
        auto t=resample(p);
        assert(t[0]==1 && t[32]==0 && t[31]==5 && t[63]==2);
        assert(t[64]==.16f && t[15]==2 && t[47]==1);
        for(auto &ms:p.times)ms-=500;
        assert(t==resample(p));
        p.times.fill(0);
        auto fallback=resample(p);
        p.times.clear();
        assert(fallback==resample(p) && fallback[64]==.32f);
        return 0;
    }
    Predictor predictor;
    predictor.seed(argv[1]);
    auto &engine=predictor.engine;
    std::mt19937 rng(9157);
    std::vector<std::string> words;
    for(auto &w:engine.bank->words){
        if(w.size()<10 || w.size()>20 || w.find_first_not_of("abcdefghijklmnopqrstuvwxyz")!=std::string::npos)continue;
        if(std::adjacent_find(w.begin(),w.end())!=w.end())words.push_back(w);
    }
    std::shuffle(words.begin(),words.end(),rng);
    assert(words.size()>=256);
    for(int tied=0;tied<2;tied++){
        int first=0,three=0;
        std::vector<double> times;
        for(int i=0;i<256;i++){
            Trace path;
            int stamp=0;
            std::mt19937 noise(731+i);
            for(char c:words[i]){
                auto k=std::string("qwertyuiopasdfghjklzxcvbnm").find(c);
                QPointF p(k<10?k:k<19?k-9.5:k-17.5,k<10?0:k<19?1:2);
                p+=QPointF((int(noise()%31)-15)*.01,(int(noise()%31)-15)*.01);
                path.point(p,stamp);
                stamp+=45+noise()%65;
            }
            if(tied){
                // Model coalesced edge events a fraction of a key apart.
                auto nearStart=.9*path.first()+.1*path[1];
                auto nearEnd=.9*path.last()+.1*path[path.size()-2];
                path.insert(1,nearStart);path.times.insert(1,0);
                path.insert(path.size()-1,nearEnd);path.times.insert(path.times.size()-1,path.times.last());
            }
            auto start=std::clock();
            auto hits=engine.rank({},"",2,{},resample(path));
            times.push_back(1000.*(std::clock()-start)/CLOCKS_PER_SEC);
            first+=hits.front().word==words[i];
            for(auto &h:hits)three+=h.word==words[i];
        }
        std::sort(times.begin(),times.end());
        std::cout<<(tied?"tied":"normal")<<" top1/top3 of 256 "<<first<<" "<<three<<" median/p95 CPU ms "<<times[128]<<" "<<times[243]<<std::endl;
    }
}
