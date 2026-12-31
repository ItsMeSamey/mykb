#pragma once
#include "predict.h"
#include <chrono>
#include <condition_variable>
#include <cstdio>
#include <deque>
#include <functional>
#include <mutex>
#include <thread>
#include <variant>
#include <optional>
#include <cstdlib>

// One sleeping FIFO owner. Only immutable prepared data enters production
// jobs; no predictor, Wayland, GUI or preferences object crosses threads.
class TrainingPublication {
    struct Word { PreparedWordRecord record; };
    struct Feedback { QString modelId;std::string sample;QByteArray row; };
    struct Swipe { QString word,rejected,modelId;kb::Trace trace;std::string sample; };
    using Job=std::variant<Word,Feedback,Swipe>;
    static constexpr size_t Capacity=256;
    std::mutex mutex;
    std::condition_variable wake;
    std::deque<Job> queue;
    size_t accepted=0,retired=0,rejected=0,reportedRejected=0;
    unsigned reportedFailures=0;
    bool stopping=false,done=false;
    std::thread worker;
    unsigned execute(const Word &w){return publishRecord(w.record);}
    unsigned execute(const Feedback &f){
        unsigned failure=!f.sample.empty()&&!batches::enqueue(f.sample,f.modelId)?8:0;
        if(!archive::append("desktop",f.row))failure|=2;
        return failure;
    }
    unsigned execute(const Swipe &s){
        unsigned failure=archive::swipe(s.word,s.rejected,s.trace)?0:2;
        if(!s.sample.empty()&&!batches::enqueue(s.sample,s.modelId))failure|=8;
        return failure;
    }
    void reportFailures(unsigned failure){
        // Existing bounded best-effort publication is unchanged. Report each
        // failed stage once per worker lifetime, without personal text.
        const unsigned first=failure&~reportedFailures;
        reportedFailures|=failure;
        if(first&1)std::fputs("Keyboard training event lock unavailable within 30ms\n",stderr);
        if(first&2)std::fputs("Keyboard training SQLite archive append failed\n",stderr);
        if(first&4)std::fputs("Keyboard training rolling event file atomic save failed\n",stderr);
        if(first&8)std::fputs("Keyboard training batch publication failed\n",stderr);
    }
    bool submit(Job job){
        std::lock_guard lock(mutex);
        if(stopping || queue.size()>=Capacity){++rejected;wake.notify_one();return false;}
        queue.push_back(std::move(job));++accepted;
        wake.notify_one();
        return true;
    }
    void run(){
        for(;;){
            std::optional<Job> job;
            size_t rejectedNow=0;
            {
                std::unique_lock lock(mutex);
                wake.wait(lock,[&]{return stopping||!queue.empty()||reportedRejected!=rejected;});
                rejectedNow=rejected-reportedRejected;reportedRejected=rejected;
                if(!queue.empty()){job.emplace(std::move(queue.front()));queue.pop_front();}
                else if(stopping&&!rejectedNow){done=true;wake.notify_all();return;}
            }
            if(rejectedNow)std::fprintf(stderr,"Keyboard training publication queue rejected %zu further jobs\n",rejectedNow);
            if(job){
                reportFailures(std::visit([this](const auto &entry){return execute(entry);},*job));
                {std::lock_guard lock(mutex);++retired;}
            }
        }
    }
public:
    struct Result {size_t accepted,retired,rejected;bool done;};
    TrainingPublication():worker([this]{run();}){}
    ~TrainingPublication(){
        if(worker.joinable()){
            auto r=finish();
            if(!r.done){
                std::fprintf(stderr,"Keyboard training queue retired %zu/%zu accepted jobs, rejected %zu\n",r.retired,r.accepted,r.rejected);
                std::_Exit(5);
            }
        }
    }
    bool word(PreparedWordRecord record){return !record||submit(Word{std::move(record)});}
    bool feedback(QString id,std::string sample,QByteArray row){
        return submit(Feedback{std::move(id),std::move(sample),std::move(row)});
    }
    bool swipe(QString word,QString rejected,kb::Trace trace,QString id={},std::string sample={}){
        return submit(Swipe{std::move(word),std::move(rejected),std::move(id),trace,std::move(sample)});
    }
    void beginFinish(){
        std::lock_guard lock(mutex);stopping=true;wake.notify_all();
    }
    Result finishUntil(std::chrono::steady_clock::time_point deadline){
        beginFinish();
        std::unique_lock lock(mutex);
        wake.wait_until(lock,deadline,[&]{return done;});
        Result result{accepted,retired,rejected,done};
        lock.unlock();
        if(result.done&&worker.joinable())worker.join();
        return result;
    }
    Result finish(){return finishUntil(std::chrono::steady_clock::now()+std::chrono::milliseconds(1500));}
};
