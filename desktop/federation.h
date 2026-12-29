#pragma once
#include <QtCore>
#include <cmath>

// Peer parameters affect inference only. Never send a merged vector back.
struct Update {
    int n=0,k=0;
    QList<double> values=QList<double>(79,0.);
    QString encode() const {
        QStringList parts{QString::number(n),QString::number(k)};
        for(double v:values) parts.append(QString::number(v,'g',15));
        return parts.join(' ');
    }
    static std::optional<Update> parse(QString s) {
        if(s.size()>3072) return {};
        auto a=s.split(' ');
        if(a.size()!=81) return {};
        Update out;
        bool ok=false;
        out.n=a[0].toInt(&ok);
        if(!ok || out.n<0 || out.n>256) return {};
        out.k=a[1].toInt(&ok);
        if(!ok || out.k<0 || out.k>256) return {};
        for(int i=0;i<79;i++){
            auto v=a[i+2].toDouble(&ok);
            if(!ok || !std::isfinite(v) || std::abs(v)>(i<9?(out.n?.18:0):((i<15?out.k:out.n)?.5:0))) return {};
            out.values[i]=v;
        }
        return out;
    }
    double merge(double local,int count,int i) const {
        int other=i>=9 && i<15?k:n;
        return other?local+(values[i]-local)*other/(other+qBound(0,count,256)):local;
    }
    template<class Settings> static Update local(Settings &settings,QString id="batch1-06b71c5e26474955"){
        auto key=[&](QString k){return id=="batch1-06b71c5e26474955"?k:"model/"+id+"/"+k;};
        Update result=parse(settings.value(key("trained")).toString()).value_or(Update{});
        result.k=settings.value(key("swipeCount")).toInt();
        for(int i=0;i<6;i++) result.values[i+9]=settings.value(key("swipe/"+QString::number(i))).toDouble();
        return result;
    }
};
