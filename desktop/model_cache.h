#pragma once
#include <limits>
#include <utility>
#include <QtCore>
#include <QtNetwork>
#include "../engine/net.hpp"

// One canonical disk cache for every desktop consumer. Network/validation
// happen on a private worker; GUI and Wayland keyboard remain usable.
namespace keyboardModels {
struct Part { QString name; qint64 size; QByteArray sha; };
struct Catalog { int version=0; QString tag,modelId; QByteArray weightsDigest; QList<Part> files; QByteArray json; };
inline const QByteArray bundledCatalog=R"MYKBBOOT({
  "format": 1,
  "version": 1,
  "release": "keyboard-model-v1",
  "files": [
    {
      "name": "context.bin",
      "bytes": 4988751,
      "sha256": "06066d17f2dd0c4c8bce8627f0bd8e4c7d528f7e5304cdd938735a55c3e75ab5"
    },
    {
      "name": "letters.bin",
      "bytes": 4300800,
      "sha256": "b1d25d454caca546bfc4ce3aa311f880579215f4f5c612dfdfad9fc6a40f8517"
    },
    {
      "name": "trace.bin",
      "bytes": 1510144,
      "sha256": "1ec04b994b2630f6ae2558a186724ce4097921986a13b75391d5301a5d058e01"
    },
    {
      "name": "fusion.bin",
      "bytes": 64,
      "sha256": "0e0c8f1066eadcace400dd25e14a3867fb6c313095e113d333efab6849d929ef"
    },
    {
      "name": "words.bin",
      "bytes": 6229240,
      "sha256": "45897f61cc9c030907c3b82457d3f52f9b6896b2eda8a76a1c087265f84dafc0"
    },
    {
      "name": "NOTICE.txt",
      "bytes": 88102,
      "sha256": "c355f893ea218a03f504a0564081f34f9c81f04eaa9c148fb012a2efac19ce33"
    }
  ],
  "modelId": "batch1-06b71c5e26474955",
  "weightsDigest": "978ddfa524abf367d06c2ca982b30dbb6920e7c2a9c6e3fa3d8141803ab03fec"
}
)MYKBBOOT";
inline const QUrl catalogUrl("https://raw.githubusercontent.com/ItsMeSamey/mykb/main/models/catalog.json");
inline QUrl modelAssetUrl(int version,const QString &generation,const QString &name){
    if(version<=0||generation!="keyboard-model-v"+QString::number(version))return {};
    static const QSet<QString> names={"context.bin","letters.bin","trace.bin","fusion.bin","words.bin","NOTICE.txt"};
    if(!names.contains(name))return {};
    return QUrl("https://raw.githubusercontent.com/ItsMeSamey/mykb/main/models/"+generation+"/"+name);
}
inline QString cacheRoot(){
    return QStandardPaths::writableLocation(QStandardPaths::GenericDataLocation)+"/mykb/keyboard-models";
}
inline bool parse(QByteArray json,Catalog &out){
    if(json.size()>16384)return false;
    QJsonParseError err;auto o=QJsonDocument::fromJson(json,&err).object();
    auto v=o["version"].toInt();auto tag=o["release"].toString();
    if(err.error!=QJsonParseError::NoError || o["format"].toInt()!=1 || v<1 || tag!="keyboard-model-v"+QString::number(v))return false;
    QSet<QString> names={"context.bin","letters.bin","trace.bin","fusion.bin","words.bin","NOTICE.txt"};
    QList<Part> parts; qint64 total=0;
    static const QRegularExpression hex("^[0-9a-f]{64}$");
    for(auto value:o["files"].toArray()){
        auto p=value.toObject();auto n=p["name"].toString(),sha=p["sha256"].toString();
        auto size=p["bytes"].toInteger();
        if(!names.remove(n)||size<1||size>32*1024*1024||!hex.match(sha).hasMatch())return false;
        total+=size;if(total>64*1024*1024)return false;
        parts.append({n,size,sha.toLatin1()});
    }
    if(!names.isEmpty())return false;
    auto id=o["modelId"].toString();
    static const QRegularExpression modelId("^(batch1-06b71c5e26474955|batch1-[0-9a-f]{64})$");
    if(!modelId.match(id).hasMatch())return false;
    auto sorted=parts;std::sort(sorted.begin(),sorted.end(),[](auto &a,auto &b){return a.name<b.name;});
    QCryptographicHash fingerprint(QCryptographicHash::Sha256);
    for(auto &p:sorted)if(p.name!="NOTICE.txt")fingerprint.addData((p.name+":"+QString::fromLatin1(p.sha)+"\n").toUtf8());
    auto digest=fingerprint.result().toHex();
    if(digest!=o["weightsDigest"].toString().toLatin1())return false;
    out={v,tag,id,digest,parts,json};return true;
}
// v1 keeps its historical wire ID. New encoders use their full verified digest,
// so no two different encoders may share a training namespace.
inline bool compatible(const Catalog &c){
    return c.modelId=="batch1-06b71c5e26474955"?c.weightsDigest=="978ddfa524abf367d06c2ca982b30dbb6920e7c2a9c6e3fa3d8141803ab03fec":c.modelId=="batch1-"+QString::fromLatin1(c.weightsDigest);
}
inline bool failure(QString *why,const QString &message){if(why)*why=message;return false;}
inline bool validFile(QString path,const Part &p,QString *why=nullptr){
    QFile f(path);
    if(!f.open(QIODevice::ReadOnly))return failure(why,p.name+": "+f.errorString());
    if(f.size()!=p.size)return failure(why,p.name+": wrong length ("+QString::number(f.size())+" instead of "+QString::number(p.size)+")");
    QCryptographicHash hash(QCryptographicHash::Sha256);
    if(!hash.addData(&f))return failure(why,p.name+": "+f.errorString());
    if(hash.result().toHex()!=p.sha)return failure(why,p.name+": SHA-256 mismatch");
    return true;
}
inline bool valid(QString dir,const Catalog &c,QString *why=nullptr){
    for(auto &p:c.files)if(!validFile(dir+"/"+p.name,p,why))return false;
    return true;
}
inline std::shared_ptr<kb::Bank> load(QString dir,QString modelId="batch1-06b71c5e26474955"){
    try { auto bank=std::make_shared<kb::Bank>([&](const char *name){
        QFile f(dir+"/"+name);if(!f.open(QIODevice::ReadOnly))throw std::runtime_error(name);
        // Read straight into the native reader's storage. Avoid a second
        // full-size QByteArray allocation and copy for every model part.
        auto size=f.size();
        if(size<=0 || size>32*1024*1024)throw std::runtime_error(name);
        std::string data(size,0);
        if(f.read(data.data(),size)!=size || !f.atEnd())throw std::runtime_error(name);
        return data;
    }); bank->modelId=modelId.toStdString();return bank;}catch(...){return {};}
}
inline bool get(QNetworkAccessManager &manager,QUrl url,qint64 limit,QIODevice &out,QByteArray sha={},qint64 exact=-1){
    QNetworkRequest request(url);
    if(!url.isValid()||url.scheme()!="https"||url.host()!="raw.githubusercontent.com")return false;
    request.setAttribute(QNetworkRequest::RedirectPolicyAttribute,QNetworkRequest::ManualRedirectPolicy);
    request.setTransferTimeout(15000);
    auto reply=manager.get(request);
    QCryptographicHash hash(QCryptographicHash::Sha256);
    QEventLoop loop;QTimer tick;tick.setInterval(100);qint64 total=0;bool good=true;
    auto drain=[&]{
        while(reply->bytesAvailable()){
            auto bytes=reply->read(32768);if(bytes.isEmpty())break;
            total+=bytes.size();
            if(total>limit || out.write(bytes)!=bytes.size()){good=false;reply->abort();break;}
            hash.addData(bytes);
        }
    };
    QObject::connect(reply,&QNetworkReply::readyRead,&loop,drain);
    QObject::connect(reply,&QNetworkReply::finished,&loop,&QEventLoop::quit);
    QObject::connect(&tick,&QTimer::timeout,&loop,[&]{if(QThread::currentThread()->isInterruptionRequested()){good=false;reply->abort();}});
    tick.start();if(!reply->isFinished())loop.exec();drain();
    good=good&&reply->error()==QNetworkReply::NoError&&reply->attribute(QNetworkRequest::HttpStatusCodeAttribute).toInt()==200&&reply->url().scheme()=="https"
        && (exact<0||total==exact)&&(sha.isEmpty()||hash.result().toHex()==sha);
    if(reply->url()!=url)good=false;
    delete reply;return good;
}
inline bool activeIdentity(QString root,QString id){
    QFile current(root+"/active-model");
    if(current.open(QIODevice::ReadOnly)&&current.read(100)==id.toUtf8())return true;
    QSaveFile state(root+"/active-model");
    return state.open(QIODevice::WriteOnly)&&state.write(id.toUtf8())==id.toUtf8().size()&&state.commit();
}
inline bool publishStage(QString root,const Catalog &next,QString &destination,std::shared_ptr<kb::Bank> &bank,
                         const std::function<bool(const Part&,QSaveFile&)>& read,QString *why=nullptr){
    QString stage=root+"/"+next.tag+".part";destination=root+"/"+next.tag;
    if(!QDir().mkpath(stage))return failure(why,"Cannot create model staging directory");
    for(auto &p:next.files){
        if(QThread::currentThread()->isInterruptionRequested())return failure(why,"Model staging interrupted");
        if(validFile(stage+"/"+p.name,p))continue;
        QSaveFile file(stage+"/"+p.name);
        if(!file.open(QIODevice::WriteOnly))return failure(why,p.name+": cannot stage: "+file.errorString());
        if(!read(p,file)){if(!why||why->isEmpty())return failure(why,p.name+": source stream failed");return false;}
        if(!file.commit())return failure(why,p.name+": "+file.errorString());
    }
    if(!valid(stage,next,why))return false;
    bank=load(stage,next.modelId);if(!bank)return failure(why,"Staged model "+next.tag+" failed native format validation");
    QSaveFile metadata(stage+"/catalog.json");
    if(!metadata.open(QIODevice::WriteOnly)||metadata.write(next.json)!=next.json.size()||!metadata.commit())return failure(why,"catalog.json: "+metadata.errorString());
    QString retired;
    if(QFileInfo::exists(destination)){
        retired=destination+".invalid-"+QString::number(QDateTime::currentMSecsSinceEpoch());
        if(!QDir().rename(destination,retired))return failure(why,"Cannot retire invalid model generation "+next.tag);
    }
    if(!QDir().rename(stage,destination)){
        if(!retired.isEmpty()&&!QDir().rename(retired,destination))return failure(why,"Cannot publish or restore model generation "+next.tag);
        return failure(why,"Cannot atomically publish model generation "+next.tag);
    }
    if(!retired.isEmpty()){
        for(auto &p:next.files)QFile::remove(retired+"/"+p.name);
        QFile::remove(retired+"/catalog.json");
        QDir().rmdir(retired);
    }
    return true;
}
// The same original cache lock, verified catalog selection and atomic
// legacy generation seeding serve both the normal Loader and the one-time
// offline package preflight. Preflight never toggles any active model,
// learning, settings, sync queue, or network state.
inline bool lockCache(QString root,QLockFile &lock,QString *why=nullptr,int maxWaitMs=-1){
    if(!QDir().mkpath(root))return failure(why,"Cannot create independent model cache directory");
    const auto owner=QFileDevice::ReadOwner|QFileDevice::WriteOwner|QFileDevice::ExeOwner;
    const auto foreign=QFileDevice::ReadGroup|QFileDevice::WriteGroup|QFileDevice::ExeGroup|
                       QFileDevice::ReadOther|QFileDevice::WriteOther|QFileDevice::ExeOther;
    const auto permissions=QFile::permissions(root);
    if((permissions&owner)!=owner||(permissions&foreign)){
        if(!QFile::setPermissions(root,owner))return failure(why,"Cannot set private model cache permissions");
    }
    lock.setStaleLockTime(0);
    QElapsedTimer wait;wait.start();
    while(!lock.tryLock(100)){
        if(QThread::currentThread()->isInterruptionRequested())return failure(why,"Model cache lock interrupted");
        if(lock.error()==QLockFile::PermissionError)return failure(why,"Permission denied opening model cache lock");
        if(lock.error()!=QLockFile::LockFailedError)return failure(why,"Unknown model cache lock error");
        if(maxWaitMs>=0&&wait.elapsed()>=maxWaitMs)return failure(why,"Model cache lock is busy");
    }
    return true;
}
inline void latestCached(QString root,Catalog &old,QString &oldDir,int ceiling=std::numeric_limits<int>::max()){
    old=Catalog{};oldDir.clear();
    auto dirs=QDir(root).entryList({"keyboard-model-v*"},QDir::Dirs|QDir::NoDotAndDotDot,QDir::Unsorted);
    // parse() accepts only canonical positive decimal versions. For these
    // names, length then lexical order gives numeric order, even at v10.
    std::sort(dirs.begin(),dirs.end(),[](const QString &a,const QString &b){
        return a.size()!=b.size()?a.size()>b.size():a>b;
    });
    for(const auto &dir:std::as_const(dirs)){
        QFile f(root+"/"+dir+"/catalog.json");Catalog c;
        if(!f.open(QIODevice::ReadOnly)||f.size()>16384||!parse(f.readAll(),c)||dir!=c.tag||!compatible(c)||c.version>ceiling)continue;
        if(!valid(root+"/"+dir,c))continue;
        old=std::move(c);oldDir=root+"/"+dir;return;
    }
}
inline bool seedLegacy(QString root,QString legacyDir,Catalog &old,QString &oldDir,std::shared_ptr<kb::Bank> &bank,QString *why=nullptr){
    if(legacyDir.isEmpty())return failure(why,"No legacy model source supplied");
    Catalog initial;QString seeded;
    if(!parse(bundledCatalog,initial)||!compatible(initial))return failure(why,"Legacy catalog identity/format invalid");
    if(!valid(legacyDir,initial,why))return false;
    if(!publishStage(root,initial,seeded,bank,[&](const Part&p,QSaveFile&out){
            QFile f(legacyDir+"/"+p.name);if(!f.open(QIODevice::ReadOnly))return failure(why,p.name+": "+f.errorString());
            while(!f.atEnd()){
                if(QThread::currentThread()->isInterruptionRequested())return failure(why,"Legacy model import interrupted");
                auto bytes=f.read(32768);
                if(bytes.isEmpty())return failure(why,p.name+": "+f.errorString());
                if(out.write(bytes)!=bytes.size())return failure(why,p.name+": "+out.errorString());
            }
            return true;
        },why))return false;
    old=initial;oldDir=seeded;return true;
}
// Installer-owned qualification may call this exact helper before removing
// the old root-owned legacy weights. No code in the installed launcher
// invokes this extra role. Only a private caller chooses the cache directory.
inline bool ensureOfflineGeneration(QString root,QString legacyDir,Catalog &selected,QString *why=nullptr,int maxWaitMs=10000){
    if(why)why->clear();
    QLockFile lock(root+"/download.lock");if(!lockCache(root,lock,why,maxWaitMs))return false;
    Catalog candidate;QString dir;
    latestCached(root,candidate,dir);
    // A valid existing generation wins. Check its real Bank format; if a
    // newer cached manifest is invalid in this implementation, try strictly
    // older compatible verified generations without rewriting any of them.
    while(!dir.isEmpty()){
        if(load(dir,candidate.modelId)){selected=candidate;return true;}
        if(candidate.version<=1)return failure(why,"Cached model "+candidate.tag+" failed native format validation");
        const auto previous=candidate.version-1;
        latestCached(root,candidate,dir,previous);
    }
    std::shared_ptr<kb::Bank> bank;
    if(!seedLegacy(root,legacyDir,candidate,dir,bank,why))return false;
    if(!bank)return failure(why,"Verified legacy model did not create a native Bank");
    selected=candidate;return true;
}
inline void acquire(int activeVersion,const std::function<void(int,std::shared_ptr<kb::Bank>)>& publish,QString legacyDir={}){
    const auto root=cacheRoot();QLockFile lock(root+"/download.lock");if(!lockCache(root,lock))return;
    Catalog old;QString oldDir;latestCached(root,old,oldDir);
    std::shared_ptr<kb::Bank> bank;
    // Runtime cold-start must fall back to the previous native-readable
    // generation, just like installer preflight. A manifest can have valid
    // hashes but use an unsupported native encoding. Never roll a live owner
    // back or rewrite the active identity to an older cached generation.
    while(!oldDir.isEmpty() && old.version>activeVersion){
        bank=load(oldDir,old.modelId);
        if(bank)break;
        latestCached(root,old,oldDir,old.version-1);
    }
    if(oldDir.isEmpty() && activeVersion==0 && !legacyDir.isEmpty())
        seedLegacy(root,legacyDir,old,oldDir,bank);
    if(bank && old.version>activeVersion && activeIdentity(root,old.modelId)){
        publish(old.version,bank);
        activeVersion=old.version;
    }
    if(old.version>activeVersion)old=Catalog{}; // active identity write failed
    if(QThread::currentThread()->isInterruptionRequested())return;
    // Cross-process restart throttle: marker only after a successful check;
    // no periodic rewriting or redownloading model data.
    QFileInfo last(root+"/checked");
    if(old.version && last.exists()&&last.lastModified().secsTo(QDateTime::currentDateTime())>=0&&last.lastModified().secsTo(QDateTime::currentDateTime())<86400)return;
    QNetworkAccessManager manager;QByteArray json;QBuffer b(&json);b.open(QIODevice::WriteOnly);
    Catalog next;
    if(!get(manager,catalogUrl,16384,b)||!parse(json,next)||!compatible(next))return;
    if(next.version<=old.version){
        QFile checked(root+"/checked");if(checked.open(QIODevice::WriteOnly))checked.close();
        return;
    }
    if(next.version<=activeVersion)return;
    QString dest;bank.reset();
    if(!publishStage(root,next,dest,bank,[&](const Part&p,QSaveFile&out){
        return get(manager,modelAssetUrl(next.version,next.tag,p.name),p.size,out,p.sha,p.size);
    }))return;
    QFile checked(root+"/checked");if(checked.open(QIODevice::WriteOnly))checked.close();
    if(activeIdentity(root,next.modelId))publish(next.version,bank);
}
class Loader final:public QObject {
    QThread *task=nullptr;
    QTimer retry;
    int activeVersion=0;
    QString legacyDir;
    std::function<void(std::shared_ptr<kb::Bank>)> ready;
    void start(){
        if(task)return;
        auto active=activeVersion;
        task=QThread::create([this,active]{acquire(active,[this](int version,auto bank){
            if(QThread::currentThread()->isInterruptionRequested())return;
            QMetaObject::invokeMethod(this,[this,version,bank]{
                if(version<=activeVersion)return;
                activeVersion=version;ready(bank);
            },Qt::QueuedConnection);
        },legacyDir);});
        QObject::connect(task,&QThread::finished,this,[this]{
            delete task;task=nullptr;
            retry.start(activeVersion?86400000:300000);
        });
        task->start();
    }
public:
    explicit Loader(QObject *owner,std::function<void(std::shared_ptr<kb::Bank>)> callback,QString legacy={}):QObject(owner),legacyDir(std::move(legacy)),ready(std::move(callback)){
        retry.setSingleShot(true);
        QObject::connect(&retry,&QTimer::timeout,this,[this]{start();});
        start();
    }
    ~Loader(){retry.stop();if(task){task->requestInterruption();task->wait();delete task;}}
};
}
