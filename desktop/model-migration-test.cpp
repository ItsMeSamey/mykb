#include "model_cache.h"
#include <cassert>
#include <iostream>
int main(int argc,char**argv){
 QCoreApplication app(argc,argv);assert(argc==3);
 qputenv("XDG_DATA_HOME",QByteArray(argv[1]));
 const QString root=keyboardModels::cacheRoot();
 assert(!QFileInfo::exists(root+"/keyboard-model-v1"));
 int published=0;
 const auto legacy=QString(argv[2]);
 keyboardModels::acquire(0,[&](int v,auto bank){assert(v==1&&bank&&!bank->words.empty());published++;},legacy);
 assert(published==1);
 keyboardModels::Catalog c;assert(keyboardModels::parse(keyboardModels::bundledCatalog,c)&&keyboardModels::compatible(c));
 const auto generation=root+"/keyboard-model-v1";
 assert(keyboardModels::valid(generation,c)&&QFileInfo::exists(generation+"/catalog.json")&&!QFileInfo::exists(generation+".part"));
 QMap<QString,QDateTime> times;
 for(auto &f:c.files)times[f.name]=QFileInfo(generation+"/"+f.name).lastModified();
 // Existing private model must win and no model file can be recopied.
 keyboardModels::acquire(1,[&](int,auto){published++;},legacy);
 assert(published==1);
 for(auto &f:c.files)assert(times[f.name]==QFileInfo(generation+"/"+f.name).lastModified());
 // This only removes our exact synthetic test cache, not the source fixture.
 assert(QDir(generation).removeRecursively());
 std::cout<<"ACTUAL_LEGACY_V1_IMPORT_ONCE_PASS"<<std::endl;
}
