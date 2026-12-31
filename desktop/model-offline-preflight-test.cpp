#include "model_cache.h"
#include <cassert>
#include <iostream>
#include <sys/stat.h>
#include <sys/inotify.h>
#include <unistd.h>

static void write(QString path,QByteArray bytes){
    QFile f(path);assert(f.open(QIODevice::WriteOnly)&&f.write(bytes)==bytes.size());f.close();
}
static QByteArray read(QString path){
    QFile f(path);assert(f.open(QIODevice::ReadOnly));return f.readAll();
}
static auto stamp(QString path){
    struct stat st{};assert(::stat(QFile::encodeName(path).constData(),&st)==0);
    return std::make_tuple(st.st_ino,st.st_size,st.st_mtim.tv_sec,st.st_mtim.tv_nsec);
}
int main(int argc,char **argv){
    QCoreApplication app(argc,argv);
    assert(argc==3);
    // Only explicitly owned synthetic XDG cache and public legacy fixture.
    QTemporaryDir fixture(QString(argv[1])+"/offline-preflight-XXXXXX");assert(fixture.isValid());
    const auto root=fixture.path()+"/keyboard-models",legacy=QString(argv[2]);
    assert(QDir().mkpath(root));
    auto active=QByteArray("batch1-")+QByteArray(64,'a');
    write(root+"/active-model",active);
    write(fixture.path()+"/personal-learning","synthetic untouched");
    const auto markerStamp=stamp(root+"/active-model");
    const auto personalStamp=stamp(fixture.path()+"/personal-learning");
    keyboardModels::Catalog selected;
    assert(keyboardModels::ensureOfflineGeneration(root,legacy,selected)&&selected.version==1);
    const auto generation=root+"/"+selected.tag;
    assert(keyboardModels::valid(generation,selected)&&keyboardModels::load(generation,selected.modelId));
    assert(!QFileInfo::exists(generation+".part")&&!QFileInfo::exists(root+"/checked"));
    auto metadataStamp=stamp(generation+"/catalog.json");
    std::vector<decltype(metadataStamp)> stamps;
    for(const auto &part:selected.files)stamps.push_back(stamp(generation+"/"+part.name));
    keyboardModels::Catalog again;
    assert(keyboardModels::ensureOfflineGeneration(root,fixture.path()+"/absent-legacy",again));
    assert(again.modelId==selected.modelId&&again.version==selected.version);
    for(qsizetype i=0;i<selected.files.size();i++)assert(stamps[i]==stamp(generation+"/"+selected.files[i].name));
    assert(metadataStamp==stamp(generation+"/catalog.json"));
    // A newer compatible complete generation wins over the old package;
    // hardlinks are fixture-only to avoid another 17MB of copied test data.
    const auto newer=root+"/keyboard-model-v2";assert(QDir().mkpath(newer));
    auto next=QJsonDocument::fromJson(selected.json).object();next["version"]=2;next["release"]="keyboard-model-v2";
    write(newer+"/catalog.json",QJsonDocument(next).toJson(QJsonDocument::Compact));
    for(const auto &part:selected.files)
        assert(::link(QFile::encodeName(generation+"/"+part.name).constData(),QFile::encodeName(newer+"/"+part.name).constData())==0);
    keyboardModels::Catalog current;assert(keyboardModels::ensureOfflineGeneration(root,legacy,current)&&current.version==2);
    assert(current.modelId==selected.modelId);
    // Lexical ordering alone would select v2 before v10. Observe the real
    // file opens to ensure a valid newest model skips all older weight reads.
    const auto ten=root+"/keyboard-model-v10";assert(QDir().mkpath(ten));
    next["version"]=10;next["release"]="keyboard-model-v10";
    write(ten+"/catalog.json",QJsonDocument(next).toJson(QJsonDocument::Compact));
    for(const auto &part:selected.files)
        assert(::link(QFile::encodeName(generation+"/"+part.name).constData(),QFile::encodeName(ten+"/"+part.name).constData())==0);
    int events=inotify_init1(IN_NONBLOCK|IN_CLOEXEC);assert(events>=0);
    assert(inotify_add_watch(events,QFile::encodeName(newer).constData(),IN_OPEN)>=0);
    QString found;
    keyboardModels::latestCached(root,current,found);
    assert(current.version==10 && found==ten);
    char log[4096];
    assert(::read(events,log,sizeof log)==-1 && errno==EAGAIN);
    keyboardModels::latestCached(root,current,found,9);
    assert(current.version==2 && found==newer);
    assert(::read(events,log,sizeof log)>0);
    ::close(events);
    write(ten+"/catalog.json","invalid");
    // A corrupted newer catalog must not retire the complete older model.
    write(newer+"/catalog.json","invalid");
    assert(keyboardModels::ensureOfflineGeneration(root,legacy,current)&&current.version==1);
    assert(QFileInfo::exists(newer+"/catalog.json")&&read(newer+"/catalog.json")=="invalid");
    assert(read(root+"/active-model")==active&&stamp(root+"/active-model")==markerStamp);
    assert(read(fixture.path()+"/personal-learning")=="synthetic untouched"&&stamp(fixture.path()+"/personal-learning")==personalStamp);
    // Real cold provider acquire: the newest manifest has exact SHA/length
    // but invalid native fusion encoding. It must publish v1 immediately and
    // honor the fresh checked marker without attempting network or rewriting.
    const auto runtimeData=fixture.path()+"/runtime-data";
    qputenv("XDG_DATA_HOME",runtimeData.toUtf8());
    const auto runtimeRoot=keyboardModels::cacheRoot();
    assert(QDir().mkpath(runtimeRoot));
    const auto runtimeOne=runtimeRoot+"/"+selected.tag;
    assert(QDir().rename(generation,runtimeOne));
    const auto runtimeTwo=runtimeRoot+"/keyboard-model-v2";
    assert(QDir().mkpath(runtimeTwo));
    auto malformed=QJsonDocument::fromJson(selected.json).object();
    malformed["version"]=2;malformed["release"]="keyboard-model-v2";
    auto parts=malformed["files"].toArray();
    QList<QPair<QString,QString>> hashes;
    for(qsizetype i=0;i<parts.size();i++){
        auto f=parts[i].toObject();auto n=f["name"].toString();
        if(n=="fusion.bin"){
            auto bytes=read(runtimeOne+"/"+n);bytes.chop(1);
            write(runtimeTwo+"/"+n,bytes);
            f["bytes"]=bytes.size();
            f["sha256"]=QString::fromLatin1(QCryptographicHash::hash(bytes,QCryptographicHash::Sha256).toHex());
            parts[i]=f;
        }else assert(::link(QFile::encodeName(runtimeOne+"/"+n).constData(),QFile::encodeName(runtimeTwo+"/"+n).constData())==0);
        if(n!="NOTICE.txt")hashes.append({n,f["sha256"].toString()});
    }
    std::sort(hashes.begin(),hashes.end());
    QCryptographicHash weights(QCryptographicHash::Sha256);
    for(const auto &f:hashes)weights.addData((f.first+":"+f.second+"\n").toUtf8());
    auto enc=QString::fromLatin1(weights.result().toHex());
    malformed["files"]=parts;malformed["weightsDigest"]=enc;malformed["modelId"]="batch1-"+enc;
    auto malformedJson=QJsonDocument(malformed).toJson(QJsonDocument::Compact);
    write(runtimeTwo+"/catalog.json",malformedJson);
    keyboardModels::Catalog broken;
    assert(keyboardModels::parse(malformedJson,broken)&&keyboardModels::compatible(broken));
    assert(keyboardModels::valid(runtimeTwo,broken)&&!keyboardModels::load(runtimeTwo,broken.modelId));
    write(runtimeRoot+"/checked","");
    const auto checkedStamp=stamp(runtimeRoot+"/checked");
    const auto brokenStamp=stamp(runtimeTwo+"/catalog.json");
    int delivered=0;
    keyboardModels::acquire(0,[&](int version,auto bank){
        assert(version==1&&bank&&!bank->words.empty());++delivered;
    });
    assert(delivered==1&&read(runtimeRoot+"/active-model")==selected.modelId.toUtf8());
    const auto identityStamp=stamp(runtimeRoot+"/active-model");
    keyboardModels::acquire(1,[&](int,auto){++delivered;});
    assert(delivered==1&&stamp(runtimeRoot+"/active-model")==identityStamp);
    // A running higher version must not regress the identity or republish.
    keyboardModels::acquire(3,[&](int,auto){++delivered;});
    assert(delivered==1&&stamp(runtimeRoot+"/active-model")==identityStamp);
    assert(stamp(runtimeRoot+"/checked")==checkedStamp&&stamp(runtimeTwo+"/catalog.json")==brokenStamp);
    for(qsizetype i=0;i<selected.files.size();i++)assert(stamps[i]==stamp(runtimeOne+"/"+selected.files[i].name));
    assert(QDir().rename(runtimeOne,generation));
    // Missing/invalid legacy must not fabricate a generation or mark network
    // checked/active, even in a root with a previous synthetic learning marker.
    const auto invalidRoot=fixture.path()+"/invalid-cache",bad=fixture.path()+"/bad-legacy";
    assert(QDir().mkpath(invalidRoot)&&QDir().mkpath(bad));write(bad+"/words.bin","not a model");
    write(invalidRoot+"/active-model",active);
    auto invalidMarker=stamp(invalidRoot+"/active-model");
    keyboardModels::Catalog invalid;QString why;
    assert(!keyboardModels::ensureOfflineGeneration(invalidRoot,bad,invalid,&why));
    assert(why.startsWith("context.bin:")); // exact first missing public file
    // Real competing lock: bounded preflight refuses, never clears another
    // owner's lock or attempts to seed/network while it is held.
    QLockFile competing(invalidRoot+"/download.lock");competing.setStaleLockTime(0);assert(competing.tryLock());
    QElapsedTimer wait;wait.start();
    assert(!keyboardModels::ensureOfflineGeneration(invalidRoot,bad,invalid,&why,200));
    assert(why=="Model cache lock is busy"&&wait.elapsed()<2000&&competing.isLocked());
    competing.unlock();
    assert(!QFileInfo::exists(invalidRoot+"/keyboard-model-v1")&&!QFileInfo::exists(invalidRoot+"/keyboard-model-v1.part"));
    assert(!QFileInfo::exists(invalidRoot+"/checked")&&read(invalidRoot+"/active-model")==active&&stamp(invalidRoot+"/active-model")==invalidMarker);
    std::cout<<"ACTUAL_OFFLINE_PREFLIGHT_ONCE_NO_ACTIVE_OR_LEARNING_WRITE_PASS"<<std::endl;
}
