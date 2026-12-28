#include "net.hpp"
#include <iostream>
#include <fstream>
#include <chrono>
using namespace kb;
using Clock=std::chrono::steady_clock;
int main(int argc,char **argv){
    Engine e;
    auto start=Clock::now();
    e.bank=std::make_shared<Bank>([&](string name){
        std::ifstream f((argc>1?string(argv[1]):"app/src/main/assets")+"/"+name,std::ios::binary|std::ios::ate);
        if(!f)throw std::runtime_error(name);
        string s(f.tellg(),0);f.seekg(0);f.read(s.data(),s.size());return s;
    });
    auto ms=[](auto t){return std::chrono::duration<double,std::milli>(Clock::now()-t).count();};
    std::cout<<"load ms "<<ms(start)<<"\n";
    Trace trace{};
    for(int i=0;i<32;i++){trace[i]=i/4.f;trace[i+32]=.8f;}
    trace[64]=.4;
    string batch;
    for(int i=0;i<BatchSize/4;i++){
        auto &word=e.bank->words[100+i];
        batch+=e.evidence("meet",word,"",3);
        batch+=e.evidence("",word,word+"x",2);
        batch+=e.evidence("",word,"other",3,&trace);
        batch+=e.evidence("",word,"",1);
    }
    auto layer=std::make_unique<Projection>();
    if(!layer->fit(batch) || !e.install(layer->encode()))return 1;
    for(string what:{"next","type+correction","swipe","learn","fit128"}){
        vector<double> times;
        int check=0;
        for(int i=0;i<125;i++){
            vector<string> c={"on","my"};
            string p=string("keybaord").substr(0,1+i%8);
            auto t=Clock::now();
            if(what=="fit128")check+=layer->fit(batch);
            else if(what=="learn")e.learn(c,"example","exmple",1,false);
            else if(what=="next")check+=e.rank(c,"",0).size();
            else if(what=="swipe")check+=e.rank({},"",2,{},trace).size();
            else {check+=e.rank(c,p,0).size();check+=e.rank(c,p,1).size();}
            if(i>=5)times.push_back(ms(t));
        }
        std::sort(times.begin(),times.end());
        std::cout<<what<<" median/p95 ms "<<times[60]<<" "<<times[113]<<" checksum "<<check<<"\n";
    }
}
