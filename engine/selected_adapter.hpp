#pragma once
#include "replay.hpp"
#include "frozen_c.hpp"
#include <openssl/sha.h>
using namespace kb::frozen_c;
struct Selected {
    Query query;
    uint64_t sequence=0;
    std::vector<kb::Hit> rank(const std::vector<std::string>& ctx,const std::string& prefix,
            int mode,const kb::Params&,const kb::Trace& trace){
        const auto head=mode==2?Mode::Gesture:mode==1?Mode::Correction:prefix.empty()?Mode::Context:Mode::Prefix;
        std::array<std::string_view,3> history{};
        for(size_t i=0;i<3 && i<ctx.size();++i)history[2-i]=ctx[ctx.size()-1-i];
        if(!query.begin(++sequence))throw std::runtime_error("invalid ticket");
        auto result=query.rank(sequence,head,prefix,history,mode==2?&trace:nullptr);
        if(result.state==State::Unsupported)return {};
        if(result.state!=State::Complete)throw std::runtime_error("incomplete query");
        std::vector<kb::Hit> output;
        for(auto hit:result.hits)output.push_back({std::string(query.word(hit.id,head)),hit.score,{}});
        return output;
    }
};
inline Selected openSelected(const char* path){
    int fd=open(path,O_RDONLY|O_CLOEXEC|O_NOFOLLOW);
    if(fd<0)throw std::runtime_error("selected pack unavailable");
    try{
        Cache cache;
        auto model=cache.open(fd,[](const uint8_t* data,size_t size,const char* expected){
            unsigned char bytes[SHA256_DIGEST_LENGTH];
            if(!SHA256(data,size,bytes))return false;
            constexpr char hex[]="0123456789abcdef";
            std::string actual;
            for(auto c:bytes){actual+=hex[c>>4];actual+=hex[c&15];}
            return actual==expected;
        });
        close(fd);fd=-1;
        return Selected{Query(model)};
    }catch(...){if(fd>=0)close(fd);throw;}
}
