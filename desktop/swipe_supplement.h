#pragma once
#include "frozen_c_qt.h"
#include "../engine/supplement.hpp"

// UI owns tickets and delivery. The pool owns a single serial inference lane.
// Neither model loading nor a C query occupies the compositor event loop.
class SwipeSupplement final:public QObject {
    using Candidate=keyboardModels::frozen::Candidate;
    QThreadPool pool;
    std::shared_ptr<Candidate> loaded;
    std::atomic<quint64> serial{0};
    bool opening=false;
public:
    SwipeSupplement(){pool.setMaxThreadCount(1);}
    ~SwipeSupplement(){invalidate();pool.waitForDone();}
    void warm(std::function<std::unique_ptr<Candidate>()> open=keyboardModels::frozen::official){
        if(loaded||opening)return;
        opening=true;
        pool.start([this,open=std::move(open)]{
            std::shared_ptr<Candidate> owner=open();
            QMetaObject::invokeMethod(this,[this,owner]{
                opening=false;
                loaded=owner;
                if(loaded)qInfo()<<"Verified swipe supplement"<<keyboardModels::frozen::identity;
                else qWarning()<<"Supplement unavailable or unverified";
            },Qt::QueuedConnection);
        });
    }
    bool ready()const{return bool(loaded);}
    void invalidate(){
        auto previous=serial.fetch_add(1);
        if(loaded&&previous)loaded->cancel(previous);
        if(!opening)pool.clear();
    }
    void submit(kb::Trace trace,std::function<void(QString)> publish){
        invalidate();
        if(!loaded)return;
        const auto ticket=serial.load();
        pool.start([this,owner=loaded,ticket,trace,publish=std::move(publish)]{
            if(ticket!=serial.load())return;
            auto result=owner->query(ticket,keyboardModels::frozen::Head::Gesture,"",{},&trace);
            if(!result||!result->supported||result->ticket!=ticket||result->hits.size()!=3)return;
            auto word=result->hits.first().word;
            QMetaObject::invokeMethod(this,[this,ticket,word,publish]{
                if(serial.load()==ticket)publish(word);
            },Qt::QueuedConnection);
        });
    }
};
