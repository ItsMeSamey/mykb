// Unit fixture for the Qt worker's ownership and no-replay behavior. These
// are intentionally mock calls, not a provider or shared library acceptance test.
#include "keyboard_sync.h"
#include <QCoreApplication>
#include <QEventLoop>
#include <QElapsedTimer>
#include <QTimer>
#include <atomic>
#include <cassert>
#include <cstring>

struct mysync_client {};
struct mysync_cancel { std::atomic<bool> stopped=false; };
namespace {
std::atomic<int> tokens=0, frees=0, opens=0, offers=0, closed=0, retirees=0;
std::atomic<bool> entered=false, block=false, mismatch=false;
std::atomic<mysync_status> openStatus=MYSYNC_OK, offerStatus=MYSYNC_OK;
void reset() {
    tokens=0;frees=0;opens=0;offers=0;closed=0;retirees=0;entered=false;
    block=false;mismatch=false;openStatus=MYSYNC_OK;offerStatus=MYSYNC_OK;
}
}

extern "C" uint32_t mysync_v1_abi_version(void) {
    return mismatch ? 2u : 1u;
}
extern "C" mysync_cancel *mysync_v1_cancel_new(void) { ++tokens; return new mysync_cancel; }
extern "C" void mysync_v1_cancel_request(mysync_cancel *token) {
    assert(token);++retirees;token->stopped=true;
}
extern "C" void mysync_v1_cancel_free(mysync_cancel *token) { ++frees;delete token; }
extern "C" mysync_status mysync_v1_client_open(
    mysync_cancel *token,mysync_client **client,mysync_identity *identity
) {
    assert(token && !token->stopped && client && !*client && identity);
    ++opens;
    if(openStatus!=MYSYNC_OK)return openStatus;
    *client=new mysync_client;
    std::memset(identity->account,'a',sizeof(identity->account));
    std::memset(identity->device,'b',sizeof(identity->device));
    return MYSYNC_OK;
}
extern "C" void mysync_v1_client_free(mysync_client *client) { ++closed;delete client; }
extern "C" mysync_status mysync_v1_keyboard_offer(
    const mysync_client *client,mysync_cancel *token,mysync_slice proof
) {
    assert(client && token && proof.len==128);
    for(size_t i=0;i<proof.len;++i)assert(proof.data[i]=='c');
    ++offers;entered=true;
    while(block && !token->stopped)QThread::msleep(1);
    return token->stopped?MYSYNC_UNKNOWN:offerStatus.load();
}
int main(int argc,char **argv) {
    QCoreApplication app(argc,argv);
    const QByteArray proof(128,'c');
    auto complete = [&](KeyboardSyncOffer &worker,mysync_status expected) {
        QEventLoop loop;
        QTimer deadline;
        deadline.setSingleShot(true);
        QObject::connect(&deadline,&QTimer::timeout,&loop,&QEventLoop::quit);
        int callbacks=0;
        assert(worker.offer(proof,[&](mysync_status result) {
            assert(result==expected);
            ++callbacks;loop.quit();
        }));
        // A single worker owns the original pending call.
        assert(!worker.offer(proof,[](mysync_status){assert(false);}));
        deadline.start(3000);
        loop.exec();
        assert(callbacks==1 && !worker.active());
    };
    {
        reset();KeyboardSyncOffer worker;
        complete(worker,MYSYNC_OK);
        assert(opens==1 && offers==1 && tokens==2 && frees==2 && closed==1 && retirees==0);
    }
    {
        reset();openStatus=MYSYNC_UNAVAILABLE;KeyboardSyncOffer worker;
        complete(worker,MYSYNC_UNAVAILABLE);
        assert(opens==1 && offers==0 && tokens==1 && frees==1 && closed==0);
    }
    {
        reset();offerStatus=MYSYNC_UNKNOWN;KeyboardSyncOffer worker;
        complete(worker,MYSYNC_UNKNOWN);
        app.processEvents();
        assert(opens==1 && offers==1 && tokens==2 && frees==2 && closed==1);
    }
    {
        reset();block=true;KeyboardSyncOffer worker;
        assert(worker.offer(proof,[](mysync_status){assert(false);}));
        QElapsedTimer wait;wait.start();
        while(!entered && wait.elapsed()<3000)QThread::msleep(1);
        assert(entered);
        worker.retire();app.processEvents();
        assert(!worker.active() && opens==1 && offers==1 && retirees==1
            && tokens==2 && frees==2 && closed==1);
    }
    {
        reset();mismatch=true;KeyboardSyncOffer worker;
        complete(worker,MYSYNC_UNAVAILABLE);
        assert(opens==0 && offers==0 && tokens==0);
    }
}
