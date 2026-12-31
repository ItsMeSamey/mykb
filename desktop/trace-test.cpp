// Synthetic timing regressions and optional dictionary evaluation, no saved inputs.
#include "glide.h"
#include <cassert>
#include <iostream>
#include <random>
#include <ctime>

// Development comparison only. Keep the reader's original cutoff as a control.
struct DenseTrace:Trace {
    // Keep both ends, bends and pauses when high-rate input fills the buffer.
    void makeRoom(){
        if(size()<384)return;
        int drop=1;
        double best=std::numeric_limits<double>::infinity();
        for(int i=1;i+1<size();i++){
            auto span=times[i+1]-times[i-1];
            double f=span>0?double(times[i]-times[i-1])/span:.5;
            auto error=at(i)-(at(i-1)+(at(i+1)-at(i-1))*f);
            double cost=QPointF::dotProduct(error,error);
            if(cost<best){best=cost;drop=i;if(!cost)break;}
        }
        removeAt(drop);times.removeAt(drop);
    }
};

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
        DenseTrace dense;
        for(int i=0;i<1000;i++){
            dense.makeRoom();
            dense.point({double(qMin(i,800)),double(qMax(i-800,0))},i);
        }
        assert(dense.size()==384 && dense.times.size()==dense.size());
        assert(dense.times.first()==0 && dense.times.last()==999);
        assert(dense.contains(QPointF(800,0)) && dense.last()==QPointF(800,199));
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
        int overflow=0,oldHits=0,newHits=0,lost=0,exact=0;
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
            if(!tied && path.times.last()>768){
                Trace full,cut;DenseTrace limited;
                for(int j=1;j<path.size();j++){
                    for(auto ms=path.times[j-1];ms<path.times[j];ms+=2){
                        auto f=double(ms-path.times[j-1])/(path.times[j]-path.times[j-1]);
                        auto point=path[j-1]+(path[j]-path[j-1])*f;
                        full.point(point,ms);
                        if(cut.size()<384)cut.point(point,ms);
                        limited.makeRoom();limited.point(point,ms);
                    }
                }
                for(Trace *candidate:std::array<Trace*,3>{&full,&limited,&cut})candidate->point(path.last(),path.times.last());
                auto winner=[&](const Trace &p){return engine.rank({},"",2,{},resample(p)).front().word;};
                auto old=winner(cut),now=winner(limited);
                overflow++;oldHits+=old==words[i];newHits+=now==words[i];
                lost+=old==words[i] && now!=words[i];
                exact+=resample(full)==resample(limited);
            }
            first+=hits.front().word==words[i];
            for(auto &h:hits)three+=h.word==words[i];
        }
        if(overflow)std::cout<<"dense "<<overflow<<" cutoff/retained top1 "<<oldHits<<" "<<newHits<<" losses "<<lost<<" exact traces "<<exact<<std::endl;
        std::sort(times.begin(),times.end());
        std::cout<<(tied?"tied":"normal")<<" top1/top3 of 256 "<<first<<" "<<three<<" median/p95 CPU ms "<<times[128]<<" "<<times[243]<<std::endl;
    }
}
