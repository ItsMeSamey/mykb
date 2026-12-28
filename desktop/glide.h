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
    Verifier gesture;
    double neural(std::array<double,16> x) const {
        int inputs=12;
        for(auto &layer:gesture.layers) {
            int outputs=layer.size()/(inputs+1);
            if(outputs<1 || outputs>16) return 0;
            std::array<double,16> next{};
            for(int j=0;j<outputs;j++) {
                double z=layer[inputs*outputs+j];
                for(int k=0;k<inputs;k++) z+=x[k]*layer[k*outputs+j];
                next[j]=outputs==1?z:qMax(0.,z);
            }
            inputs=outputs;x=next;
        }
        return x[0];
    }
    void add(const QString &word) {
        if(word.size()<2 || word.size()>32 || shapes.contains(word)) return;
        Trace pts;
        for(auto c:word) {
            auto p=keyPoint(c);
            if(p.x()<0) return;
            if(pts.isEmpty() || pts.back()!=p) pts.append(p);
        }
        if(pts.size()>=2) shapes.insert(word,resample(pts));
    }
    void init(QString assets,const Predictor &model) {
        gesture.seed(readFile(assets+"/gesture.net"));
        auto s=readFile(assets+"/swipe.tsv").trimmed().split(' ');
        QSettings settings(dataDir()+"/settings.ini",QSettings::IniFormat);
        for(int i=0;i<6;i++) {
            coef[i]=s.value(i).toDouble();
            delta[i]=settings.value("swipe/"+QString::number(i)).toDouble();
        }
        for(auto it=model.vocab.cbegin();it!=model.vocab.cend();++it) add(it.key());
    }
    void adapt(const Gesture &preferred,const Gesture &other,const Trace &points) {
        if(points.size()<2 || preferred.word==other.word)return;
        QSettings settings(dataDir()+"/settings.ini",QSettings::IniFormat);
        QStringList pair{preferred.word,other.word};
        for(int i=0;i<6;i++) pair.append(QString::number(preferred.x[i]-other.x[i]));
        for(auto p:resample(points))pair<<QString::number(qRound(p.x()*8))<<QString::number(qRound(p.y()*8));
        auto rows=settings.value("gesturePairs").toStringList();
        rows.append(pair.join('\t'));
        settings.setValue("gesturePairs",rows.mid(qMax(0,rows.size()-256)));
        settings.setValue("swipeCount",qMin(256,rows.size()));
        double step=.045/(1+std::exp(preferred.score-other.score));
        for(int i=0;i<6;i++) {
            delta[i]=qBound(-.5,delta[i]*.998+step*(preferred.x[i]-other.x[i]),.5);
            settings.setValue("swipe/"+QString::number(i),delta[i]);
        }
    }
    QList<Gesture> decode(const Trace &points,const Predictor &model,QString only={}) const {
        QList<Gesture> best;
        if(points.size()<2) return best;
        QSettings settings(dataDir()+"/settings.ini",QSettings::IniFormat);
        auto adjusted=delta;
        for(int i=0;i<6;i++) adjusted[i]=model.net.peer.merge(delta[i],settings.value("swipeCount").toInt(),9+i);
        auto sample=resample(points);
        auto it=only.isEmpty()?shapes.cbegin():shapes.constFind(only);
        for(;it!=shapes.cend();++it) {
            if(!only.isEmpty() && it.key()!=only) break;
            auto &path=it.value();
            auto sq=[](QPointF p){return QPointF::dotProduct(p,p);};
            double first=sq(sample.front()-path.front()),last=sq(sample.back()-path.back());
            if(only.isEmpty() && first+last>16) continue;
            double sum=0,worst=0,diff=0,start=0,mid=0,end=0,dy=0;
            for(int i=0;i<16;i++) {
                double d=sq(path[i]-sample[i]);
                sum+=d;if(only.isEmpty() && sum>64)break;worst=qMax(worst,d);
                dy+=path[i].y()-sample[i].y();
                if(i>=2 && i<6) start+=d;
                if(i>=6 && i<10) mid+=d;
                if(i>=10 && i<14) end+=d;
                if(i) diff+=sq(path[i]-sample[i]-path[i-1]+sample[i-1]);
            }
            if(only.isEmpty() && sum>64) continue;
            Features x{sqrt(first),sqrt(last),sqrt(sum/16),sqrt(worst),sqrt(diff/15),std::log1p(model.vocab.value(it.key()))};
            double score=std::log1p(model.weights.value(it.key()));
            for(int i=0;i<6;i++) score+=(coef[i]+adjusted[i])*x[i];
            score+=neural({x[0],x[1],x[2],x[3],x[4],x[5],sqrt(start/4),sqrt(mid/4),sqrt(end/4),
                qAbs(path[0].x()-sample[0].x()),qAbs(path[15].x()-sample[15].x()),qAbs(dy/16)});
            if(best.size()==3 && score<=best.last().score) continue;
            best.append(Gesture{it.key(),x,score});
            std::sort(best.begin(),best.end(),[](auto &a,auto &b){return a.score>b.score;});
            if(best.size()>3) best.removeLast();
        }
        if(best.isEmpty() || !only.isEmpty())return best;
        auto rows=settings.value("gesturePairs").toStringList();
        for(auto i=rows.crbegin();i!=rows.crend();++i){
            const auto row=i->split('\t');
            if(row.size()!=40 || (best.first().word!=row[0] && best.first().word!=row[1]))continue;
            double error=0;
            for(int j=0;j<16;j++){
                QPointF d=sample[j]-QPointF(row[8+j*2].toDouble()/8,row[9+j*2].toDouble()/8);
                error+=QPointF::dotProduct(d,d);
            }
            if(error>16*.32*.32)continue;
            if(best.first().word==row[0])break;
            const auto preferred=decode(points,model,row[0]);
            if(preferred.isEmpty())continue;
            best.removeIf([&](const Gesture &g){return g.word==row[0];});
            best.prepend(preferred.first());
            return best.mid(0,3);
        }
        return best;
    }
};
struct SwipeRepair {
    Trace path;
    QString left;
    Gesture bad;
    QElapsedTimer time;
    void start(const Trace &p,const QString &anchor,const Gesture &g){
        path=p;left=anchor.right(80);bad=g;time.start();
    }
    bool matches(const QString &text) const {
        return !path.isEmpty() && time.elapsed()<20000 && text.chopped(prefixOf(text).size()).right(80)==left;
    }
    void learn(const QString &text,Glide &glide,const Predictor &model){
        auto word=prefixOf(text).toLower();
        if(matches(text) && word!=bad.word && word.size()>=2){
            glide.add(word);
            auto target=glide.decode(path,model,word);
            if(!target.isEmpty())glide.adapt(target.first(),bad,path);
        }
        path.clear();
    }
};
