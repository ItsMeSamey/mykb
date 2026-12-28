#pragma once
#include "predict.h"
#include <array>

using Trace=QList<QPointF>;
using Shape=std::array<QPointF,16>;
using Features=std::array<double,6>;
inline Shape resample(const Trace &points) {
    QVector<double> distance(points.size());
    for(int i=1;i<points.size();i++) distance[i]=distance[i-1]+QLineF(points[i-1],points[i]).length();
    Shape shape;
    int j=1;
    for(int i=0;i<16;i++) {
        double at=distance.back()*i/15;
        while(j<points.size()-1 && distance[j]<=at) ++j;
        shape[i]=points[j-1]+(points[j]-points[j-1])*((at-distance[j-1])/qMax(.00001,distance[j]-distance[j-1]));
    }
    return shape;
}
struct Gesture {
    QString word;
    Features x;
    double score;
};
struct Glide {
    QHash<QString,Shape> shapes;
    Features coef{},delta{};
    void add(const QString &word) {
        if(word.size()<2 || word.size()>18 || shapes.contains(word)) return;
        Trace pts;
        for(auto c:word) {
            auto p=keyPoint(c);
            if(p.x()<0) return;
            if(pts.isEmpty() || pts.back()!=p) pts.append(p);
        }
        if(pts.size()>=2) shapes.insert(word,resample(pts));
    }
    void init(QString assets,const Predictor &model) {
        auto s=readFile(assets+"/swipe.tsv").trimmed().split(' ');
        QSettings settings(dataDir()+"/settings.ini",QSettings::IniFormat);
        for(int i=0;i<6;i++) {
            coef[i]=s.value(i).toDouble();
            delta[i]=settings.value("swipe/"+QString::number(i)).toDouble();
        }
        for(auto it=model.vocab.cbegin();it!=model.vocab.cend();++it) add(it.key());
    }
    void adapt(const Gesture &preferred,const Gesture &other) {
        QSettings settings(dataDir()+"/settings.ini",QSettings::IniFormat);
        double step=.045/(1+std::exp(preferred.score-other.score));
        for(int i=0;i<6;i++) {
            delta[i]=qBound(-.5,delta[i]*.998+step*(preferred.x[i]-other.x[i]),.5);
            settings.setValue("swipe/"+QString::number(i),delta[i]);
        }
    }
    QList<Gesture> decode(const Trace &points,const Predictor &model) const {
        QList<Gesture> best;
        if(points.size()<2) return best;
        auto sample=resample(points);
        for(auto it=shapes.cbegin();it!=shapes.cend();++it) {
            auto &path=it.value();
            auto sq=[](QPointF p){return QPointF::dotProduct(p,p);};
            double first=sq(sample.front()-path.front()),last=sq(sample.back()-path.back());
            if(first+last>6) continue;
            double sum=0,worst=0,diff=0;
            for(int i=0;i<16;i++) {
                double d=sq(path[i]-sample[i]);
                sum+=d;worst=qMax(worst,d);
                if(i) diff+=sq(path[i]-sample[i]-path[i-1]+sample[i-1]);
            }
            Features x{sqrt(first),sqrt(last),sqrt(sum/16),sqrt(worst),sqrt(diff/15),std::log1p(model.vocab.value(it.key()))};
            double score=std::log1p(model.weights.value(it.key()));
            for(int i=0;i<6;i++) score+=(coef[i]+delta[i])*x[i];
            if(best.size()==3 && score<=best.last().score) continue;
            best.append(Gesture{it.key(),x,score});
            std::sort(best.begin(),best.end(),[](auto &a,auto &b){return a.score>b.score;});
            if(best.size()>3) best.removeLast();
        }
        return best;
    }
};
