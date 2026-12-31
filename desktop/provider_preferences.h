#pragma once
#include <QtCore>
#include <cerrno>
#include <chrono>
#include <condition_variable>
#include <cstdio>
#include <cstdlib>
#include <functional>
#include <memory>
#include <mutex>
#include <optional>
#include <sys/stat.h>
#include <thread>

// Only the persistence worker opens QSettings. The input thread sees the
// last disk snapshot overlaid with in-flight and newer local writes.
class ProviderPreferences {
    using Map=QVariantMap;
    struct State {
        explicit State(QString file):path(std::move(file)){}
        const QString path;
        std::mutex mutex;
        std::condition_variable wake;
        Map snapshot,inflight,pending;
        QObject *receiver=nullptr;
        std::function<void()> changed;
        bool refresh=true,ready=false,stopping=false,done=false;
        bool writeFailed=false,overflow=false,notification=false;
    };
    static constexpr qsizetype MaxPendingKeys=4096;
    static void report(const char *message){
        std::fputs(message,stderr);std::fputc('\n',stderr);std::fflush(stderr);
    }
    std::shared_ptr<State> state;
    std::thread worker;

    static const QVariant *find(const State &s,const QString &key){
        for(auto values:{&s.pending,&s.inflight,&s.snapshot}){
            auto it=values->constFind(key);
            if(it!=values->cend())return &it.value();
        }
        return nullptr;
    }
    struct Stamp {
        bool present=false;
        dev_t dev{};ino_t ino{};off_t bytes{};
        time_t modified{},changed{};long modifiedNs{},changedNs{};
        bool operator==(const Stamp&)const=default;
    };
    static std::optional<Stamp> stamp(const QString &path){
        struct stat st;
        if(stat(QFile::encodeName(path).constData(),&st)<0)
            return errno==ENOENT?std::optional(Stamp{}):std::nullopt;
        return Stamp{true,st.st_dev,st.st_ino,st.st_size,st.st_mtim.tv_sec,st.st_ctim.tv_sec,
                     st.st_mtim.tv_nsec,st.st_ctim.tv_nsec};
    }
    static void run(const std::shared_ptr<State> &s){
        std::optional<Stamp> known;
        for(;;){
            Map batch;
            {
                std::unique_lock lock(s->mutex);
                s->wake.wait(lock,[&]{return s->stopping || s->refresh ||
                                             (!s->writeFailed && !s->pending.isEmpty());});
                if(s->stopping && s->pending.isEmpty()){
                    s->done=true;s->wake.notify_all();return;
                }
                s->refresh=false;
                batch.swap(s->pending);
                s->inflight=batch;
            }
            // Neither the mutex nor any Wayland/Qt GUI object is held
            // while QSettings waits for another process's file lock.
            Map snapshot;
            bool ok=true;
            const auto before=stamp(s->path);
            const bool unchanged=batch.isEmpty() && known && before==known;
            if(!unchanged){
                QSettings disk(s->path,QSettings::IniFormat);
                (void)disk.allKeys();
                if(disk.status()==QSettings::NoError)
                    for(auto it=batch.cbegin();it!=batch.cend();++it)
                        if(!disk.contains(it.key()) || disk.value(it.key())!=it.value())
                            disk.setValue(it.key(),it.value());
                disk.sync();
                ok=disk.status()==QSettings::NoError;
                if(ok)for(const auto &key:disk.allKeys())snapshot.insert(key,disk.value(key));
            }
            // Do not associate a snapshot with a file replaced during the
            // read or by our own write. The next refresh must read again.
            if(!unchanged){
                auto after=stamp(s->path);
                known=ok && before && after==before?after:std::nullopt;
            }
            QObject *receiver=nullptr;
            bool firstFailure=false,done=false;
            {
                std::lock_guard lock(s->mutex);
                if(ok){
                    bool changed=!unchanged && snapshot!=s->snapshot;
                    if(!unchanged)s->snapshot=std::move(snapshot);
                    s->writeFailed=false;
                    if(changed && !s->stopping && s->receiver && !s->notification){
                        s->notification=true;receiver=s->receiver;
                    }
                }else{
                    // Preserve any newer local value for the same key.
                    for(auto it=batch.cbegin();it!=batch.cend();++it)
                        if(!s->pending.contains(it.key()))s->pending.insert(it.key(),it.value());
                    firstFailure=!s->writeFailed;
                    s->writeFailed=true;
                }
                s->inflight.clear();
                s->ready=true;
                if(s->stopping && (!ok || s->pending.isEmpty()))s->done=true;
                s->wake.notify_all();
                done=s->done;
            }
            if(firstFailure)report("Keyboard settings persistence failed; changes remain pending");
            if(done)return;
            if(receiver && !QMetaObject::invokeMethod(receiver,[s]{
                std::function<void()> changed;
                {
                    std::lock_guard lock(s->mutex);
                    s->notification=false;
                    if(!s->stopping)changed=s->changed;
                }
                if(changed)changed();
            },Qt::QueuedConnection)){
                std::lock_guard lock(s->mutex);s->notification=false;
            }
        }
    }
public:
    enum class Shutdown { Complete, Pending, Busy };
    explicit ProviderPreferences(QString path):state(std::make_shared<State>(std::move(path))),
        worker([s=state]{run(s);}){
        // Initial read happens before the provider acquires its Wayland grab.
        std::unique_lock lock(state->mutex);
        state->wake.wait(lock,[&]{return state->ready;});
    }
    ~ProviderPreferences(){
        if(worker.joinable() && finish()==Shutdown::Busy)std::_Exit(5);
    }
    QVariant value(const QString &key,const QVariant &fallback={})const{
        std::lock_guard lock(state->mutex);
        if(auto found=find(*state,key))return *found;
        return fallback;
    }
    void setValue(const QString &key,const QVariant &value){
        std::unique_lock lock(state->mutex);
        if(auto found=find(*state,key);found && *found==value)return;
        if(state->stopping)return;
        if(!state->pending.contains(key) && !state->inflight.contains(key)){
            auto unique=state->pending.size()+state->inflight.size();
            if(unique>=MaxPendingKeys){
                for(auto it=state->inflight.cbegin();it!=state->inflight.cend();++it)
                    if(state->pending.contains(it.key()))--unique;
                if(unique>=MaxPendingKeys){
                    bool first=!state->overflow;
                    state->overflow=true;lock.unlock();
                    if(first)report("Keyboard settings queue full; further preference updates cannot be saved");
                    return;
                }
            }
        }
        state->pending.insert(key,value);
        state->wake.notify_one();
    }
    void refresh(){
        std::lock_guard lock(state->mutex);
        if(!state->stopping){state->refresh=true;state->wake.notify_one();}
    }
    void onChanged(QObject *receiver,std::function<void()> changed){
        std::lock_guard lock(state->mutex);
        state->receiver=receiver;state->changed=std::move(changed);
    }
    void beginFinish(){
        std::lock_guard lock(state->mutex);
        state->stopping=true;state->receiver=nullptr;state->changed={};
        state->wake.notify_all();
    }
    Shutdown finishUntil(std::chrono::steady_clock::time_point deadline){
        beginFinish();
        std::unique_lock lock(state->mutex);
        // The compositor gives a retiring provider two seconds. Do not
        // strand its replacement if a foreign settings writer never exits.
        if(!state->wake.wait_until(lock,deadline,[&]{return state->done;})){
            lock.unlock();
            report("Keyboard settings worker did not retire; pending changes may be unsaved");
            return Shutdown::Busy;
        }
        bool pending=state->overflow || !state->pending.isEmpty() || !state->inflight.isEmpty();
        lock.unlock();
        if(worker.joinable())worker.join();
        if(pending){
            report("Keyboard settings worker retired with unsaved pending changes");
            return Shutdown::Pending;
        }
        return Shutdown::Complete;
    }
    Shutdown finish(){return finishUntil(std::chrono::steady_clock::now()+std::chrono::milliseconds(1500));}
};
