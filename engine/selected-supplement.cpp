#include "supplement.hpp"
#include "selected_adapter.hpp"
#include <fstream>
struct Supplement {
    kb::Engine base;
    Selected c;
    std::vector<kb::Hit> rank(const std::vector<std::string>& ctx,const std::string& prefix,int mode,const kb::Params& delta,const kb::Trace& trace){
        auto hits=base.rank(ctx,prefix,mode,delta,trace);
        if(mode!=2 || hits.size()!=3)return hits;
        auto extra=c.rank(ctx,prefix,mode,delta,trace);
        if(extra.empty())return hits;
        const auto& winner=extra.front();
        if(kb::improvesThird(base,trace,{hits[0].word,hits[1].word,hits[2].word},winner.word))hits.back()=winner;
        return hits;
    }
};
int main(int argc,char**argv){
    if(argc!=2)return 64;
    Supplement scorer{{},openSelected(argv[1])};
    scorer.base.bank=std::make_shared<kb::Bank>([](std::string name){
        std::ifstream f("models/keyboard-model-v1/"+name,std::ios::binary);
        return std::string(std::istreambuf_iterator<char>(f),{});
    });
    return kb::replay(scorer);
}
