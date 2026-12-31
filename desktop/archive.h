#pragma once
#include <sqlite3.h>
namespace archive {
inline QString path(){return dataDir()+"/training.sqlite";}
// Separate from the rolling inference cache. SQLite serializes concurrent
// provider and sync writers. The unique transfer token makes retries cheap.
inline bool append(const char *kind,const QByteArray &bytes,const QString &token={}){
    if(bytes.isEmpty() || bytes.size()>1048576)return false;
    sqlite3 *db=nullptr;
    int rc=sqlite3_open(QFile::encodeName(path()).constData(),&db);
    std::unique_ptr<sqlite3,decltype(&sqlite3_close)> owner(db,sqlite3_close);
    if(rc!=SQLITE_OK)return false;
    QFile::setPermissions(path(),QFileDevice::ReadOwner|QFileDevice::WriteOwner);
    sqlite3_busy_timeout(db,100);
    auto exec=[&](const char *sql){return sqlite3_exec(db,sql,nullptr,nullptr,nullptr)==SQLITE_OK;};
    if(!exec("PRAGMA page_size=4096; PRAGMA max_page_count=4194304;"
             "CREATE TABLE IF NOT EXISTS history(id INTEGER PRIMARY KEY,kind TEXT NOT NULL,token TEXT UNIQUE,payload BLOB NOT NULL);"))return false;
    auto compressed=qCompress(bytes,3);
    auto id=token.toUtf8();
    for(int attempt=0;attempt<2;attempt++){
        sqlite3_stmt *insert=nullptr;
        if(sqlite3_prepare_v2(db,"INSERT OR IGNORE INTO history(kind,token,payload) VALUES(?,?,?)",-1,&insert,nullptr)!=SQLITE_OK)return false;
        sqlite3_bind_text(insert,1,kind,-1,SQLITE_STATIC);
        if(!id.isEmpty())sqlite3_bind_text(insert,2,id.constData(),id.size(),SQLITE_STATIC);
        sqlite3_bind_blob(insert,3,compressed.constData(),compressed.size(),SQLITE_STATIC);
        rc=sqlite3_step(insert);
        sqlite3_finalize(insert);
        if(rc==SQLITE_DONE)return true;
        if(rc!=SQLITE_FULL || attempt || !exec("DELETE FROM history WHERE id IN (SELECT id FROM history ORDER BY id LIMIT 4096)"))break;
    }
    return false;
}
inline bool swipe(QString word,QString rejected,const kb::Trace &trace){
    QStringList points;
    for(float v:trace)points<<QString::number(qRound(v*1000));
    return append("desktop",("swipe\t"+word+"\t"+rejected+"\t"+points.join(' ')).toUtf8());
}
inline void migrate(){
    QSettings prefs(dataDir()+"/settings.ini",QSettings::IniFormat);
    if(prefs.value("archived30").toBool())return;
    QStringList rows;
    for(auto s:readFile(eventsFile()).split('\n',Qt::SkipEmptyParts))rows<<"word\t"+s;
    for(auto s:prefs.value("feedback").toStringList())rows<<"feedback\t"+s;
    for(auto s:prefs.value("gesturePairs").toStringList()){
        auto a=s.split('\t');
        if(a.size()!=67)continue;
        QStringList points;
        for(int i=2;i<67;i++)points<<QString::number(qRound(a[i].toDouble()*1000));
        rows<<"swipe\t"+a[0]+"\t"+a[1]+"\t"+points.join(' ');
    }
    if(rows.isEmpty() || append("desktop",rows.join('\n').toUtf8(),"initial-dc"))prefs.setValue("archived30",true);
}
}
