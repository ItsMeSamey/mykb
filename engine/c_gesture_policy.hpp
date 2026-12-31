#pragma once
#include "c_gesture_simd.hpp"
namespace kb::cgesture {
struct TimeLanes {
 Kernel choice=Kernel::Automatic;
 void stem(const cquery::Conv& c,const float* x,float* y)const{conv32<6,256,5>(c,x,y,choice);}
 void residual(const cquery::Conv& c,const float* x,float* y)const{conv32<256,256,3>(c,x,y,choice);}
 void pool(const float* x,float suffix,float* y)const{pool32(x,suffix,y);}
};
}
