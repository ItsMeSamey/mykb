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
    // Identical token IDs in another model must not reuse the old logits.
    auto second=std::make_shared<Bank>(read);
    second->out.b.at(1)+=100;
    second->language(second->tokens({"on","my"}),expected);
    assert(expected[1]!=e.languageScores({"on","my"})[1]);
    std::weak_ptr<const Bank> retired=first;
    first.reset();
    e.bank=second;
    assert(retired.expired());
    assert(std::equal(expected.begin(),expected.end(),e.languageScores({"on","my"})));
}
