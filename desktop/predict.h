#pragma once
#include <QtWidgets>
#include <algorithm>
#include <cmath>
#include "correct.h"

inline const QString versionKey="fed2-open20";
inline QString dataDir() {
    static QString dir=[]{
        QString d=QStandardPaths::writableLocation(QStandardPaths::GenericDataLocation)+"/mykb";
        if(QDir().mkpath(d))QFile::setPermissions(d,QFileDevice::ReadOwner|QFileDevice::WriteOwner|QFileDevice::ExeOwner);
        return d;
    }();
    return dir;
}
inline QString readFile(QString name,int limit=1800000) {
    QFile f(name);
    if(!f.open(QFile::ReadOnly) || f.size()>limit) return {};
    return QString::fromUtf8(f.readAll());
}
inline bool save(QString path,QString text) {
    QSaveFile f(path);
    auto b=text.toUtf8();
    return f.open(QFile::WriteOnly) && f.setPermissions(QFileDevice::ReadOwner|QFileDevice::WriteOwner)
        && f.write(b)==b.size() && f.commit();
}
inline QString eventsFile(){return dataDir()+"/examples.tsv";}
inline QString peerFile(){return dataDir()+"/phone-"+versionKey+".tsv";}
inline bool validWeights(QString v,QString rows) {
    static const QRegularExpression format(R"(^\p{L}[\p{L}'’]{0,31}\t(?:\p{L}[\p{L}'’]{0,31})?\t(?:[1-9]|[12][0-9]|3[0-2])$)");
    if(v!=versionKey || rows.size()>280000 || rows.count('\n')>=2048) return false;
    for(auto &line:rows.split('\n',Qt::SkipEmptyParts)) if(!format.match(line).hasMatch()) return false;
    return true;
}
inline QString snapshot(const QString &events) {
    QHash<QString,int> sums;
    QStringList out;
    auto lines=events.split('\n',Qt::SkipEmptyParts);
    for(auto it=lines.crbegin();it!=lines.crend();++it) {
        auto p=it->split('\t');
        if(p.size()!=3) continue;
        auto key=p[0].section(' ',-1)+"\t"+p[1];
        if(!sums.contains(key)) {
            if(out.size()==2048) continue;
            out.append(key);
        }
        sums[key]=qMin(32,sums.value(key)+p[2].toInt());
    }
    std::reverse(out.begin(),out.end());
    for(auto &k:out) k+="\t"+QString::number(sums.value(k));
    return out.join('\n');
}
inline QString prefixOf(const QString &s) {
    static QRegularExpression re(R"([\p{L}]+(?:['’][\p{L}]+)*$)");
    return re.match(s).captured();
}
inline QStringList contextOf(QString s) {
    static QRegularExpression sep("[.!?\\n]"),words(R"([\p{L}]+(?:['’][\p{L}]+)*)");
    QStringList out;
    for(auto m:words.globalMatch(s.section(sep,-1))) out.append(m.captured());
    return out.mid(qMax(0,int(out.size())-3));
}
#include "../engine/net.hpp"
#include "archive.h"
#include "batches.h"
// The provider prepares small immutable records on the predictor owner.
// Only publication may run on a different thread; no Engine crosses it.
struct PreparedWordRecord {
    QString row,modelId;
    std::vector<std::string> samples;
    explicit operator bool()const{return !row.isEmpty();}
};
inline PreparedWordRecord prepareRecord(const kb::Engine &engine,QString text,QString old,bool accepted) {
    auto word=prefixOf(text);
    auto left=text.chopped(word.size());
    if(word.isEmpty() || word.size()>32 || (!left.isEmpty() && !left.back().isSpace())) return {};
    auto words=contextOf(text);
    if(words.isEmpty() || words.join(' ').size()>98) return {};
    if(old.compare(word,Qt::CaseInsensitive)==0 || prefixOf(old)!=old || old.size()>32) old.clear();
    PreparedWordRecord result;
    int weight=accepted?3:old.isEmpty()?1:2;
    result.row=words.join(' ')+"\t"+old+"\t"+QString::number(weight);
    if(engine.bank){
        result.modelId=batches::forEngine(engine);
        auto prev=words.size()>1?words.at(words.size()-2).toLower():QString{};
        auto target=word.toLower().toStdString();
        if(!prev.isEmpty())result.samples.push_back(engine.evidence(prev.toStdString(),target,"",weight));
        result.samples.push_back(engine.evidence("",target,old.isEmpty()?target:old.toLower().toStdString(),weight));
        if(target.size()>1)result.samples.push_back(engine.evidence("",target,"",weight));
    }
    return result;
}
// Bitmask: event lock=1, archive=2, rolling save=4, batch=8.
inline unsigned publishRecord(const PreparedWordRecord &record){
    if(!record)return 0;
    QLockFile lock(eventsFile()+".lock");
    if(!lock.tryLock(30))return 1;
    auto lines=readFile(eventsFile()).split('\n',Qt::SkipEmptyParts);
    lines.append(record.row);
    unsigned failure=archive::append("desktop",("word\t"+lines.last()).toUtf8())?0:2;
    if(save(eventsFile(),lines.mid(qMax(0,int(lines.size())-2048)).join('\n'))){
        for(const auto &sample:record.samples)if(!batches::enqueue(sample,record.modelId))failure|=8;
    }else failure|=4;
    return failure;
}
inline void record(const kb::Engine &engine,QString text,QString old,bool accepted) {
    auto word=prefixOf(text);
    auto left=text.chopped(word.size());
    if(word.isEmpty() || word.size()>32 || (!left.isEmpty() && !left.back().isSpace())) return;
    auto words=contextOf(text);
    if(words.isEmpty() || words.join(' ').size()>98) return;
    if(old.compare(word,Qt::CaseInsensitive)==0 || prefixOf(old)!=old || old.size()>32) old.clear();
    QLockFile lock(eventsFile()+".lock");
    if(!lock.tryLock(30)) return;
    auto lines=readFile(eventsFile()).split('\n',Qt::SkipEmptyParts);
    lines.append(words.join(' ')+"\t"+old+"\t"+QString::number(accepted?3:old.isEmpty()?1:2));
    archive::append("desktop",("word\t"+lines.last()).toUtf8());
    if(save(eventsFile(),lines.mid(qMax(0,int(lines.size())-2048)).join('\n')) && engine.bank){
        auto prev=words.size()>1?words.at(words.size()-2).toLower():QString{};
        auto target=word.toLower().toStdString();
        int weight=accepted?3:old.isEmpty()?1:2;
        if(!prev.isEmpty())batches::enqueue(engine.evidence(prev.toStdString(),target,"",weight),batches::forEngine(engine));
        batches::enqueue(engine.evidence("",target,old.isEmpty()?target:old.toLower().toStdString(),weight),batches::forEngine(engine));
        if(target.size()>1)batches::enqueue(engine.evidence("",target,"",weight),batches::forEngine(engine));
    }
}

inline std::vector<std::string> historyOf(QString text){
    std::vector<std::string> ctx;
    for(auto &w:contextOf(text.toLower()))ctx.push_back(w.toStdString());
    return ctx;
}
struct Predictor {
    kb::Engine engine;
    Update peer;
    QString generation;
    void restore(const QJsonObject &checkpoint){
        auto id=checkpoint["revision"].toString();
        if(id==generation)return;
        auto blob=QByteArray::fromBase64(checkpoint["projection"].toString().toLatin1());
        if(engine.install(blob.toStdString()))generation=id;
    }
    int samples=0;
    QList<double> delta=QList<double>(9,0.);
    QHash<QString,QString> spelling;
    QHash<QString,QMap<QString,int>> variants;
    static QString cue(const QString &left,QString word){
        return contextOf(left).value(contextOf(left).size()-1).toLower()+"|"+word.toLower().remove('\'');
    }
    kb::Params params()const{
        kb::Params p{};
        for(int i=0;i<9;i++)p[i]=peer.merge(delta[i],samples,i);
        for(int i=0;i<64;i++)p[i+15]=peer.merge(engine.adapter[i],samples+engine.examples,i+15);
        return p;
    }
    QString trained()const{
        Update out;out.n=qMin(256,samples+engine.examples);
        for(int i=0;i<64;i++)out.values[i+15]=engine.adapter[i];
        for(int i=0;i<9;i++)out.values[i]=delta[i];
        return out.encode();
    }
    void train(QString typed,QString word,bool yes){
        if(!engine.bank)return;
        auto hits=engine.rank({},typed.toLower().toStdString(),1,params());
        if(hits.empty())return;
        auto &a=hits.front();
        double g=.12*((yes && a.word==word.toLower().toStdString())-a.score);
        for(int i=0;i<9;i++){
            float x=i<6?a.x[i]:i==6?1:i==7?a.x[0]:a.x[3];
            delta[i]=qBound(-.18,.997*delta[i]+g*x,.18);
        }
        samples=qMin(256,samples+1);
    }
    void seed(QString dir){
        engine.bank=std::make_shared<kb::Bank>([&](const char *name){
            QFile f(dir+"/"+name);
            if(!f.open(QFile::ReadOnly))throw std::runtime_error(name);
            return f.readAll().toStdString();
        });
    }
    void learn(QString text,int weight=1,QString old={},bool remote=false){
        auto raw=prefixOf(text),w=raw.toLower();
        if(w.isEmpty() || !engine.bank)return;
        if(!engine.bank->ids.count(w.toStdString()) && raw!=raw.toUpper())spelling[w]=raw;
        if(text.contains(' ') && w.size()>=2 && w.size()<=12)
            variants[cue(text.chopped(raw.size()),w)][raw]+=weight;
        engine.learn(historyOf(text.chopped(raw.size())),w.toStdString(),old.toLower().toStdString(),weight,remote);
    }
    void apply(QString data,bool remote){
        for(auto line:data.split('\n',Qt::SkipEmptyParts)){
            auto a=line.split('\t');
            if(a.size()==3)learn(a[0],a[2].toInt(),a[1],remote);
        }
    }
    Correction correction(QString text)const{
        if(!engine.bank)return {};
        auto raw=prefixOf(text),p=raw.toLower(),left=text.chopped(raw.size());
        static const QRegularExpression english("^[a-z]{3,}$");
        if(!english.match(p).hasMatch() || raw.mid(1)!=p.mid(1) || (!left.isEmpty()&&!left.back().isSpace()))return {};
        auto hits=engine.rank(historyOf(left),p.toStdString(),1,params());
        if(hits.empty())return {};
        return {QString::fromStdString(hits.front().word),hits.front().score};
    }
    QStringList suggest(QString text)const{
        if(!engine.bank)return {};
        auto raw=prefixOf(text);
        auto hits=engine.rank(historyOf(text.chopped(raw.size())),raw.toLower().toStdString(),0,params());
        QStringList list;
        for(auto &h:hits){
            auto w=QString::fromStdString(h.word);
            w=spelling.value(w,w);
            if(!raw.isEmpty()&&raw.front().isUpper())w[0]=w[0].toUpper();
            list.append(w);
        }
        const auto counts=variants.value(cue(text.chopped(raw.size()),raw));
        auto forms=counts.keys();
        std::sort(forms.begin(),forms.end(),[&](const auto &a,const auto &b){return counts.value(a)>counts.value(b);});
        if(raw.toLower()=="id")forms<<"ID"<<"I'd";
        if(raw.toLower()=="imo")forms<<"IMO"<<"imo";
        forms.append(list);
        forms.removeDuplicates();
        return forms.mid(0,3);
    }
};
