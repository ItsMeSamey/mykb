#pragma once
// Included by predict.h after the file and vocabulary helpers.
namespace batches {
inline const QString base="batch1-06b71c5e26474955";
inline bool validId(const QString &id){
    static const QRegularExpression pattern("^batch1-[0-9a-f]{64}$");
    return id==base || pattern.match(id).hasMatch();
}
inline QString active(){
    auto id=readFile(dataDir()+"/keyboard-models/active-model",100);
    return validId(id)?id:base;
}
inline QString setting(const QString &id,const QString &key){return id==base?key:"model/"+id+"/"+key;}
inline QString forEngine(const kb::Engine &engine){return engine.bank?QString::fromStdString(engine.bank->modelId):active();}
inline QString dir(const QString &id=active()){return dataDir()+"/"+id;}
inline QString state(const QString &id=active()){return dir(id)+"/checkpoint.json";}
inline QString partial(const QString &id=active()){return dir(id)+"/pending";}
inline QStringList files(const QString &id=active()){
    return QDir(dir(id)).entryList({"*.batch"},QDir::Files,QDir::Name);
}
inline bool enqueue(const std::string &sample,const QString &id=active()){
    if(!validId(id))return false;
    if(sample.size()!=kb::SampleBytes || !QDir().mkpath(dir(id)))return false;
    QLockFile lock(partial(id)+".lock");
    if(!lock.tryLock(30))return false;
    QFile out(partial(id));
    if(!out.open(QIODevice::WriteOnly|QIODevice::Append))return false;
    out.setPermissions(QFileDevice::ReadOwner|QFileDevice::WriteOwner);
    if(out.write(sample.data(),sample.size())!=kb::SampleBytes)return false;
    if(out.size()<kb::BatchSize*kb::SampleBytes)return true;
    out.close();
    auto name=QString::number(QDateTime::currentMSecsSinceEpoch())+"-"+QUuid::createUuid().toString(QUuid::WithoutBraces);
    return out.rename(dir(id)+"/"+name+".batch") && save(dataDir()+"/training.ready",name);
}
inline bool validState(const QString &id){
    if(!validId(id))return false;
    QFile f(state(id));
    if(!f.exists())return true;
    if(!f.open(QIODevice::ReadOnly)||f.size()>1800000)return false;
    QJsonParseError error;auto document=QJsonDocument::fromJson(f.readAll(),&error);
    if(error.error!=QJsonParseError::NoError||!document.isObject())return false;
    auto saved=document.object();
    return (id==base&&!saved.contains("base"))||saved.value("base").toString()==id;
}
inline QJsonObject checkpoint(const QString &id=active()){
    if(!validState(id))return {};
    auto saved=QJsonDocument::fromJson(readFile(state(id)).toUtf8()).object();
    if(saved.isEmpty() || (id==base&&!saved.contains("base")) || saved.value("base").toString()==id)return saved;
    return {};
}
inline bool train(QJsonObject &s,QString id,const QByteArray &features,QString words,bool phone,const QString &modelId){
    if(!validId(modelId))return false;
    if(!validWeights(versionKey,words) || features.size()!=kb::BatchSize*kb::SampleBytes)return false;
    auto seen=s.value("seen").toArray();
    if(seen.contains(id))return true;
    auto model=std::make_unique<kb::Projection>();
    if(s.contains("projection") && !model->decode(QByteArray::fromBase64(s["projection"].toString().toLatin1()).toStdString()))return false;
    if(!model->fit(features.toStdString()))return false;
    auto kind=((phone?QString("phone-features"):QString("desktop-features"))+(modelId==base?"":"-"+modelId)).toUtf8();
    if(!archive::append(kind.constData(),features,"batch-"+(modelId==base?QString{}:modelId+"-")+id))return false;
    seen.append(id);
    while(seen.size()>128)seen.removeFirst();
    auto next=s;
    if(modelId!=base)next["base"]=modelId;
    next["seen"]=seen;
    next["revision"]=QUuid::createUuid().toString(QUuid::WithoutBraces);
    next["projection"]=QString::fromLatin1(QByteArray::fromStdString(model->encode()).toBase64());
    next[phone?"phone":"desktop"]=words;
    if(!QDir().mkpath(dir(modelId)) || !save(state(modelId),QString::fromUtf8(QJsonDocument(next).toJson(QJsonDocument::Compact))))return false;
    s=next;
    return true;
}
inline void processLocal(){
    const auto id=active();
    if(!validState(id))return;
    auto pending=files(id);
    if(pending.isEmpty())return;
    auto s=checkpoint(id);
    for(auto name:pending){
        QFile f(dir(id)+"/"+name);
        if(!f.open(QIODevice::ReadOnly))continue;
        auto bytes=f.read(kb::BatchSize*kb::SampleBytes+1);
        f.close();
        if(train(s,name,bytes,snapshot(readFile(eventsFile())),false,id))f.remove();
    }
}
inline QString digest(const QString &value){
    return QString::fromLatin1(QCryptographicHash::hash(value.toUtf8(),QCryptographicHash::Sha256).toHex());
}
inline void exchange(const QJsonObject &request,QJsonObject &reply){
    const auto id=active();
    if(request["base"]!=id||!validState(id))return;
    auto s=checkpoint(id);
    auto phone=s.value("phone").toString();
    if(request.contains("words")){
        auto rows=request["words"].toString();
        if(!request["words"].isString() || !validWeights(versionKey,rows) ||
            (request.contains("phoneHash") && digest(rows)!=request["phoneHash"].toString()))return;
        if(rows!=phone && request.contains("phoneHash")){
            s["phone"]=rows;
            if(id!=base)s["base"]=id;
            if(!QDir().mkpath(dir(id)) || !save(state(id),QString::fromUtf8(QJsonDocument(s).toJson(QJsonDocument::Compact))))return;
            phone=rows;
        }
    }
    if(request.contains("batch")){
        auto batchId=request["batch"].toString();
        if(QUuid(batchId).isNull() || batchId.size()!=36 || (!request.contains("phoneHash") && !request.contains("words")))return;
        auto data=QByteArray::fromBase64(request["features"].toString().toLatin1(),QByteArray::AbortOnBase64DecodingErrors);
        if(!train(s,batchId,data,request.contains("phoneHash")?phone:request["words"].toString(),true,id))return;
        reply["accepted"]=batchId;
    }
    reply["base"]=id;
    if(request.contains("desktopHash")){
        reply["phoneHash"]=digest(s.value("phone").toString());
        auto desktop=snapshot(readFile(eventsFile()));
        auto hash=digest(desktop);
        reply["desktopHash"]=hash;
        if(request["desktopHash"]!=hash)reply["words"]=desktop;
        auto blob=s.value("projection").toString();
        auto revision=s.value("revision").toString();
        auto modelHash=digest(blob);
        if(request["seen"]!=revision || request["modelHash"]!=modelHash){
            reply["modelHash"]=modelHash;
            reply["revision"]=revision;
            reply["projection"]=blob;
        }
    }else if(s.contains("revision") && request["seen"]!=s.value("revision")){
        reply["revision"]=s.value("revision");
        reply["projection"]=s.value("projection");
        reply["words"]=s.value("desktop").toString();
    }
}
inline void clear(){
    const auto id=active();
    QLockFile lock(partial(id)+".lock");
    if(!lock.tryLock(100))return;
    QFile::remove(archive::path());
    QFile::remove(partial(id));QFile::remove(state(id));
    for(auto name:files(id))QFile::remove(dir(id)+"/"+name);
}
}
