#pragma once
#include "net.hpp"

namespace kb {
// Raw C logits and V1 scores are not comparable. A new spelling competes
// only for the last alternative, using the same 65-feature trace.
inline bool improvesThird(const Engine& base,const Trace& trace,const std::array<std::string,3>& offered,const std::string& candidate){
    if(!base.bank || candidate.empty() || base.bank->ids.count(candidate) || base.learned.count(candidate))return false;
    const float cost=pathCost(trace,candidate);
    for(const auto& word:offered)
        if(word.empty() || !(cost<pathCost(trace,word)))return false;
    return true;
}
}
