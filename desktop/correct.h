#pragma once
#include <QtCore>
#include <cmath>
#include "federation.h"

inline const QStringList qwerty={"qwertyuiop","asdfghjkl","zxcvbnm"};
inline QPointF keyPoint(QChar c) {
    for(int i=0;i<3;i++) {
        auto j=qwerty[i].indexOf(c);
        if(j>=0) return {j+(10-qwerty[i].size())*.5,double(i)};
    }
    return {-1,-1};
}
struct Correction { QString word; double score=0; };
struct Verifier {
    QList<QList<double>> layers;
    QSet<QString> mixed;
    Update peer;
    int samples=0;
    QString snapshot() const {
        Update out;
        out.n=samples;
        for(int i=0;i<9;i++) out.values[i]=delta[i];
        return out.encode();
    }
    QList<double> delta=QList<double>(9,0.);
    void seed(const QString &text) {
        for(auto line:text.split('\n',Qt::SkipEmptyParts)) {
            QList<double> values;
            for(auto v:line.split(' ')) values.append(v.toDouble());
            layers.append(values);
        }
    }
    double confidence(QString s,QString w,int count,int other,QList<double> *hidden=nullptr) const {
        if(layers.size()!=3 || s.isEmpty() || w.isEmpty()) return 0;
        int i=0;
        while(i<qMin(s.size(),w.size()) && s[i]==w[i]) i++;
        bool same=s.size()==w.size();
        bool swap=same && i+1<s.size() && s[i]==w[i+1] && s[i+1]==w[i];
        QList<double> x{std::log1p(count)/10,std::log1p(other)/10,qMin(1.,s.size()/10.),double(i)/s.size(),double(swap),
            double(s.size()<w.size()),double(s.size()>w.size()),same && !swap && i<s.size()? QLineF(keyPoint(s[i]),keyPoint(w[i])).length()/8:0,
            double(i>0),double(s.back()==w.back()),double(w.contains('\'')),0.};
        for(auto &layer:layers) {
            int n=layer.size()/(x.size()+1);
            if(n==0) return 0;
            if(n==1 && x.size()==8) {
                x.append(1.);
                double norm=0,base=0;
                for(int i=0;i<9;++i) {norm+=x[i]*x[i];base+=x[i]*layer[i];}
                norm=sqrt(norm);
                for(int i=0;i<9;++i) {x[i]/=norm;base+=x[i]*(hidden?delta[i]:peer.merge(delta[i],samples,i));}
                if(hidden) *hidden=x;
                return 1/(1+std::exp(-base));
            }
            QList<double> y;
            for(int j=0;j<n;j++) {
                double v=layer[n*x.size()+j];
                for(int i=0;i<x.size();i++) v+=layer[j*x.size()+i]*x[i];
                y.append(n>1?qMax(0.,v):v);
            }
            x=y;
        }
        return 1/(1+std::exp(-x[0]));
    }
    void train(QString s,QString w,int count,int rival,bool yes) {
        QList<double> h;
        double step=.18*(double(yes)-confidence(s,w,count,rival,&h));
        samples=qMin(256,samples+1);
        for(int i=0;i<h.size();++i) delta[i]=qBound(-.18,.997*delta[i]+step*h[i],.18);
    }
    Correction correct(QString s,const QMap<QString,int>& vocab) const {
        if(s.size()<3 || s.size()>18 || mixed.contains(s) || vocab.contains(s)) return {};
        QSet<QString> candidates;
        auto add=[&](const QString &w) {if(vocab.contains(w)) candidates.insert(w);};
        for(int i=0;i<=s.size();i++) {
            auto a=s.left(i),b=s.mid(i);
            if(!b.isEmpty()) add(a+b.mid(1));
            if(b.size()>1) add(a+b[1]+b[0]+b.mid(2));
            for(auto c:QString("abcdefghijklmnopqrstuvwxyz'")) {
                add(a+c+b);
                if(!b.isEmpty() && (c=='\'' || QLineF(keyPoint(c),keyPoint(b.front())).length()<1.9)) add(a+c+b.mid(1));
            }
        }
        auto list=candidates.values();
        std::sort(list.begin(),list.end(),[&](auto a,auto b){return vocab.value(a)==vocab.value(b)?a<b:vocab.value(a)>vocab.value(b);});
        Correction best;
        double second=0;
        for(auto w:list.mid(0,3)) {
            double score=confidence(s,w,vocab.value(w),vocab.value(list.value(w==list.first()?1:0)));
            if(score>best.score) {second=best.score;best={w,score};}
            else second=qMax(second,score);
        }
        if(best.score-second<=.25 || vocab.value(best.word)<20 || s.size()<4) best.score=0;
        return best;
    }
};
