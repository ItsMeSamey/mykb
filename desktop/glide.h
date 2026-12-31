#pragma once
#include "training_publication.h"
struct Trace:QList<QPointF>{
    QList<qint64> times;
    void point(QPointF p,qint64 ms){append(p);times.append(ms);}
};
using Features=std::array<double,6>;
inline kb::Trace resample(const Trace &p){
    kb::Trace t{};
    bool timed=p.times.size()==p.size() && p.times.last()>p.times.first();
    auto duration=timed?p.times.last()-p.times.first():80*(p.size()-1);
    // Coalesced events may share either endpoint timestamp.
    t[0]=p.first().x();t[32]=p.first().y();
    t[31]=p.last().x();t[63]=p.last().y();
    int j=0;
    for(int i=1;i<31;i++){
        double at=(p.size()-1)*i/31.;
        if(timed){
            double target=i*double(duration)/31.;
            while(j+2<p.size() && p.times[j+1]-p.times.first()<=target)j++;
            at=j+qBound(0.,(target-(p.times[j]-p.times.first()))/qMax<qint64>(1,p.times[j+1]-p.times[j]),1.);
        } else j=qMin(int(p.size())-2,int(at));
        auto v=p[j]+(p[j+1]-p[j])*(at-j);
        t[i]=v.x();t[i+32]=v.y();
    }
    t[64]=duration/1000.f;
    return t;
}
struct Gesture {QString word;Features x;double score;};
struct Glide {
    Features delta{};
    bool ready=false;
    mutable kb::Engine engine;
    mutable QStringList repairs;
    template<class Settings> void initWith(Settings &settings,QString id=batches::active()){
        for(int i=0;i<6;i++)delta[i]=settings.value(batches::setting(id,"swipe/"+QString::number(i))).toDouble();
        ready=true;
    }
    void init(QString,const Predictor &model){
        QSettings settings(dataDir()+"/settings.ini",QSettings::IniFormat);
        initWith(settings,batches::forEngine(model.engine));
    }
    template<class Settings> void adaptWith(const Gesture &preferred,const Gesture &other,const Trace &points,Settings &settings,TrainingPublication *publication=nullptr) {
        if(points.size()<2 || preferred.word==other.word)return;
        auto t=resample(points);
        if(publication){
            auto sample=engine.bank?engine.evidence("",preferred.word.toStdString(),other.word.toStdString(),3,&t):std::string{};
            publication->swipe(preferred.word,other.word,t,engine.bank?batches::forEngine(engine):QString{},std::move(sample));
        }else{
            archive::swipe(preferred.word,other.word,t);
            if(engine.bank)batches::enqueue(engine.evidence("",preferred.word.toStdString(),other.word.toStdString(),3,&t),batches::forEngine(engine));
        }
        QStringList pair{preferred.word,other.word};
        for(float v:resample(points))pair.append(QString::number(v));
        auto rows=settings.value("gesturePairs").toStringList();
        rows.append(pair.join('\t'));
        settings.setValue("gesturePairs",rows.mid(qMax(0,rows.size()-256)));
        settings.setValue(batches::setting(batches::forEngine(engine),"swipeCount"),qMin(256,rows.size()));
        double step=.045/(1+std::exp(preferred.score-other.score));
        for(int i=0;i<6;i++) {
            delta[i]=qBound(-.5,delta[i]*.998+step*(preferred.x[i]-other.x[i]),.5);
            settings.setValue(batches::setting(batches::forEngine(engine),"swipe/"+QString::number(i)),delta[i]);
        }
    }
    void adapt(const Gesture &preferred,const Gesture &other,const Trace &points){
        QSettings settings(dataDir()+"/settings.ini",QSettings::IniFormat);
        adaptWith(preferred,other,points,settings);
    }
    template<class Settings> QList<Gesture> decodeWith(const Trace &points,const Predictor &model,Settings &settings,QString only={}) const {
        QList<Gesture> best;
        if(points.size()<2 || !model.engine.bank)return best;
        auto d=model.params();
        const int count=settings.value(batches::setting(batches::forEngine(model.engine),"swipeCount")).toInt();
        for(int i=0;i<6;i++)d[i+9]=model.peer.merge(delta[i],count,9+i);
        auto rows=settings.value("gesturePairs").toStringList();
        if(engine.bank!=model.engine.bank || engine.shared!=model.engine.shared || rows!=repairs || engine.learned.size()!=model.engine.learned.size() || !engine.bank){
            engine=model.engine;repairs=rows;
            for(auto &s:rows){
                auto a=s.split('\t');
                if(a.size()!=67)continue;
                kb::Trace t;
                for(int i=0;i<65;i++)t[i]=a[i+2].toFloat();
                engine.repair(t,a[0].toStdString(),a[1].toStdString());
            }
        }
        for(auto &h:engine.rank({},"",2,d,resample(points),only.toStdString())){
            Features x;
            std::copy(h.x.begin(),h.x.end(),x.begin());
            best.append({QString::fromStdString(h.word),x,h.score});
        }
        return best;
    }
    QList<Gesture> decode(const Trace &points,const Predictor &model,QString only={})const{
        QSettings settings(dataDir()+"/settings.ini",QSettings::IniFormat);
        return decodeWith(points,model,settings,only);
    }
};
struct SwipeRepair {
    struct Attempt {Trace path;Gesture bad;};
    QList<Attempt> attempts;
    QString left;
    void start(const Trace &p,const QString &anchor,const Gesture &g){
        if(left!=anchor.right(80))attempts.clear();
        left=anchor.right(80);attempts.append(Attempt{p,g});
    }
    bool matches(const QString &text) const {
        return !attempts.isEmpty() && text.chopped(prefixOf(text).size()).right(80)==left;
    }
    template<class Settings> void learnWith(const QString &text,Glide &glide,const Predictor &model,Settings &settings,TrainingPublication *publication=nullptr){
        auto word=prefixOf(text).toLower();
        if(word.isEmpty())return;
        if(matches(text))for(const auto &attempt:std::as_const(attempts)){
            if(word==attempt.bad.word)continue;
            auto target=glide.decodeWith(attempt.path,model,settings,word);
            if(!target.isEmpty())glide.adaptWith(target.first(),attempt.bad,attempt.path,settings,publication);
        }
        attempts.clear();
    }
    void learn(const QString &text,Glide &glide,const Predictor &model){
        QSettings settings(dataDir()+"/settings.ini",QSettings::IniFormat);
        learnWith(text,glide,model,settings);
    }
};
