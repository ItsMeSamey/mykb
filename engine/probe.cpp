#include "replay.hpp"
#include <fstream>
#include <unordered_set>
using namespace kb;
// Development only. The extra vocabulary can replace slot three but
// never changes the committed word, first alternative or non-swipe tasks.
struct Fallback {
    Engine base;
    vector<string> words;
    vector<Vec> keys;
    float prior=0;
    vector<Hit> rank(const vector<string> &ctx,const string &p,int mode,const Params &d,const Trace &t){
        auto hits=base.rank(ctx,p,mode,d,t);
        if(mode!=2 || hits.size()!=3)return hits;
        auto q=base.bank->swipe.stroke(t);
        float best=hits.front().score;
        for(size_t i=0;i<keys.size();i++){
            std::array<float,6> features;
            float score=gestureScore(q,keys[i],d,features)+prior;
            if(score<=best)continue; // alignment can only lower the score
            score-=.5f*pathCost(t,words[i]);
            if(score<=best)continue;
            best=score;
            hits.back()={words[i],score,features};
        }
        return hits;
    }
};
int main(int argc,char **argv){
    bool fallback=argc==4 && string(argv[3])=="--fallback";
    if(argc>3 && !fallback)return 2;
    Engine e;
    auto bank=std::make_shared<Bank>([&](string name){
        std::ifstream f((argc>1?string(argv[1])+"/":"app/src/main/assets/")+name,std::ios::binary);
        return string(std::istreambuf_iterator<char>(f),{});
    });
    // Optional development-only word list. Extend before publishing the
    // immutable bank, using the same int8 storage precision as words.bin.
    Fallback trial;

    if(argc>=3){
        std::ifstream extra(argv[2]);
        if(!extra || bank->prior.empty())return 2;
        auto priors=bank->prior;
        auto low=priors.begin()+(priors.size()-1)/20;
        std::nth_element(priors.begin(),low,priors.end());
        trial.prior=*low;
        std::unordered_set<string> seen;
        for(string word;extra>>word;){
            if(word.size()>20 || word.find_first_not_of("abcdefghijklmnopqrstuvwxyz")!=string::npos)return 2;
            int i=bank->words.size();
            if(bank->ids.count(word) || !seen.insert(word).second)return 2;
            auto key=bank->key.word(word,0);
            for(auto &value:key)value=std::clamp(std::lround(value*127.f),-127L,127L)/127.f;
            if(fallback){
                trial.words.push_back(word);
                trial.keys.push_back(key);
                continue;
            }
            bank->ids.emplace(word,i);
            bank->words.push_back(word);
            bank->prior.push_back(*low);
            bank->vectors.push_back(key);
            auto token=bank->lm.find(word);
            bank->index.push_back(token==bank->lm.end()?-1:token->second);
            if(token!=bank->lm.end())bank->nextWords.push_back(i);
        }
        if(!extra.eof())return 2;
    }
    if(fallback){
        trial.base.bank=std::move(bank);
        return replay(trial);
    }
    e.bank=std::move(bank);
    return replay(e);
}
