#pragma once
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
inline bool validFile(QString path,const Part &p){
    QFile f(path);
    if(!f.open(QIODevice::ReadOnly)||f.size()!=p.size)return false;
    QCryptographicHash hash(QCryptographicHash::Sha256);
    return hash.addData(&f)&&hash.result().toHex()==p.sha;
}
inline bool valid(QString dir,const Catalog &c){
    for(auto &p:c.files)if(!validFile(dir+"/"+p.name,p))return false;
    return true;
}
inline std::shared_ptr<kb::Bank> load(QString dir,QString modelId="batch1-06b71c5e26474955"){
    try { auto bank=std::make_shared<kb::Bank>([&](const char *name){
        QFile f(dir+"/"+name);if(!f.open(QIODevice::ReadOnly))throw std::runtime_error(name);
        return f.readAll().toStdString();
    }); bank->modelId=modelId.toStdString();return bank;}catch(...){return {};}
}
inline bool get(QNetworkAccessManager &manager,QUrl url,qint64 limit,QIODevice &out,QByteArray sha={},qint64 exact=-1){
    QNetworkRequest request(url);
    request.setAttribute(QNetworkRequest::RedirectPolicyAttribute,QNetworkRequest::NoLessSafeRedirectPolicy);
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
    if(url==catalogUrl && reply->url()!=catalogUrl)good=false;
    delete reply;return good;
}
inline bool activeIdentity(QString root,QString id){
    QFile current(root+"/active-model");
    if(current.open(QIODevice::ReadOnly)&&current.read(100)==id.toUtf8())return true;
    QSaveFile state(root+"/active-model");
    return state.open(QIODevice::WriteOnly)&&state.write(id.toUtf8())==id.toUtf8().size()&&state.commit();
}
inline bool publishStage(QString root,const Catalog &next,QString &destination,std::shared_ptr<kb::Bank> &bank,
                         const std::function<bool(const Part&,QSaveFile&)>& read){
    QString stage=root+"/"+next.tag+".part";destination=root+"/"+next.tag;
    if(!QDir().mkpath(stage))return false;
    for(auto &p:next.files){
        if(QThread::currentThread()->isInterruptionRequested())return false;
        if(validFile(stage+"/"+p.name,p))continue;
        QSaveFile file(stage+"/"+p.name);
        if(!file.open(QIODevice::WriteOnly)||!read(p,file)||!file.commit())return false;
    }
    if(!valid(stage,next))return false;
    bank=load(stage,next.modelId);if(!bank)return false;
    QSaveFile metadata(stage+"/catalog.json");
    if(!metadata.open(QIODevice::WriteOnly)||metadata.write(next.json)!=next.json.size()||!metadata.commit())return false;
    QString retired;
    if(QFileInfo::exists(destination)){
        retired=destination+".invalid-"+QString::number(QDateTime::currentMSecsSinceEpoch());
        if(!QDir().rename(destination,retired))return false;
    }
    if(!QDir().rename(stage,destination)){
        if(!retired.isEmpty())QDir().rename(retired,destination);
        return false;
    }
    if(!retired.isEmpty()){
        for(auto &p:next.files)QFile::remove(retired+"/"+p.name);
        QFile::remove(retired+"/catalog.json");
        QDir().rmdir(retired);
    }
    return true;
}
inline void acquire(int activeVersion,const std::function<void(int,std::shared_ptr<kb::Bank>)>& publish,QString legacyDir={}){
    const auto root=cacheRoot();if(!QDir().mkpath(root))return;
    QFile::setPermissions(root,QFileDevice::ReadOwner|QFileDevice::WriteOwner|QFileDevice::ExeOwner);
    QLockFile lock(root+"/download.lock");lock.setStaleLockTime(0);
    while(!lock.tryLock(100)){
        if(QThread::currentThread()->isInterruptionRequested())return;
        if(lock.error()!=QLockFile::LockFailedError)return;
    }
    Catalog old;QString oldDir;
    for(auto dir:QDir(root).entryList(QDir::Dirs|QDir::NoDotAndDotDot)){
        if(!dir.startsWith("keyboard-model-v"))continue;
        QFile f(root+"/"+dir+"/catalog.json");Catalog c;
        if(!f.open(QIODevice::ReadOnly)||f.size()>16384||!parse(f.readAll(),c)||dir!=c.tag||!compatible(c)||c.version<=old.version)continue;
        if(!valid(root+"/"+dir,c))continue;
        old=c;oldDir=root+"/"+dir;
    }
    if(oldDir.isEmpty()&&!legacyDir.isEmpty()){
        Catalog initial;std::shared_ptr<kb::Bank> bank;QString seeded;
        if(parse(bundledCatalog,initial)&&compatible(initial)&&valid(legacyDir,initial)
           &&publishStage(root,initial,seeded,bank,[&](const Part&p,QSaveFile&out){
                QFile f(legacyDir+"/"+p.name);if(!f.open(QIODevice::ReadOnly))return false;
                while(!f.atEnd()){
                    if(QThread::currentThread()->isInterruptionRequested())return false;
                    auto bytes=f.read(32768);if(bytes.isEmpty()||out.write(bytes)!=bytes.size())return false;
                }
                return true;
            })){
            old=initial;oldDir=seeded;
            if(old.version!=activeVersion && activeIdentity(root,old.modelId)){publish(old.version,bank);activeVersion=old.version;}
        }
    }
    if(!oldDir.isEmpty() && old.version!=activeVersion){
        auto bank=load(oldDir,old.modelId);
        if(bank&&activeIdentity(root,old.modelId))publish(old.version,bank);else old=Catalog{};
    }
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
    QString dest;std::shared_ptr<kb::Bank> bank;
    if(!publishStage(root,next,dest,bank,[&](const Part&p,QSaveFile&out){
        return get(manager,QUrl("https://github.com/ItsMeSamey/mykb/releases/download/"+next.tag+"/"+p.name),p.size,out,p.sha,p.size);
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
