#pragma once
#include <QtCore>

// mywm commits by replacing index.json. Never write through a blob reference.
struct History {
    QString dir;
    QList<qint64> ids;
    qint64 active=0;
    bool available=false;
    QByteArray cached;
    QStringList items;
    QString current;
    int page=-1;
    static qint64 id(QJsonValue v) {
        auto a=v.toArray();
        return a.size()==2 && a[1].isBool() && !a[1].toBool() ? a[0].toInteger(-1) : -1;
    }
    QString read(qint64 key) const {
        if(key<0) return {};
        QFile f(dir+"/"+QString::number(key)+".blob");
        QFileInfo info(f);
        if(info.isSymLink() || !info.isFile() || info.size()>8192 || !f.open(QFile::ReadOnly)) return {};
        auto b=f.read(8193);
        auto t=QString::fromUtf8(b);
        if(t.size()>2048 || t.contains(QChar(0)) || t.toUtf8()!=b) return {};
        return t;
    }
    QString filter;
    bool refresh(int requested,QString query={}) {
        QFile f(dir+"/index.json");
        auto data=f.open(QFile::ReadOnly) ? f.read(8000000) : QByteArray();
        if(available && cached==data && page==requested && filter==query) return false;
        filter=query;
        cached=data;
        auto doc=QJsonDocument::fromJson(data);
        auto entries=doc.isArray()?doc.array():doc.object()["history"].toArray();
        available=doc.isArray() || doc.object()["history"].isArray();
        active=id(doc.isArray() ? entries.at(0) : doc.object()["current"]);
        ids.clear();
        for(auto v:entries) if(auto k=id(v);k>=0 && (filter.isEmpty() || read(k).contains(filter,Qt::CaseInsensitive))) ids.append(k);
        page=qBound(0,requested,qMax(0,(int(ids.size())-1)/12));
        current=read(active);
        items.clear();
        for(auto k:ids.mid(page*12,12)) {
            auto s=read(k);
            if(!s.isEmpty()) items.append(s);
        }
        if(page==0 && current.contains(filter,Qt::CaseInsensitive) && !current.isEmpty() && !items.contains(current)) items.prepend(current);
        return true;
    }
    bool more() const {return (page+1)*12<ids.size();}
};
