#pragma once
#include <array>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <memory>
#include <string>

// Shared, fixed-width wire representation. No raw phrases or touch coordinates.
namespace kb {
using Vec=std::array<float,64>;
enum Task { Context, Correction, Gesture, Prefix, Tasks };
constexpr int BatchSize=128, SampleBytes=130, WeightBytes=Tasks*64*64*2;
inline std::string sample(Task task,const Vec &x,const Vec &target,int weight){
    std::string s(SampleBytes,0);
    s[0]=task;s[1]=std::clamp(weight,1,3);
    for(int i=0;i<64;i++){
        s[i+2]=std::lround(std::clamp(x[i],-1.f,1.f)*127);
        s[i+66]=std::lround(std::clamp(target[i],-1.f,1.f)*127);
    }
    return s;
}
struct Projection {
    std::array<Vec,64*Tasks> rows{};
    Vec run(int task,const Vec &x)const{
        Vec y{};
        for(int i=0;i<64;i++){
            auto &row=rows[64*task+i];
            for(int j=0;j<64;j++)y[j]+=x[i]*row[j];
        }
        return y;
    }
    std::string encode()const{
        std::string blob;
        blob.reserve(WeightBytes);
        for(auto &row:rows)for(float v:row){
            uint16_t q=std::lround(v*32768)+32768;
            blob.push_back(q&255);blob.push_back(q>>8);
        }
        return blob;
    }
    bool decode(const std::string &blob){
        if(blob.size()!=WeightBytes)return false;
        int i=0;
        for(auto &row:rows)for(auto &v:row){
            int q=uint8_t(blob[i])+256*uint8_t(blob[i+1])-32768;
            if(std::abs(q)>16384)return false;
            v=q/32768.f;i+=2;
        }
        return true;
    }
    // Fit a residual logit to signed, normalized embedding pairs.
    // Bound each layer so a repeated gesture cannot overwhelm the base model.
    bool fit(const std::string &data){
        if(data.size()!=BatchSize*SampleBytes)return false;
        std::array<bool,Tasks> present{};
        for(int i=0;i<BatchSize;i++){
            auto p=data.data()+SampleBytes*i;
            if(uint8_t(p[0])>=Tasks || p[1]<1 || p[1]>3)return false;
            present[uint8_t(p[0])]=true;
        }
        for(int i=0;i<64*Tasks;i++)if(present[i/64])for(float &v:rows[i])v*=.98f;
        for(int i=0;i<BatchSize;i++){
            auto p=data.data()+SampleBytes*i;
            Vec x,y;
            for(int j=0;j<64;j++){
                x[j]=int8_t(p[j+2])/127.f;y[j]=int8_t(p[j+66])/127.f;
            }
            auto pred=run(p[0],x);
            float logit=0;
            for(int j=0;j<64;j++)logit+=pred[j]*y[j];
            float step=.24f*p[1]/(1+std::exp(logit));
            for(int k=0;k<64;k++){
                auto &r=rows[64*p[0]+k];
                for(int j=0;j<64;j++)r[j]=std::clamp(r[j]+step*x[k]*y[j],-.5f,.5f);
            }
        }
        for(int t=0;t<Tasks;t++){
            if(!present[t])continue;
            float norm=0;
            for(int i=0;i<64;i++)for(float v:rows[64*t+i])norm+=v*v;
            if(norm>16)for(int i=0;i<64;i++)for(float &v:rows[64*t+i])v*=4/std::sqrt(norm);
        }
        return true;
    }
};
}
