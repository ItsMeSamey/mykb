// Build with c++ -std=c++17 -O3 engine/language-test.cpp and run from repo root.
#include "net.hpp"
#include <cassert>
#include <fstream>

using namespace kb;

int main(){
    auto read=[](const string &name){
        std::ifstream in("app/src/main/assets/"+name,std::ios::binary);
        return string(std::istreambuf_iterator<char>(in),{});
    };
    Engine e;
    auto first=std::make_shared<Bank>(read);
    e.bank=first;
    auto &b=*first;
    assert((b.tokens({})==Bank::Tokens{0,0,0}));
    assert((b.tokens({"unknown-test-token"})==Bank::Tokens{0,0,1}));
    assert(b.tokens({"ignored","go","to","the"})==b.tokens({"go","to","the"}));
    vector<float> expected;
    vector<int> eligible;
    for(int i=0;i<int(b.words.size());i++)if(b.index[i]>=0)eligible.push_back(i);
    assert(eligible==b.nextWords);
    for(vector<string> ctx:vector<vector<string>>{{},{"on"},{"on","my"},{"go","to","the"},{"on","my"}}){
        b.language(b.tokens(ctx),expected);
        auto scores=e.languageScores(ctx);
        assert(std::equal(expected.begin(),expected.end(),scores));
        e.rank(ctx,"key",0);
        e.rank(ctx,"keybaord",1);
        assert(scores==e.languageScores(ctx));
    }
    // Unknown context maps to the same language token, but its spelling
    // still contributes when either personal or shared weights are active.
    const string unseen="glimmerbookkeeper";
    assert(!b.ids.count(unseen));
    const vector<string> ctx={unseen};
    const auto key=b.key.word(unseen,0);
    b.language(b.tokens(ctx),expected);
    for(bool shared:{false,true}){
        if(shared){
            Projection projection;
            for(int j=0;j<64;j++)projection.rows[64*Context+j][j]=.125f;
            assert(e.install(projection.encode()));
        }
        for(float weight:{0.f,.03125f}){
            Params delta{};
            std::fill(delta.begin()+15,delta.end(),weight);
            auto hits=e.rank(ctx,"",0,delta);
            assert(hits.size()==3);
            Vec residual{};
            for(int j=0;j<64;j++)residual[j]=key[j]*(8*weight+(shared?.125f:0.f));
            for(const auto &hit:hits){
                int id=b.ids.at(hit.word);
                float score=expected[b.index[id]]+dot(b.vectors[id].data(),residual.data(),64);
                assert(hit.score==score);
            }
        }
    }
    assert(e.install(""));
    Engine repaired;
    repaired.bank=first;
    auto prior=repaired.rank({},"zarvexaa",1);
    assert(!prior.empty() && prior.front().word!="zarvexa");
    repaired.repair({},"zarvexa","other");
    auto after=repaired.rank({},"zarvexaa",1);
    assert(!after.empty() && after.front().word=="zarvexa");
    repaired.bank.reset();

    auto original=e.rank({},"keybaord",1);
    assert(!original.empty());
    // Identical token IDs in another model must not reuse the old logits.
    auto second=std::make_shared<Bank>(read);
    second->out.b.at(1)+=100;
    second->fusion[15]=original.front().score>.5f?-1000.f:1000.f;
    second->language(second->tokens({"on","my"}),expected);
    assert(expected[1]!=e.languageScores({"on","my"})[1]);
    std::weak_ptr<const Bank> retired=first;
    first.reset();
    e.bank=second;
    assert(retired.expired());
    auto updated=e.rank({},"keybaord",1);
    assert(!updated.empty() && updated.front().score!=original.front().score);
    assert(std::equal(expected.begin(),expected.end(),e.languageScores({"on","my"})));
}
