#include "selected_adapter.hpp"
int main(int argc,char** argv){
    if(argc!=2)return 64;
    try{
        auto scorer=openSelected(argv[1]);
        return kb::replay(scorer);
    }catch(const std::exception&){return 65;}
}
