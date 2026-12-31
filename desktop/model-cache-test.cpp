#include "model_cache.h"
#include <cassert>
#include <iostream>
int main(int argc,char**argv){
    QCoreApplication app(argc,argv);
    assert(argc==3||(argc==4&&QByteArray(argv[3])=="--cold-main"));
    QFile catalog(argv[1]);assert(catalog.open(QIODevice::ReadOnly));
    auto json=catalog.readAll();keyboardModels::Catalog c;
    assert(keyboardModels::parse(json,c)&&c.files.size()==6&&c.version==1&&keyboardModels::compatible(c));
    auto bad=json;bad.replace("context.bin","../context");
    keyboardModels::Catalog invalid;assert(!keyboardModels::parse(bad,invalid));
    bad=json;bad.replace("words.bin","letters.bin");assert(!keyboardModels::parse(bad,invalid));
    bad=json;bad.replace("keyboard-model-v1","https://bad.invalid");assert(!keyboardModels::parse(bad,invalid));
    bad=json;bad.replace("batch1-06b71c5e26474955","batch1-1111111111111111111111111111111111111111111111111111111111111111");
    assert(keyboardModels::parse(bad,invalid)&&!keyboardModels::compatible(invalid));
    assert(keyboardModels::modelAssetUrl(c.version,c.tag,"words.bin")==QUrl("https://raw.githubusercontent.com/ItsMeSamey/mykb/main/models/keyboard-model-v1/words.bin"));
    assert(keyboardModels::modelAssetUrl(2,c.tag,"words.bin").isEmpty());
    assert(keyboardModels::modelAssetUrl(c.version,c.tag,"../words.bin").isEmpty());
    assert(keyboardModels::modelAssetUrl(c.version,"../../v1","words.bin").isEmpty());
    if(argc==4){
        const QString root=argv[2];
        assert(QFileInfo(root).isDir()&&QDir(root).entryList(QDir::NoDotAndDotDot|QDir::AllEntries|QDir::Hidden).isEmpty());
        qputenv("XDG_DATA_HOME",(root+"/private-cold-main").toUtf8());
        const auto cache=keyboardModels::cacheRoot();
        assert(!QFileInfo::exists(cache));
        const auto complete=cache+"/"+c.tag;
        int published=0;
        keyboardModels::acquire(0,[&](int generation,auto model){
            assert(generation==c.version&&model&&model->modelId==c.modelId.toStdString());
            kb::Engine seeded;seeded.bank=model;assert(!seeded.rank({},"test",0).empty());published++;
        });
        assert(published==1&&QFileInfo::exists(complete+"/catalog.json")&&!QFileInfo::exists(complete+".part")&&keyboardModels::valid(complete,c));
        auto info=QFileInfo(complete+"/words.bin");const auto mtime=info.lastModified();
        keyboardModels::acquire(c.version,[&](int,auto){published++;});
        assert(published==1&&QFileInfo(complete+"/words.bin").lastModified()==mtime);
        std::cout<<"Actual cold main acquisition/native Bank/repeat: PASS"<<std::endl;return 0;
    }
    QString root=argv[2],stage=root+"/keyboard-model-v1.part",dest=root+"/keyboard-model-v1";
    assert(QDir().mkpath(stage)&&!keyboardModels::valid(stage,c)&&!keyboardModels::load(stage));
    if(QFileInfo::exists(dest)){assert(QDir().rmdir(stage));assert(QDir().rename(dest,stage));}
    kb::Engine unseeded;
    assert(unseeded.rank({},"test",0).empty());
    assert(unseeded.evidence("","test","",1).empty());
    unseeded.learn({},"test","",1,false);unseeded.repair({},"test","text");
    QNetworkAccessManager manager;
    for(auto &p:c.files){
        if(keyboardModels::validFile(stage+"/"+p.name,p))continue;
        QSaveFile f(stage+"/"+p.name);assert(f.open(QIODevice::WriteOnly));
        assert(keyboardModels::get(manager,keyboardModels::modelAssetUrl(c.version,c.tag,p.name),p.size,f,p.sha,p.size)&&f.commit());
        std::cout<<"verified "<<p.name.toStdString()<<" "<<p.size<<std::endl;
    }
    assert(keyboardModels::valid(stage,c));
    auto bank=keyboardModels::load(stage);assert(bank);
    kb::Engine seeded;seeded.bank=bank;
    assert(!seeded.rank({},"test",0).empty());
    // Strict parser also rejects appended/truncated bytes.
    auto read=[&](const char*n){QFile f(stage+"/"+n);assert(f.open(QIODevice::ReadOnly));return f.readAll().toStdString();};
    bool failed=false;try{kb::Bank b([&](const char*n){auto s=read(n);if(std::string(n)=="fusion.bin")s+="!";return s;});}catch(...){failed=true;}assert(failed);
    failed=false;try{kb::Bank b([&](const char*n){auto s=read(n);if(std::string(n)=="fusion.bin")s.pop_back();return s;});}catch(...){failed=true;}assert(failed);
    assert(!QFileInfo::exists(dest));assert(QDir().rename(stage,dest));
    assert(!QFileInfo::exists(stage)&&keyboardModels::valid(dest,c)&&keyboardModels::load(dest));
    QFile badFile(dest+"/fusion.bin");assert(badFile.open(QIODevice::ReadWrite));auto byte=badFile.read(1);assert(badFile.seek(0)&&badFile.write(QByteArray(1,byte[0]^1))==1);badFile.close();
    assert(!keyboardModels::valid(dest,c));assert(badFile.open(QIODevice::ReadWrite)&&badFile.write(byte)==1);badFile.close();assert(keyboardModels::valid(dest,c));
    // Exercise real acquire() from published catalog, reusing the already
    // downloaded bytes as an interrupted stage (no extra disk copy).
    qputenv("XDG_DATA_HOME",(root+"/private-data").toUtf8());
    auto cache=keyboardModels::cacheRoot();assert(QDir().mkpath(cache));
    auto pending=cache+"/keyboard-model-v1.part",complete=cache+"/keyboard-model-v1";
    assert(QDir().rename(dest,pending));
    int publications=0;
    keyboardModels::acquire(0,[&](int generation,auto model){assert(generation==1&&model);publications++;});
    assert(publications==1&&QFileInfo::exists(complete+"/catalog.json")&&!QFileInfo::exists(pending)&&keyboardModels::valid(complete,c));
    keyboardModels::acquire(1,[&](int,auto){publications++;});
    assert(publications==1);
    // Keep the downloaded qualification cache in the fixture directory for
    // one further run, without copying model data.
    assert(QDir().rename(complete,dest));QFile::remove(cache+"/checked");
    std::cout<<"catalog, official SHA/length, Bank parse, no-bank, negative format, atomic cache, corruption, real acquisition and repeat: PASS"<<std::endl;
}
