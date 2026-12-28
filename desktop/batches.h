#pragma once
// Included by predict.h after the file and vocabulary helpers.
namespace batches {
inline const QString base="batch1-06b71c5e26474955";
inline QString dir(){return dataDir()+"/"+base;}
inline QString state(){return dir()+"/checkpoint.json";}
inline QString partial(){return dir()+"/pending";}
inline QStringList files(){
    return QDir(dir()).entryList({"*.batch"},QDir::Files,QDir::Name);
}
inline void enqueue(const std::string &sample){
    if(sample.size()!=kb::SampleBytes || !QDir().mkpath(dir()))return;
    QLockFile lock(partial()+".lock");
    if(!lock.tryLock(30))return;
    QFile out(partial());
    if(!out.open(QIODevice::WriteOnly|QIODevice::Append))return;
    out.setPermissions(QFileDevice::ReadOwner|QFileDevice::WriteOwner);
    if(out.write(sample.data(),sample.size())!=kb::SampleBytes)return;
    if(out.size()<kb::BatchSize*kb::SampleBytes)return;
    out.close();
    auto name=QString::number(QDateTime::currentMSecsSinceEpoch())+"-"+QUuid::createUuid().toString(QUuid::WithoutBraces);
    if(out.rename(dir()+"/"+name+".batch"))save(dataDir()+"/training.ready",name);
}
inline QJsonObject checkpoint(){
    return QJsonDocument::fromJson(readFile(state()).toUtf8()).object();
}
inline bool train(QJsonObject &s,QString id,const QByteArray &features,QString words,bool phone){
    if(!validWeights(versionKey,words) || features.size()!=kb::BatchSize*kb::SampleBytes)return false;
    auto seen=s.value("seen").toArray();
    if(seen.contains(id))return true;
    auto model=std::make_unique<kb::Projection>();
    if(!s.isEmpty() && !model->decode(QByteArray::fromBase64(s["projection"].toString().toLatin1()).toStdString()))return false;
    if(!model->fit(features.toStdString()))return false;
    seen.append(id);
    while(seen.size()>128)seen.removeFirst();
    auto next=s;
    next["seen"]=seen;
    next["revision"]=QUuid::createUuid().toString(QUuid::WithoutBraces);
    next["projection"]=QString::fromLatin1(QByteArray::fromStdString(model->encode()).toBase64());
    next[phone?"phone":"desktop"]=words;
    if(!QDir().mkpath(dir()) || !save(state(),QString::fromUtf8(QJsonDocument(next).toJson(QJsonDocument::Compact))))return false;
    s=next;
    return true;
}
inline void processLocal(){
    auto pending=files();
    if(pending.isEmpty())return;
    auto s=checkpoint();
    for(auto name:pending){
        QFile f(dir()+"/"+name);
        if(!f.open(QIODevice::ReadOnly))continue;
        auto bytes=f.read(kb::BatchSize*kb::SampleBytes+1);
        f.close();
        if(train(s,name,bytes,snapshot(readFile(eventsFile())),false))f.remove();
    }
}
inline void exchange(const QJsonObject &request,QJsonObject &reply){
    if(request["base"]!=base)return;
    auto s=checkpoint();
    if(request.contains("batch")){
        auto id=request["batch"].toString();
        if(QUuid(id).isNull() || id.size()!=36 || !request["words"].isString())return;
        auto data=QByteArray::fromBase64(request["features"].toString().toLatin1(),QByteArray::AbortOnBase64DecodingErrors);
        if(!train(s,id,data,request["words"].toString(),true))return;
        reply["accepted"]=id;
    }
    reply["base"]=base;
    if(s.isEmpty() || request["seen"]==s["revision"])return;
    reply["revision"]=s["revision"];
    reply["projection"]=s["projection"];
    reply["words"]=s["desktop"].toString();
}
inline void clear(){
    QLockFile lock(partial()+".lock");
    if(!lock.tryLock(100))return;
    QFile::remove(partial());QFile::remove(state());
    for(auto name:files())QFile::remove(dir()+"/"+name);
}
}
