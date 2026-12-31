// Native synthetic fixture; build only with actual project desktop flags.
// Caller must set disposable XDG_DATA_HOME before invoking this executable.
#include "training_publication.h"
#include "provider_preferences.h"
#include <cassert>
#include <future>
int main(int argc,char **argv){
    QCoreApplication app(argc,argv);
    const QString owned=qEnvironmentVariable("MYKB_TRAINING_FIXTURE_DATA");
    assert(!owned.isEmpty()&&QDir::cleanPath(owned)==QStandardPaths::writableLocation(QStandardPaths::GenericDataLocation));
    assert(QDir(owned).entryList(QDir::AllEntries|QDir::NoDotAndDotDot).isEmpty());
    const QString first=batches::base,second="batch1-"+QString(64,'a');
    const std::string sampleA(kb::SampleBytes,'a'),sampleB(kb::SampleBytes,'b');
    TrainingPublication fifo;
    assert(fifo.word({"one\t\t1",first,{sampleA}}));
    assert(fifo.feedback(second,sampleB,"feedback\ttwo\tthree\t1"));
    assert(fifo.word({"four\t\t3",first,{sampleB}}));
    auto r=fifo.finish();
    assert(r.done&&r.accepted==3&&r.retired==3&&r.rejected==0);
    assert(readFile(eventsFile())=="one\t\t1\nfour\t\t3");
    {QFile a(batches::partial(first)),b(batches::partial(second));assert(a.open(QIODevice::ReadOnly)&&b.open(QIODevice::ReadOnly));
     assert(a.readAll()==QByteArray::fromStdString(sampleA+sampleB)&&b.readAll()==QByteArray::fromStdString(sampleB));}
    sqlite3 *db=nullptr;assert(sqlite3_open(QFile::encodeName(archive::path()).constData(),&db)==SQLITE_OK);
    sqlite3_stmt *q=nullptr;assert(sqlite3_prepare_v2(db,"SELECT payload FROM history ORDER BY id",-1,&q,nullptr)==SQLITE_OK);
    for(const auto row:{QByteArray("word\tone\t\t1"),QByteArray("feedback\ttwo\tthree\t1"),QByteArray("word\tfour\t\t3")}){
        assert(sqlite3_step(q)==SQLITE_ROW);
        assert(qUncompress(QByteArray(static_cast<const char*>(sqlite3_column_blob(q,0)),sqlite3_column_bytes(q,0)))==row);
    }
    assert(sqlite3_step(q)==SQLITE_DONE);sqlite3_finalize(q);sqlite3_close(db);
    // Actual lock prevents worker from consuming the first job during a
    // concentrated queue burst. Empty archive payloads produce no writes;
    // accepted/retired counts must agree once the lock is released.
    TrainingPublication full;
    QLockFile lock(eventsFile()+".lock");assert(lock.tryLock(0));
    assert(full.word({"blocked\t\t1",first,{}}));
    size_t admitted=1,rejected=0;
    for(int i=0;i<4096;++i){
        if(full.feedback({},{},""))++admitted;else ++rejected;
    }
    assert(rejected>0);
    lock.unlock();
    auto saturated=full.finish();
    assert(saturated.done&&saturated.accepted==admitted&&saturated.retired==admitted&&saturated.rejected==rejected);
    // Past deadline must report unfinished accepted work, not pretend
    // it was published. Then release lock and explicitly drain for safe
    // destruction in this test instead of exercising process _Exit.
    TrainingPublication timeout;
    QLockFile held(eventsFile()+".lock");assert(held.tryLock(0));
    assert(timeout.word({"timeout\t\t1",first,{}}));
    auto expired=timeout.finishUntil(std::chrono::steady_clock::now());
    assert(!expired.done&&expired.accepted==1&&expired.retired==0);
    held.unlock();
    auto completed=timeout.finish();
    assert(completed.done&&completed.accepted==completed.retired&&completed.rejected==0);
    ProviderPreferences settings(dataDir()+"/fixture-settings.ini");
    TrainingPublication clean;
    assert(clean.word({"clean\t\t1",first,{}}));settings.setValue("fixture",true);
    auto deadline=std::chrono::steady_clock::now()+std::chrono::milliseconds(1500);
    clean.beginFinish();settings.beginFinish();
    auto finished=clean.finishUntil(deadline);
    assert(finished.done&&finished.retired==finished.accepted&&finished.rejected==0);
    assert(settings.finishUntil(deadline)==ProviderPreferences::Shutdown::Complete);
    std::puts("TRAINING_PUBLICATION_FIFO_MODEL_QUEUE_SHUTDOWN_PASS");
}
