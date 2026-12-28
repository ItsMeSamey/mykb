#pragma once
#include <QtWidgets>
#include <algorithm>
#include <cmath>
#include "correct.h"

inline const QString versionKey="fed1-8082d66f-501ff53b-ed6a7b0d-c1c3e712";
inline QString dataDir() {
    static QString dir=[]{
        QString d=QStandardPaths::writableLocation(QStandardPaths::GenericDataLocation)+"/mykb";
        QDir().mkpath(d,QFileDevice::ReadOwner|QFileDevice::WriteOwner|QFileDevice::ExeOwner);
        return d;
    }();
    return dir;
}
inline QString readFile(QString name,int limit=1200000) {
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
    if(v!=versionKey || rows.size()>36000 || rows.count('\n')>=512) return false;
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
            if(out.size()==512) continue;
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
inline bool near(QString a,QString b) {
    a=a.toLower(); b=b.toLower();
    if(a==b || qMin(a.size(),b.size())<2 || qAbs(a.size()-b.size())>1) return false;
    if(b.size()>a.size()) a.swap(b);
    int i=0;
    while(i<b.size() && a[i]==b[i]) ++i;
    if(a.size()>b.size()) return a.mid(i+1)==b.mid(i);
    return a.mid(i+1)==b.mid(i+1) || (i+1<a.size() && a[i]==b[i+1] && a[i+1]==b[i] && a.mid(i+2)==b.mid(i+2));
}
inline QStringList contextOf(QString s) {
    static QRegularExpression sep("[.!?\\n]"),words(R"([\p{L}]+(?:['’][\p{L}]+)*)");
    QStringList out;
    for(auto m:words.globalMatch(s.section(sep,-1))) out.append(m.captured());
    return out.mid(qMax(0,int(out.size())-3));
}
inline void record(QString text,QString old,bool accepted) {
    auto word=prefixOf(text);
    auto left=text.chopped(word.size());
    if(word.isEmpty() || word.size()>32 || (!left.isEmpty() && !left.back().isSpace())) return;
    auto words=contextOf(text);
    if(words.isEmpty() || words.join(' ').size()>98) return;
    if(!near(old,word) || old.size()>32) old.clear();
    QLockFile lock(eventsFile()+".lock");
    if(!lock.tryLock(30)) return;
    auto lines=readFile(eventsFile()).split('\n',Qt::SkipEmptyParts);
    lines.append(words.join(' ')+"\t"+old+"\t"+QString::number(accepted?3:old.isEmpty()?1:2));
    save(eventsFile(),lines.mid(qMax(0,int(lines.size())-2048)).join('\n'));
}
struct Predictor {
    Verifier net;
    QMap<QString,int> vocab;
    QSet<QString> common;
    QHash<QString,int> book;
    QHash<QString,QString> typos;
    QHash<QString,QHash<QString,int>> rows;
    QHash<QString,QString> spelling;
    QHash<QString,int> weights;
    QHash<QString,QHash<QString,int>> fixes;
    QQueue<QPair<QStringList,QString>> queue;
    int total=0;
    static QStringList keys(const QString &before) {
        auto ctx=contextOf(before.toLower());
        ctx.prepend("^");
        QStringList k{ctx.last()};
        if(ctx.size()>1) k.append(ctx.mid(ctx.size()-2).join(' '));
        return k;
    }
    void learn(QString text,int weight=0,QString typo={},bool peer=false) {
        auto raw=prefixOf(text),w=raw.toLower();
        if(w.isEmpty()) return;
        if(!vocab.contains(w) || raw.mid(1)!=w.mid(1)) spelling[w]=raw;
        if(!peer || !vocab.contains(w)) { ++vocab[w]; ++total; }
        if(!peer) for(auto k:keys(text.chopped(raw.size()))) rows[k][w]+=4;
        common.insert(w);
        if(!weight) return;
        weights[w]=qMin(64,weights.value(w)+weight);
        if(!typo.isEmpty()) fixes[typo.toLower()][w]+=weight;
        if(!peer) {
            queue.enqueue({keys(text.chopped(raw.size())),w});
            if(queue.size()>256) queue.dequeue();
        }
    }
    void seed(QString dir) {
        for(auto line:readFile(dir+"/counts.tsv").split('\n',Qt::SkipEmptyParts)) {
            auto p=line.split('\t');
            if(p.size()!=3) continue;
            int n=p[2].toInt();
            // Compress book frequencies so spoken and personal examples carry weight.
            int prior=qMax(1,qRound(std::sqrt(n)));
            if(p[0]=="*") {book[p[1]]=n-prior;vocab[p[1]]=n;total+=prior;} else rows[p[0]][p[1]]=prior;
        }
        for(auto line:readFile(dir+"/spoken.txt").split('\n',Qt::SkipEmptyParts)) {
            auto cols=line.split(' ');
            if(common.size()<1500)common.insert(cols.first());
            int n=cols.value(1).toInt();vocab[cols.first()]+=n;total+=n;
        }
        for(auto line:readFile(dir+"/typos.txt").split('\n',Qt::SkipEmptyParts))
            typos[line.section(' ',0,0)]=line.section(' ',1);
        net.seed(readFile(dir+"/correct.net"));
        for(auto file:{"/chat.txt","/mixed.txt"}) for(auto line:readFile(dir+file).split('\n',Qt::SkipEmptyParts)) {
            QStringList words;
            for(auto word:line.split(' ')) {words.append(word);learn(words.join(' ')); if(QString(file)=="/mixed.txt") net.mixed.insert(word);}
        }
    }
    void apply(QString data,bool peer) {
        for(auto line:data.split('\n',Qt::SkipEmptyParts)) {
            auto parts=line.split('\t');
            if(parts.size()==3) learn(parts[0],parts[2].toInt(),parts[1],peer);
        }
    }
    Correction correction(QString text) const {
        auto raw=prefixOf(text),p=raw.toLower();
        auto left=text.chopped(raw.size());
        if(net.mixed.contains(p) || raw.mid(1)!=p.mid(1) || (!left.isEmpty() && !left.back().isSpace())) return {};
        auto known=fixes.value(p);
        if(!known.isEmpty()) {
            auto best=std::max_element(known.begin(),known.end());
            return {best.key(),best.value()>=4?1.:0.};
        }
        if(typos.contains(p) && !weights.contains(p)) return {typos.value(p),1.};
        auto fix=net.correct(p,vocab);

        for(auto w:contextOf(left.toLower())) if(net.mixed.contains(w) && w.size()>=3 && vocab.value(w)<100) fix.score=0;
        return fix;
    }
    QStringList suggest(QString text) const {
        auto raw=prefixOf(text),p=raw.toLower();
        QStringList best;
        QList<double> scores;
        const auto corrections=fixes.value(p);
        if(!corrections.isEmpty()) {
            best.append(std::max_element(corrections.begin(),corrections.end()).key());
            scores.append(2);
        }
        QList<QPair<QHash<QString,int>,int>> ctx;
        auto query=keys(text.chopped(raw.size()));
        QHash<QString,double> votes;
        double mass=0;
        for(auto &[past,word]:queue){
            int overlap=0;
            for(auto &key:past) if(query.contains(key)) ++overlap;
            if(!overlap)continue;
            double v=std::exp(2.*overlap);
            votes[word]+=v;mass+=v;
        }
        for(auto k:query) {
            auto row=rows.value(k);
            if(row.isEmpty()) continue;
            int n=row.size();
            for(int x:row) n+=x;
            ctx.append({row,n});
        }
        // Avoid scanning the whole dictionary at every word boundary.
        auto rank=[&](const QString &w,int count) {
            if(best.contains(w)) return;
            double score=double(count-book.value(w))/total;
            for(auto &[row,n]:ctx) score=(score*row.size()+row.value(w))/n;
            if(mass>0) score=.8*score+.2*votes.value(w)/mass;
            score+=std::log1p(weights.value(w))*(p.size()<2?.0003:.002);
            score/=1.+.12*qMax(0,int(w.size()-p.size())-3);
            int i=0;
            while(i<best.size() && (scores[i]>score || (scores[i]==score && best[i]<w))) ++i;
            if(i>=3) return;
            best.insert(i,w);scores.insert(i,score);
            if(best.size()>3) {best.removeLast();scores.removeLast();}
        };
        if(p.size()<2) {
            auto options=common;
            for(auto &[row,n]:ctx) for(auto it=row.cbegin();it!=row.cend();++it) options.insert(it.key());
            for(auto &w:options) if(w.startsWith(p)) rank(w,vocab.value(w));
        } else for(auto it=vocab.lowerBound(p);it!=vocab.end() && it.key().startsWith(p);++it)
            rank(it.key(),it.value());
        auto fix=correction(text);
        if(!fix.word.isEmpty() && !best.contains(fix.word)) best.insert(fix.score>.8 || best.isEmpty()?0:1,fix.word);
        best=best.mid(0,3);
        for(auto &word:best) {
            word=spelling.value(word,word=="i"?"I":word);
            if(!raw.isEmpty() && raw[0].isUpper()) word[0]=word.at(0).toUpper();
        }
        return best;
    }
};
