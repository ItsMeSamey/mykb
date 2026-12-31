#ifdef MYKB_FROZEN_QUALIFICATION
#include "frozen_provider_qualification.h"
#endif
// MyWM starts this process on a private Wayland connection as the desktop user.
#include "predict.h"
#include "model_cache.h"
#include "keys.h"
#include "swipe_supplement.h"
#include "suggestion_text.h"
#include "provider_preferences.h"
#include "training_publication.h"
#include "paths.h"
#include <smallthingz/desktop_ui.hpp>
#include <cerrno>
#include <cstdint>
#include <limits>
#include <signal.h>
#include <sys/eventfd.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <unistd.h>
#include <linux/input-event-codes.h>
#include <wayland-client.h>
#include <xkbcommon/xkbcommon.h>
#include "input-method-unstable-v2.h"
#include "virtual-keyboard-unstable-v1.h"
#include "fractional-scale-v1.h"
#include "viewporter.h"
namespace {
using Method=zwp_input_method_v2;
using Grab=zwp_input_method_keyboard_grab_v2;
wl_compositor *compositor;
wl_seat *seat;
wl_shm *shm;
zwp_input_method_manager_v2 *manager;
zwp_virtual_keyboard_manager_v1 *keyboardManager;
zwp_virtual_keyboard_v1 *passthrough;
Method *method;
Grab *grab;
wl_surface *surface;
wp_fractional_scale_manager_v1 *fractionalManager;
wp_viewporter *viewporter;
wp_fractional_scale_v1 *fractionalScale;
wp_viewport *viewport;
QHash<uint32_t,wl_output*> outputs;
QHash<wl_output*,int> outputScales;
QSet<wl_output*> enteredOutputs;
uint32_t preferredFractional=0;
int preferredInteger=0;
uint32_t paintedScale=0;
zwp_input_popup_surface_v2 *popup;
uint32_t serial,mods;
enum class KeyOwner { Forwarded, Consumed };
QHash<uint32_t,KeyOwner> heldKeys;
bool active,sensitive,valid,stale,optimistic;
xkb_state *layout;
QString suffix;
QTimer *refresh;
ProviderPreferences *settings;
TrainingPublication *publication;
QString undoFrom,undoAfter,completed,restored,swiped,swipeAfter;
SwipeRepair retry;
Trace swipePath;
QList<Gesture> swipeOptions;
Glide glide;
SwipeSupplement *supplement=nullptr;
bool thirdFromC=false;
bool received=false,typed=false,editing=false;
bool composing=false;
// Surrounding text is optional in text-input-v3. Keep the absence of
// that capability distinct from an invalid or stale supplied snapshot.
bool editorReady=false,surroundingSeen=false;
uint64_t editorGeneration=0;
#ifdef MYKB_FROZEN_QUALIFICATION
// Only a private compiled fixture injects an independently verified
// candidate here. No release entry point, CLI option, preference or env hook.
std::unique_ptr<FrozenProviderQualification> frozenQualification;
void attachFrozenQualification(std::unique_ptr<FrozenProviderQualification> trial){
    frozenQualification=std::move(trial);
    swiped.clear();swipeOptions.clear();swipePath.clear();swipeAfter.clear();retry={};undoFrom.clear();undoAfter.clear();
    if(frozenQualification)frozenQualification->retireEditor(editorGeneration);
}
#endif
uint32_t editorHint=0,editorPurpose=0;
constexpr uint32_t completion=1,spellcheck=2,autoCapitalization=4;
uint32_t assistanceFor(uint32_t hint){
    // Chromium omits completion for ordinary fields. Qt leaves just the
    // capitalization hint when ImhNoPredictiveText clears both assists.
    constexpr uint32_t multiline=512;
    bool optOut=(hint & ~multiline)==autoCapitalization && settings->value("respectSuggestions",true).toBool();
    return (hint & spellcheck) | (optOut ? 0u : completion);
}
uint32_t assistance=completion|spellcheck,pendingAssistance=assistance;
bool predictions(){return assistance & completion;}
bool contextlessVoiceAllowed(){
    return active && editorReady && !sensitive && !surroundingSeen && !composing;
}
void suggestLocal();
QString pending,shown,original,inserted,left;
QStringList words;
int cycle=-1;
Predictor base,model;
QStringList providerSuggestions(const QString& text){
#ifdef MYKB_FROZEN_QUALIFICATION
    if(frozenQualification){if(active&&!sensitive&&valid)frozenQualification->typed(editorGeneration,text);return {};}
#endif
    return model.suggest(text);
}
QString erasedWord,erasedLeft,selection,selectionLeft,selectionRight,tail,edited;
void learnWord(QString,bool);
void finishEdited(){
    if(edited.isEmpty())return;
    auto text=std::exchange(edited,QString());
    if(!erasedWord.isEmpty() && prefixOf(text)!=erasedWord)learnWord(text,false);
}
QElapsedTimer erasedWhen;
void rememberErase(){
    if(!erasedWord.isEmpty() && shown.chopped(prefixOf(shown).size()).right(80)==erasedLeft.right(80))return;
    erasedWord=prefixOf(shown);
    erasedLeft=shown.chopped(erasedWord.size());
    erasedWhen.start();
}
void learnWord(QString text, bool accepted){
#ifdef MYKB_FROZEN_QUALIFICATION
    if(frozenQualification)return;
#endif
    retry.learnWith(text,glide,model,*settings,publication);
    auto word=prefixOf(text);
    if(word.isEmpty() || word.size()>32 || (text.size()>word.size() && !text[text.size()-word.size()-1].isSpace()))return;
    auto phrase=contextOf(text).join(' ');
    if(phrase.isEmpty() || phrase.size()>98)return;
    auto old=erasedWord;
    erasedWord.clear();
    if(old.isEmpty() || old.size()>32 || old.compare(word,Qt::CaseInsensitive)==0 ||
       erasedWhen.elapsed()>60000 || text.chopped(word.size()).right(80)!=erasedLeft.right(80))old.clear();
    model.learn(phrase,accepted?3:old.isEmpty()?1:2,old);
    if(model.engine.bank)settings->setValue(batches::setting(batches::forEngine(model.engine),"trained"),model.trained());
    publication->word(prepareRecord(model.engine,phrase,old,accepted));
}
void feedback(bool yes){
#ifdef MYKB_FROZEN_QUALIFICATION
    if(frozenQualification)return;
#endif
    if(undoFrom.isEmpty())return;
    auto word=prefixOf(undoAfter.chopped(1)).toLower();
    auto sample=model.engine.bank?model.engine.evidence("",word.toStdString(),undoFrom.toLower().toStdString(),yes?2:-3):std::string{};
    publication->feedback(model.engine.bank?batches::forEngine(model.engine):QString{},std::move(sample),
                          ("feedback\t"+undoFrom+"\t"+word+"\t"+QString::number(yes)).toUtf8());
    model.train(undoFrom.toLower(),word,yes);
    settings->setValue(batches::setting(batches::forEngine(model.engine),"trained"),model.trained());
    if(!yes)settings->setValue("skip/"+undoFrom.toLower(),true);
    double t=settings->value("threshold",.98).toDouble();
    settings->setValue("threshold",qBound(.94,t+(yes?-.002:.02),.9999));
    undoFrom.clear();undoAfter.clear();
}
QPalette palette;
Keybed *bed;
bool floating=false,inside=false,dragging=false;
QPointF pos;
constexpr int strip=34, columns=540, rows=206;
wl_display *display;
QSocketNotifier *displayReadNotifier=nullptr,*displayWriteNotifier=nullptr;
void stopDisplay(){
    if(displayReadNotifier)displayReadNotifier->setEnabled(false);
    if(displayWriteNotifier)displayWriteNotifier->setEnabled(false);
    QCoreApplication::quit();
}
volatile sig_atomic_t terminationEvent=-1;
void providerTerminationSignal(int){
    const int saved=errno;
    const int fd=terminationEvent;
    const uint64_t signal=1;
    if(fd>=0)(void)write(fd,&signal,sizeof(signal));
    errno=saved;
}
class ProviderTermination {
    int fd=eventfd(0,EFD_CLOEXEC|EFD_NONBLOCK);
    struct sigaction previous{};
    std::unique_ptr<QSocketNotifier> socket;
public:
    ProviderTermination(){
        if(fd<0)return;
        struct sigaction action{};
        action.sa_handler=providerTerminationSignal;
        sigemptyset(&action.sa_mask);
        action.sa_flags=SA_RESTART;
        terminationEvent=fd;
        if(sigaction(SIGTERM,&action,&previous)<0){
            terminationEvent=-1;close(fd);fd=-1;return;
        }
        socket=std::make_unique<QSocketNotifier>(fd,QSocketNotifier::Read);
        QObject::connect(socket.get(),&QSocketNotifier::activated,[this]{
            uint64_t count;
            (void)read(fd,&count,sizeof(count));
            socket->setEnabled(false);
            stopDisplay();
        });
    }
    ~ProviderTermination(){
        if(fd<0)return;
        socket->setEnabled(false);
        terminationEvent=-1;
        sigaction(SIGTERM,&previous,nullptr);
        close(fd);
    }
};
bool flushDisplay(){
    int result;
    do {result=wl_display_flush(display);} while(result<0 && errno==EINTR);
    if(result>=0){
        if(displayWriteNotifier)displayWriteNotifier->setEnabled(false);
        return true;
    }
    // A real queued key release must not wait for a later incoming event
    // when the private socket was full. Watch writability only while needed.
    if(errno==EAGAIN && displayWriteNotifier){
        displayWriteNotifier->setEnabled(true);
        return true;
    }
    stopDisplay();
    return false;
}
void paint();
void commit(const QString &value,const QString &remove={}) {
    if(!active || sensitive || !valid || !shown.endsWith(remove)) return;
    if(!remove.isEmpty()) zwp_input_method_v2_delete_surrounding_text(method,remove.toUtf8().size(),0);
    zwp_input_method_v2_commit_string(method,value.toUtf8().constData());
    zwp_input_method_v2_commit(method,serial);
    stale=false;
    editing=true;refresh->start(30);
    shown=pending=(shown.chopped(remove.size())+value).right(120);
    cycle=-1;
    words=predictions()?providerSuggestions(shown):QStringList();
    paint();
    flushDisplay();
}
struct Hold {
    QProcess *mic;
    QByteArray audio,epoch;
    bool released=false,contextless=false;
    uint64_t generation=0;
    uint32_t hint=0,purpose=0;
};
QList<Hold> holds;
bool contextlessVoicePending(){
    return std::any_of(holds.cbegin(),holds.cend(),[](const Hold &h){return h.contextless;});
}
bool contextlessVoiceCurrent(const Hold &h){
    return h.contextless && contextlessVoiceAllowed() && h.generation==editorGeneration &&
        h.hint==editorHint && h.purpose==editorPurpose;
}
QProcess *decoder=nullptr;
uint32_t voiceKey=0;
QString voiceLabel,voiceAnchor,acceptedAt;
void showVoice(QString label){
    voiceLabel=label;
    paint();
    flushDisplay();
}
void discard(QProcess *p){
    if(!p)return;
    p->disconnect();
    if(p->state()!=QProcess::NotRunning)p->kill();
    p->deleteLater();
}
void cancelVoice(){
    for(auto &h:holds)discard(h.mic);
    holds.clear();
    discard(decoder);decoder=nullptr;
    voiceLabel.clear();voiceAnchor.clear();
}
void finishVoice(){
    if(holds.isEmpty() || holds.last().released)return;
    auto &h=holds.last();
    h.released=true;
    if(h.mic && h.mic->state()==QProcess::Running)h.mic->terminate();
    showVoice("Transcribing…");
}
void failVoice(){
    cancelVoice();showVoice("Check microphone and model");
    QTimer::singleShot(1800,[]{if(!decoder)showVoice({});});
}
QProcess *voiceProcess(){
    auto p=new QProcess(qApp);
    auto env=QProcessEnvironment::systemEnvironment();
    env.remove("WAYLAND_SOCKET");
    p->setProcessEnvironment(env);
    QObject::connect(p,&QProcess::errorOccurred,p,[](QProcess::ProcessError e){
        if(e==QProcess::FailedToStart)failVoice();
    });
    return p;
}
void decodeNext(){
    auto worker=decoder=voiceProcess();
    QObject::connect(worker,&QProcess::readyReadStandardError,worker,[worker]{
        for(auto line:worker->readAllStandardError().split('\n'))
            if(line.startsWith("partial ") && holds.size()==1 && !holds.first().released)
                showVoice(QString::fromUtf8(line.mid(8)).right(100));
    });
    QObject::connect(worker,&QProcess::finished,worker,[worker](int rc){
        if(worker!=decoder)return;
        const auto epoch=holds.first().epoch;
        const bool contextless=holds.first().contextless;
        if(epoch.isEmpty() && (contextless ? !contextlessVoiceCurrent(holds.first()) :
           (!valid || !active || sensitive || stale || shown!=voiceAnchor))){cancelVoice();paint();return;}
        auto text=QString::fromUtf8(worker->readAllStandardOutput()).trimmed();
        bool failed=rc || worker->exitStatus()!=QProcess::NormalExit;
        discard(holds.takeFirst().mic);
        decoder=nullptr;worker->deleteLater();
        if(holds.isEmpty())voiceLabel.clear();
        if(!failed && !text.isEmpty()){
            if(contextless){
                // No prediction, surrounding-text replacement or clipboard
                // fallback. The current IME serial commits only insertion
                // to this still-active editor generation.
                zwp_input_method_v2_commit_string(method,(text+" ").toUtf8().constData());
                zwp_input_method_v2_commit(method,serial);
                paint();flushDisplay();
            }else if(epoch.isEmpty())commit(text+" ");
            else {
                const auto packet=QByteArray("t")+epoch+text.toUtf8();
                send(0,packet.constData(),packet.size(),MSG_DONTWAIT);
            }
        }
        else if(holds.isEmpty()){if(failed)failVoice();else showVoice({});}
        if(!holds.isEmpty()){voiceAnchor=shown;decodeNext();}
    });
#ifdef MYKB_PACKAGED
    configureSpeechRuntime();
    worker->start("python3",{packagedSpeech(),"hold"});
#else
    worker->start("python3",{settings->value("speechRoot").toString()+"/desktop/speech.py","hold"});
#endif
    auto &h=holds.first();
    if(!h.audio.isEmpty()){worker->write(h.audio);h.audio.clear();}
    if(!h.mic)worker->closeWriteChannel();
}
void beginVoice(uint32_t code,QByteArray epoch={},bool contextless=false){
    if(contextless && !contextlessVoiceAllowed())return;
    voiceKey=code;
#ifdef MYKB_PACKAGED
    if(!QFileInfo::exists(packagedSpeech())){failVoice();return;}
#else
    const auto root=settings->value("speechRoot").toString();
    if(root.isEmpty() || !QFileInfo::exists(root+"/desktop/speech.py")){failVoice();return;}
#endif
    if(holds.size()>=8){showVoice("Dictation queue full");return;}
    auto mic=voiceProcess();
    holds.append(Hold{mic,{},epoch,false,contextless,editorGeneration,editorHint,editorPurpose});
    // Record immediately. Only one model runs, even for back-to-back holds.
    auto drain=[mic]{
        for(auto &h:holds)if(h.mic==mic){
            auto bytes=mic->readAllStandardOutput();
            if(&h==&holds.first())decoder->write(bytes);
            else h.audio+=bytes;
            break;
        }
    };
    QObject::connect(mic,&QProcess::started,mic,[mic]{
        for(auto &h:holds)if(h.mic==mic && h.released)mic->terminate();
    });
    QObject::connect(mic,&QProcess::readyReadStandardOutput,mic,drain);
    QObject::connect(mic,&QProcess::finished,mic,[mic,drain]{
        drain();mic->deleteLater();
        for(auto &h:holds)if(h.mic==mic){
            h.mic=nullptr;
            if(&h==&holds.first())decoder->closeWriteChannel();
            break;
        }
    });
    mic->start("pw-record",{"--raw","--rate","16000","--channels","1","--format","s16","-"});
    if(!decoder){voiceAnchor=shown;decodeNext();}

    showVoice("Listening…");
}

// Inherited private datagram socket. Advertise only the configured binding.
// MyWM routes both focused and clipboard holds over this channel.
void announceShortcut(){
    static QByteArray previous;
    if(!qEnvironmentVariableIsSet("MYWM_DICTATION"))return;
    auto key=settings->value("dictateKey","W").toString().toLower().toLatin1();
    QByteArray packet("k");
    packet.append(key.size()==1?key[0]:char(0));
    if(packet!=previous && send(0,packet.constData(),2,MSG_DONTWAIT)==2)previous=packet;
}
void controlEvent(){
    char msg[10];
    auto n=recv(0,msg,sizeof(msg),MSG_DONTWAIT);
    if(n==9 && msg[0]=='d' && !active){
        beginVoice(0,QByteArray(msg+1,8));
    }else if(n==9 && msg[0]=='i' && active && !sensitive && !composing){
        if(valid && !stale)beginVoice(0);
        else if(contextlessVoiceAllowed())beginVoice(0,{},true);
    }else if(n==1 && msg[0]=='u' && !holds.isEmpty()){
        finishVoice();
    }else if(n==1 && msg[0]=='x'){
        cancelVoice();
    }
}

bool correctSpace();
void forgetEdit(){
    if(supplement)supplement->invalidate();
    thirdFromC=false;
    undoFrom.clear();undoAfter.clear();restored.clear();
    swiped.clear();swipeOptions.clear();swipePath.clear();swipeAfter.clear();
}
bool editKey(bool back,bool space,bool letter){
    if(!swiped.isEmpty()){
        if(shown==swipeAfter && back){
            retry.start(swipePath,shown.chopped(swiped.size()),swipeOptions.first());
            commit("",swiped);
            forgetEdit();typed=false;
            return true;
        }
        if(shown==swipeAfter && (letter || space)){
            publication->swipe(swiped.trimmed(),{},resample(swipePath));
            learnWord(shown.chopped(1),true);
        }
        bool already=space && shown==swipeAfter;
        words=predictions()?providerSuggestions(shown):QStringList();
        if(already)paint();
        forgetEdit();
        if(already)return true;
    }
    if(!restored.isEmpty()){
        const bool reject=space && shown==restored;
        if(reject)feedback(false);
        forgetEdit();
        if(reject)return false;
    }
    if(!undoFrom.isEmpty()){
        if(back && shown==undoAfter){
            commit(undoFrom,prefixOf(shown.chopped(1))+" ");
            restored=shown;
            typed=false;
            return true;
        }
        if(shown==undoAfter && letter)feedback(true);
        forgetEdit();
    }
    return space && correctSpace();
}
void tap(QString key) {
    if(!active || sensitive || !valid) return;
    if(decoder)cancelVoice();
    bool separate=!acceptedAt.isEmpty() && acceptedAt==shown && !key.isEmpty() && key.front().isLetterOrNumber() && key.size()==1;
    acceptedAt.clear();
    if(key=="Left" || key=="Right") return;
    bool letter=key.size()==1 && key.front().isLetter();
    if(editKey(key=="Backspace",key=="Space",letter))return;
    if(key=="Space" && typed){
        if(correctSpace()){typed=false;return;}
        learnWord(shown,false);
    }
    typed=letter;
    if(key=="Backspace") {
        if(shown.isEmpty())return;
        rememberErase();
        QTextBoundaryFinder b(QTextBoundaryFinder::Grapheme,shown);b.toEnd();
        commit("",shown.mid(qMax<qsizetype>(0,b.toPreviousBoundary())));
    } else commit(key=="Space"?" ":key=="Enter"?"\n":separate?" "+key:key);
}
void sendMouse(QEvent::Type type) {
    const auto button=type==QEvent::MouseMove?Qt::NoButton:Qt::LeftButton;
    QMouseEvent event(type,pos-QPointF(0,strip),pos,button,dragging?Qt::LeftButton:Qt::NoButton,Qt::NoModifier);
    QApplication::sendEvent(bed,&event);
    paint();
}
void cancelPointer(){
    inside=false;
    if(dragging){dragging=false;bed->cancelPress();}
}
const wl_pointer_listener pointerEvents={
    [](void*,wl_pointer*,uint32_t,wl_surface *target,wl_fixed_t x,wl_fixed_t y){
        inside=target==surface;
        pos={wl_fixed_to_double(x),wl_fixed_to_double(y)};
    },
    [](void*,wl_pointer*,uint32_t,wl_surface*){cancelPointer();},
    [](void*,wl_pointer*,uint32_t,wl_fixed_t x,wl_fixed_t y){
        pos={wl_fixed_to_double(x),wl_fixed_to_double(y)};
        if(dragging && inside && floating)sendMouse(QEvent::MouseMove);
    },
    [](void*,wl_pointer*,uint32_t,uint32_t,uint32_t button,uint32_t down){
        if(button!=BTN_LEFT || !inside || !active || !valid || sensitive || !floating)return;
        if(down && pos.y()<strip){
            if(pos.x()<strip)return; // MyWM drag grip
            if(pos.x()>=columns-strip) {
                floating=false;
                settings->setValue("floating",false);
                paint();
            } else {
                int i=int(pos.x()-strip)/((columns-2*strip)/3);
                if(!stale && i>=0 && i<words.size()){
                    if(!swiped.isEmpty()){
                        int rank=i==0?1:i==1?0:2;
                        if(shown!=swipeAfter || !shown.endsWith(swiped) || rank>=swipeOptions.size())return;
                        auto chosen=words.at(i);
                        const bool supplemental=thirdFromC && rank==2;
                        commit(chosen,swiped);
                        if(rank && !supplemental)glide.adaptWith(swipeOptions[rank],swipeOptions.first(),swipePath,*settings,publication);
                        forgetEdit();
                        if(!supplemental)learnWord(shown,true);
                        acceptedAt=shown;typed=false;
                        words=providerSuggestions(shown+" ");paint();
                        return;
                    }
                    bool follow=acceptedAt==shown && !shown.isEmpty();
                    commit((follow?" ":"")+words[i].mid(optimistic?suffix.size():0),optimistic || follow?QString():prefixOf(shown));
                    acceptedAt=shown;typed=false;
                    words=providerSuggestions(shown+" ");paint();
                }
            }
        } else if(down || dragging) {
            dragging=down;
            sendMouse(down?QEvent::MouseButtonPress:QEvent::MouseButtonRelease);
        }
    },
    [](void*,wl_pointer*,uint32_t,uint32_t,wl_fixed_t){}
};
const wl_seat_listener seatEvents={
    [](void*,wl_seat *s,uint32_t caps){
        static wl_pointer *pointer=nullptr;
        if((caps&WL_SEAT_CAPABILITY_POINTER) && !pointer){
            pointer=wl_seat_get_pointer(s);wl_pointer_add_listener(pointer,&pointerEvents,nullptr);
        } else if(!(caps&WL_SEAT_CAPABILITY_POINTER) && pointer){
            wl_pointer_destroy(pointer);pointer=nullptr;cancelPointer();
        }
    },[](void*,wl_seat*,const char*){}
};
const wl_buffer_listener releaseBuffer={[](void*,wl_buffer *b){wl_buffer_destroy(b);}};
const zwp_input_popup_surface_v2_listener position={[](void*,auto*,int,int,int,int){}};
uint32_t rasterScale(){
    // Fractional scale is in 120ths. Keep the Wayland destination and all
    // pointer coordinates logical, and rasterize text at physical density.
    if(viewport && preferredFractional)return preferredFractional;
    if(wl_compositor_get_version(compositor)<WL_SURFACE_SET_BUFFER_SCALE_SINCE_VERSION)return 120;
    int scale=preferredInteger;
    if(!scale){
        scale=1;
        // Before the first enter/preferred event, the registry already
        // supplies output density. Do not map a low-resolution first frame.
        if(enteredOutputs.isEmpty())for(int value:outputScales)scale=qMax(scale,value);
        else for(auto *output:enteredOutputs)scale=qMax(scale,outputScales.value(output,1));
    }
    return uint32_t(scale)*120;
}
void repaintScale(){
    if(surface && paintedScale!=rasterScale())paint();
}
const wl_surface_listener surfaceEvents={
    [](void*,wl_surface*,wl_output *output){enteredOutputs.insert(output);repaintScale();},
    [](void*,wl_surface*,wl_output *output){enteredOutputs.remove(output);repaintScale();},
    [](void*,wl_surface*,int32_t scale){if(scale>0 && scale<=8){preferredInteger=scale;repaintScale();}},
    [](void*,wl_surface*,uint32_t){}
};
const wp_fractional_scale_v1_listener fractionalEvents={
    [](void*,wp_fractional_scale_v1*,uint32_t scale){
        if(scale>0 && scale<=960){preferredFractional=scale;repaintScale();}
    }
};
const wl_output_listener outputEvents={
    [](void*,wl_output*,int32_t,int32_t,int32_t,int32_t,int32_t,const char*,const char*,int32_t){},
    [](void*,wl_output*,uint32_t,int32_t,int32_t,int32_t){},
    [](void*,wl_output*){},
    [](void*,wl_output *output,int32_t scale){if(scale>0 && scale<=8){outputScales[output]=scale;repaintScale();}},
    [](void*,wl_output*,const char*){},[](void*,wl_output*,const char*){}
};
void hide(){
    if(popup) zwp_input_popup_surface_v2_destroy(popup);
    if(fractionalScale)wp_fractional_scale_v1_destroy(fractionalScale);
    if(viewport)wp_viewport_destroy(viewport);
    fractionalScale=nullptr;viewport=nullptr;
    if(surface) wl_surface_destroy(surface);
    preferredFractional=0;preferredInteger=0;paintedScale=0;enteredOutputs.clear();
    popup=nullptr;surface=nullptr;inside=dragging=false;bed->cancelPress();
    words.clear();cycle=-1;inserted.clear();original.clear();left.clear();
}
void paint(){
    const bool voiceOnly=!valid && contextlessVoiceAllowed() && !voiceLabel.isEmpty();
    if(!predictions())words.clear();
    if(!active || (!valid && !voiceOnly) || sensitive || (voiceLabel.isEmpty() && !floating && (!predictions() || (words.isEmpty() && prefixOf(shown).isEmpty())))){hide();return;}
    const bool showFloating=floating && !voiceOnly;
    if(!showFloating && dragging)cancelPointer();
    int h=showFloating?strip+rows:strip;
    int w=showFloating?columns:324;
    int slot=showFloating?(columns-2*strip)/3:108;
    if(!popup){
        surface=wl_compositor_create_surface(compositor);
        wl_surface_add_listener(surface,&surfaceEvents,nullptr);
        popup=zwp_input_method_v2_get_input_popup_surface(method,surface);
        zwp_input_popup_surface_v2_add_listener(popup,&position,nullptr);
        if(fractionalManager && viewporter){
            viewport=wp_viewporter_get_viewport(viewporter,surface);
            fractionalScale=wp_fractional_scale_manager_v1_get_fractional_scale(fractionalManager,surface);
            wp_fractional_scale_v1_add_listener(fractionalScale,&fractionalEvents,nullptr);
        }
    }
    const uint32_t scale=rasterScale();
    // Wayland's pool size/stride are signed 32-bit. Bound the rounded physical
    // dimensions and byte count before creating or mapping the backing file.
    if(w<=0 || h<=0 || !scale){hide();return;}
    const uint64_t wide=(uint64_t(w)*scale+119)/120,tall=(uint64_t(h)*scale+119)/120;
    constexpr uint64_t limit=std::numeric_limits<int32_t>::max();
    if(!wide || !tall || wide>limit/4 || tall>limit/(wide*4)){hide();return;}
    const int pw=int(wide),ph=int(tall),stride=pw*4,bytes=stride*ph;
    int fd=memfd_create("mykb-choices",MFD_CLOEXEC);
    if(fd<0){hide();return;}
    if(ftruncate(fd,bytes)<0){close(fd);hide();return;}
    void *mapped=mmap(nullptr,bytes,PROT_READ|PROT_WRITE,MAP_SHARED,fd,0);
    if(mapped==MAP_FAILED){close(fd);hide();return;}
    // Paint directly into the sole wl_shm backing allocation. Both the painter
    // and its non-owning QImage end before the provider unmaps the memory.
    const bool rendered=[&]{
        QImage im(static_cast<uchar*>(mapped),pw,ph,stride,QImage::Format_RGB32);
        if(im.isNull())return false;
        im.setDevicePixelRatio(scale/120.0);
        im.fill(palette.base().color());
        QPainter p(&im);
        if(!p.isActive())return false;
        auto f=p.font();f.setPixelSize(15);p.setFont(f);
        p.save();
        if(showFloating)p.translate(strip,0);
        if(!voiceLabel.isEmpty()){
            p.setPen(palette.text().color());
            p.drawText(QRect(6,0,slot*3-12,strip),Qt::AlignCenter,p.fontMetrics().elidedText(voiceLabel,Qt::ElideLeft,slot*3-12));
        } else if(predictions() && words.isEmpty()) {
            p.setPen(palette.text().color());
            p.drawText(QRect(slot,0,slot,strip),Qt::AlignCenter,p.fontMetrics().elidedText(prefixOf(shown),Qt::ElideRight,slot-8));
        }
        for(int i=0;voiceLabel.isEmpty() && i<words.size();i++){
            QRect box(i*slot,0,slot,strip);
            if(i==cycle)p.fillRect(box,palette.highlight());
            p.setPen((i==cycle?palette.highlightedText():palette.text()).color());
            p.save();
            p.drawText(box,Qt::AlignCenter,fitSuggestion(p,words[i],slot-8));
            p.restore();
        }
        p.restore();
        if(showFloating) {
            p.setPen(Qt::NoPen);
            p.setBrush(palette.placeholderText());
            for(int x:{14,20})for(int y:{11,17,23})p.drawEllipse(QPoint(x,y),2,2);
            QApplication::style()->standardIcon(QStyle::SP_TitleBarCloseButton).paint(&p,columns-strip+7,7,20,20);
            bed->render(&p,QPoint(0,strip));
        }
        p.end();
        return im.constBits()==mapped;
    }();
    const bool unmapped=munmap(mapped,bytes)==0;
    if(!rendered || !unmapped){close(fd);hide();return;}
    auto pool=wl_shm_create_pool(shm,fd,bytes);
    if(!pool){close(fd);hide();return;}
    auto buf=wl_shm_pool_create_buffer(pool,0,pw,ph,stride,WL_SHM_FORMAT_XRGB8888);
    wl_shm_pool_destroy(pool);close(fd);
    if(!buf){hide();return;}
    if(wl_buffer_add_listener(buf,&releaseBuffer,nullptr)<0){wl_buffer_destroy(buf);hide();return;}
    if(viewport)wp_viewport_set_destination(viewport,w,h);
    if(wl_surface_get_version(surface)>=WL_SURFACE_SET_BUFFER_SCALE_SINCE_VERSION)
        wl_surface_set_buffer_scale(surface,viewport?1:int(scale/120));
    auto region=wl_compositor_create_region(compositor);
    if(showFloating)wl_region_add(region,0,0,w,h);
    wl_surface_set_input_region(surface,region);wl_region_destroy(region);
    wl_surface_attach(surface,buf,0,0);
    if(wl_surface_get_version(surface)>=WL_SURFACE_DAMAGE_BUFFER_SINCE_VERSION)
        wl_surface_damage_buffer(surface,0,0,pw,ph);
    else wl_surface_damage(surface,0,0,w,h);
    paintedScale=scale;
    wl_surface_commit(surface);
}
void release(){
    ++editorGeneration;
#ifdef MYKB_FROZEN_QUALIFICATION
    if(frozenQualification)frozenQualification->retireEditor(editorGeneration);
#endif
    editorReady=surroundingSeen=false;editorHint=editorPurpose=0;assistance=pendingAssistance=completion|spellcheck;
    edited.clear();selection.clear();selectionLeft.clear();selectionRight.clear();tail.clear();
    voiceKey=0;acceptedAt.clear();erasedWord.clear();erasedLeft.clear();
    cancelVoice();
    refresh->stop();received=typed=editing=false;
    forgetEdit();retry={};completed.clear();
    composing=optimistic=stale=false;suffix.clear();hide();pending.clear();shown.clear();valid=false;mods=0;heldKeys.clear();
    if(grab) zwp_input_method_keyboard_grab_v2_release(grab);
    grab=nullptr;
}
// Only an enabled, non-sensitive text-input-v3 editor can reach this path.
// Chromium can leave its initial surrounding-text snapshot unchanged while typing.
void suggestLocal(){
#ifdef MYKB_FROZEN_QUALIFICATION
    if(frozenQualification&&active&&!sensitive&&valid){frozenQualification->typed(editorGeneration,shown);return;}
#endif
    cycle=-1;
    stale=false;
    optimistic=true;
    words=!predictions() || shown.isEmpty()?QStringList():providerSuggestions(shown);
    suffix=prefixOf(shown);
    words.removeIf([](const QString &w){return !w.startsWith(suffix,Qt::CaseInsensitive);});
    if(predictions() && words.isEmpty() && !suffix.isEmpty())words.append(suffix);
    paint();
}
bool correctSpace(){
#ifdef MYKB_FROZEN_QUALIFICATION
    if(frozenQualification)return false;
#endif
    if(!(assistance & spellcheck) || !typed || !valid || stale || optimistic || retry.matches(shown))return false;
    auto raw=prefixOf(shown);
    if(raw.isEmpty() || settings->value("skip/"+raw.toLower(),false).toBool())return false;
    auto fix=model.correction(shown);
    if(fix.score<settings->value("threshold",.98).toDouble()-.06 || fix.word.isEmpty())return false;
    if(raw.front().isUpper())fix.word[0]=fix.word.at(0).toUpper();
    commit(fix.word+" ",raw);
    undoFrom=raw;undoAfter=shown;typed=false;
    refresh->start(28);
    return true;
}
void forwardKey(uint32_t time,uint32_t code,uint32_t state){
    zwp_virtual_keyboard_v1_key(passthrough,time,code,state);
    flushDisplay();
}
void key(void*,Grab *source,uint32_t,uint32_t time,uint32_t code,uint32_t down){
    if(source!=grab || !active || sensitive) return;
    if(voiceKey && code==voiceKey){
        if(!down){heldKeys.remove(code);voiceKey=0;finishVoice();}
        return;
    }
    // A held physical key keeps the first press's owner, even if a different
    // suggestion is accepted or the modifier state changes before release.
    if(!down){
        if((code==KEY_LEFTMETA || code==KEY_RIGHTMETA) && voiceKey)finishVoice();
        auto it=heldKeys.find(code);
        // Unknown releases may belong to a physical press before this grab.
        const bool consumed=it!=heldKeys.end() && it.value()==KeyOwner::Consumed;
        if(it!=heldKeys.end())heldKeys.erase(it);
        if(!consumed)forwardKey(time,code,down);
        return;
    }
    if(auto it=heldKeys.constFind(code);it!=heldKeys.cend()){
        if(it.value()==KeyOwner::Forwarded)forwardKey(time,code,down);
        return;
    }
    if(((valid && !stale && !composing) || contextlessVoiceAllowed()) && mods==(1u<<6) && layout){
        auto binding=settings->value("dictateKey","W").toString();
        auto letter=QChar(ushort(xkb_state_key_get_utf32(layout,code+8))).toUpper();
        if(binding.size()==1 && letter==binding.front()){
            heldKeys.insert(code,KeyOwner::Consumed);
            beginVoice(code,{},!valid);
            return;
        }
    }
    if(decoder && code!=KEY_LEFTMETA && code!=KEY_RIGHTMETA){cancelVoice();paint();}
    if(valid && !stale && code!=KEY_LEFTSHIFT && code!=KEY_RIGHTSHIFT){
        auto c=layout?xkb_state_key_get_utf32(layout,code+8):0;
        bool letter=!(mods&~1u) && ((c>='a' && c<='z') || (c>='A' && c<='Z'));
        if(editKey(!mods && code==KEY_BACKSPACE,!mods && code==KEY_SPACE,letter)){
            heldKeys.insert(code,KeyOwner::Consumed);return;
        }
    }
    if(!stale && !mods && !words.isEmpty() && (code==KEY_TAB || code==KEY_ESC)){
        refresh->stop();
        heldKeys.insert(code,KeyOwner::Consumed);
        bool cancel=code==KEY_ESC;
        if(cancel && cycle<0){hide();return;}
        if(cycle<0){
            original=optimistic || acceptedAt==shown?QString():prefixOf(shown);
            left=shown.chopped(original.size());
        }
        QString remove=cycle<0?original:inserted;
        cycle=(cycle+1)%words.size();
        inserted=cancel?original:words[cycle].mid(optimistic?suffix.size():0);
        if(!cancel && !left.isEmpty() && left==acceptedAt)inserted.prepend(' ');
        if(!optimistic && remove==inserted){
            typed=false;
            if(cancel)hide();else paint();
            return;
        }
        if(optimistic){
            // An editor with delayed surrounding-text cannot safely delete a prior commit.
            // Keep only the completion suffix in the IME composition until accepted.
            auto bytes=inserted.toUtf8();
            composing=!cancel;
            zwp_input_method_v2_set_preedit_string(method,bytes.constData(),bytes.size(),bytes.size());
        } else {
            if(!remove.isEmpty())zwp_input_method_v2_delete_surrounding_text(method,remove.toUtf8().size(),0);
            zwp_input_method_v2_commit_string(method,inserted.toUtf8().constData());
        }
        zwp_input_method_v2_commit(method,serial);
        editing=!optimistic;
        shown=pending=(left+inserted).right(120);
        typed=false;
        if(cancel) hide(); else {paint();refresh->start(45);}
        return;
    }
    // MyWM verifies time, key, state and the editor generation of every return.
    heldKeys.insert(code,KeyOwner::Forwarded);
    if(code!=KEY_LEFTSHIFT && code!=KEY_RIGHTSHIFT && code!=KEY_LEFTMETA && code!=KEY_RIGHTMETA){
        const auto ch=layout?xkb_state_key_get_utf32(layout,code+8):0;
        const bool accepted=cycle>=0 || (!acceptedAt.isEmpty() && acceptedAt==shown);
        const bool separate=accepted && !(mods&~1u) && QChar::isLetterOrNumber(ch);
        acceptedAt.clear();
        if(cycle>=0 && !(mods&~1u) && code!=KEY_BACKSPACE && code!=KEY_DELETE)
            learnWord(shown,true);
        if(composing || separate){
            if(composing)zwp_input_method_v2_set_preedit_string(method,"",0,0);
            const auto value=(composing?inserted:QString())+(separate?" ":"");
            zwp_input_method_v2_commit_string(method,value.toUtf8().constData());
            zwp_input_method_v2_commit(method,serial);
            composing=false;
            if(separate)shown=(shown+" ").right(120);
        }
        cycle=-1;
        forwardKey(time,code,down);
        refresh->start(28);
        if(!valid)return;
        if((mods&~1u)==0 && ((ch>='a' && ch<='z') || (ch>='A' && ch<='Z') || ch==' ' || ch==39)){
            if(ch==' ' && typed && !prefixOf(shown).isEmpty())completed=shown;
            typed=ch!=' ';
            shown=(shown+QChar(ushort(ch))).right(120);
            suggestLocal();
        } else if(!mods && code==KEY_BACKSPACE && !shown.isEmpty()){
            edited.clear();rememberErase();shown.chop(1);suggestLocal();
        } else {
            typed=false;completed.clear();stale=true;cycle=-1;shown.clear();words.clear();paint();
        }
        return;
    }
    forwardKey(time,code,down);
}
const zwp_input_method_keyboard_grab_v2_listener keys={
    [](void*,Grab*,uint32_t format,int fd,uint32_t size){
        if(layout){xkb_state_unref(layout);layout=nullptr;}
        if(format==WL_KEYBOARD_KEYMAP_FORMAT_XKB_V1 && size>1 && size<=1048576){
            auto data=mmap(nullptr,size,PROT_READ,MAP_PRIVATE,fd,0);
            if(data!=MAP_FAILED){
                auto ctx=xkb_context_new(XKB_CONTEXT_NO_FLAGS);
                auto map=xkb_keymap_new_from_buffer(ctx,static_cast<const char*>(data),size-1,XKB_KEYMAP_FORMAT_TEXT_V1,XKB_KEYMAP_COMPILE_NO_FLAGS);
                if(map){layout=xkb_state_new(map);xkb_keymap_unref(map);}
                xkb_context_unref(ctx);
                munmap(data,size);
            }
        }
        zwp_virtual_keyboard_v1_keymap(passthrough,format,fd,size);close(fd);
    },key,
    [](void*,Grab*,uint32_t,uint32_t depressed,uint32_t latched,uint32_t locked,uint32_t group){mods=depressed|latched;if(layout)xkb_state_update_mask(layout,depressed,latched,locked,0,0,group);},
    [](void*,Grab*,int,int){}
};
void showPredictions(){
#ifdef MYKB_FROZEN_QUALIFICATION
    if(frozenQualification&&active&&!sensitive&&valid){frozenQualification->typed(editorGeneration,shown);return;}
#endif
    words=!predictions() || shown.isEmpty()?QStringList():providerSuggestions(shown);
    if(predictions() && words.isEmpty() && !prefixOf(shown).isEmpty())words.append(prefixOf(shown));
    paint();
}
void done(void*,Method*){
    ++serial;
    if(!active || sensitive){release();return;}
    editorReady=true;
    if(!grab){
        grab=zwp_input_method_v2_grab_keyboard(method);
        zwp_input_method_keyboard_grab_v2_add_listener(grab,&keys,nullptr);
    }
    // Content hints are double-buffered and can change without a text update.
    const bool changed=(assistance ^ pendingAssistance) & completion;
    assistance=pendingAssistance;
    if(changed && !predictions()){
        if(composing){
            zwp_input_method_v2_set_preedit_string(method,"",0,0);
            zwp_input_method_v2_commit(method,serial);
            composing=false;
            shown=left;
            if(!received)pending=shown;
        }
        cycle=-1;acceptedAt.clear();paint();
    }
    if(!received){
        if(changed && predictions() && valid && !stale){
            if(optimistic)suggestLocal();else showPredictions();
        }
        if(editing){editing=false;refresh->start(5);}
        return;
    }
    editing=false;
    received=false;
    if(decoder && (!valid || pending!=voiceAnchor))cancelVoice();
    if(!valid){finishEdited();erasedWord.clear();erasedLeft.clear();forgetEdit();retry={};hide();shown.clear();stale=true;typed=false;completed.clear();return;}
    if(!selection.isEmpty()){
        auto raw=prefixOf(pending);
        if(pending.chopped(raw.size()).right(80)==selectionLeft && tail==selectionRight){
            erasedWord=selection;erasedLeft=selectionLeft;erasedWhen.start();
            if(!raw.isEmpty() && raw!=selection)edited=pending;
        }
        selection.clear();
    }
    if(!completed.isEmpty()){
        edited.clear();
        if(pending==shown && pending.contains(completed+" "))learnWord(completed,false);
        completed.clear();
    }
    if(pending!=shown && cycle<0){
        if(edited!=pending)finishEdited();
        if(pending.chopped(prefixOf(pending).size()).right(80)!=erasedLeft.right(80))erasedWord.clear();
        typed=false;acceptedAt.clear();forgetEdit();
    }
    if(typed && !erasedWord.isEmpty() && !prefixOf(pending).isEmpty() &&
        pending.chopped(prefixOf(pending).size()).right(80)==erasedLeft.right(80))edited=pending;
    if(optimistic && pending==shown && cycle<0){
        optimistic=false;
        words=predictions()?providerSuggestions(shown):QStringList();
        if(predictions() && words.isEmpty() && !suffix.isEmpty())words.append(suffix);
        paint();
        return;
    }
    if(composing && (pending==left || pending==shown))return;
    composing=false;
    if(shown==pending && !stale && !(changed && predictions()) && (!floating || surface)){
        if(cycle<0)optimistic=false;
        return;
    }
    optimistic=false;
    stale=false;
    cycle=-1;shown=pending;
    showPredictions();
}
const zwp_input_method_v2_listener methods={
    [](void*,Method*){
        release();active=true;sensitive=false;
        static QString previous,previousPeer;
        auto checkpoint=batches::checkpoint(batches::forEngine(base.engine));
        base.restore(checkpoint);
        auto events=readFile(eventsFile()),peer=checkpoint["phone"].toString();
        if(!model.engine.bank || model.generation!=base.generation || events!=previous || peer!=previousPeer){
            model=base;
            model.apply(events,false);
            if(validWeights(versionKey,peer))model.apply(peer,true);
            previous=events;previousPeer=peer;
        }
        auto local=Update::local(*settings,batches::forEngine(model.engine));
        model.samples=qMax(0,local.n-model.engine.examples);model.delta=local.values.mid(0,9);

    },
    [](void*,Method*){if(active && !sensitive)finishEdited();active=false;release();},
    [](void*,Method*,const char *text,uint32_t cursor,uint32_t anchor){
        // Once a client supplies surrounding state, never reinterpret an
        // invalid or stale snapshot as absence. A pending contextless hold
        // cannot outlive that change in editor semantics.
        surroundingSeen=true;
        if(contextlessVoicePending())cancelVoice();
        received=true;
        auto n=strlen(text);
        valid=active && cursor==anchor && cursor<=n && n<=4000 && (cursor==n || !QString::fromUtf8(text+cursor).at(0).isLetterOrNumber());
        tail=cursor<=n && n<=4000?QString::fromUtf8(text+cursor).left(32):QString();
        if(!sensitive && cursor==anchor && cursor<n && n<=4000 && !valid){
            auto left=QString::fromUtf8(text,cursor).right(120);
            auto first=prefixOf(left);
            auto right=QString::fromUtf8(text+cursor);
            auto rest=right.left(33);
            int count=0;
            while(count<rest.size() && rest[count].isLetter())++count;
            auto base=left.chopped(first.size()).right(80);
            auto after=right.mid(count,32);
            if(base!=selectionLeft || after!=selectionRight || selection.isEmpty()){
                selection=first+rest.left(count);selectionLeft=base;selectionRight=after;
            }
        }
        if(!sensitive && cursor!=anchor && qMax(cursor,anchor)<=n && n<=4000){
            auto start=qMin(cursor,anchor),end=qMax(cursor,anchor);
            auto selected=QString::fromUtf8(text+start,end-start);
            auto left=QString::fromUtf8(text,start).right(80);
            auto right=QString::fromUtf8(text+end).left(32);
            selection.clear();
            if(selected.size()<=32 && prefixOf(selected)==selected && prefixOf(left).isEmpty() &&
                (right.isEmpty() || !right.front().isLetter())){
                selection=selected;selectionLeft=left;selectionRight=right;
            }
        }
        pending=valid?QString::fromUtf8(text,cursor).right(120):QString();
    },
    [](void*,Method*,uint32_t){},
    [](void*,Method*,uint32_t hint,uint32_t purpose){
        if((editorHint!=hint || editorPurpose!=purpose) && contextlessVoicePending())cancelVoice();
        editorHint=hint;editorPurpose=purpose;
        pendingAssistance=assistanceFor(hint);
        sensitive=(hint & (64|128)) || (purpose!=0 && purpose!=1 && purpose!=2 && purpose!=11);
    },done,[](void*,Method*){release();std::exit(2);}
};
const wl_registry_listener globals={
    [](void*,wl_registry *reg,uint32_t id,const char *name,uint32_t version){
#define BIND(var,type) if(!strcmp(name,type##_interface.name))var=static_cast<type*>(wl_registry_bind(reg,id,&type##_interface,1))
        if(!strcmp(name,wl_compositor_interface.name))
            compositor=static_cast<wl_compositor*>(wl_registry_bind(reg,id,&wl_compositor_interface,qMin(version,6u)));
        if(!strcmp(name,wl_output_interface.name)){
            auto *output=static_cast<wl_output*>(wl_registry_bind(reg,id,&wl_output_interface,qMin(version,2u)));
            outputs[id]=output;wl_output_add_listener(output,&outputEvents,nullptr);
        }
        BIND(shm,wl_shm);BIND(seat,wl_seat);
        BIND(manager,zwp_input_method_manager_v2);BIND(keyboardManager,zwp_virtual_keyboard_manager_v1);
        BIND(fractionalManager,wp_fractional_scale_manager_v1);BIND(viewporter,wp_viewporter);
#undef BIND
    },[](void*,wl_registry*,uint32_t id){
        if(auto *output=outputs.take(id)){
            enteredOutputs.remove(output);outputScales.remove(output);wl_output_destroy(output);repaintScale();
        }
    }
};
}
#ifdef MYKB_FROZEN_QUALIFICATION
void mykbAttachFrozenQualificationForFixture(std::unique_ptr<FrozenProviderQualification> trial){attachFrozenQualification(std::move(trial));}
#endif
#ifdef MYKB_PACKAGED
extern "C" __attribute__((visibility("default"))) int mykb_ime_main(int argc,char **argv){
#else
int main(int argc,char **argv){
#endif
    if(!getenv("WAYLAND_SOCKET") || getuid()==0)return 1;
    display=wl_display_connect(nullptr);if(!display)return 2;
    qputenv("QT_QPA_PLATFORM","offscreen");
    QApplication app(argc,argv);
    smallthingz::DesktopUi ui(app);
    ProviderPreferences prefs(dataDir()+"/settings.ini");
    settings=&prefs;
    TrainingPublication training;publication=&training;
    if(qEnvironmentVariableIsSet("MYWM_DICTATION")){
        auto control=new QSocketNotifier(0,QSocketNotifier::Read,&app);
        QObject::connect(control,&QSocketNotifier::activated,&app,[]{controlEvent();});
        announceShortcut();
    }
    ui.setThemeMode(smallthingz::ThemeMode(prefs.value("theme").toInt()));
    palette=app.palette();
    // Resolve the font and populate glyph caches outside the key handler.
    QImage warm(324,34,QImage::Format_RGB32);
    {QPainter painter(&warm);auto font=painter.font();font.setPixelSize(15);painter.setFont(font);
     painter.drawText(warm.rect(),Qt::AlignCenter,"abcdefghijklmnopqrstuvwxyz");}
    SwipeSupplement late; supplement=&late;
    Keybed keyboard;
    bed=&keyboard;bed->resize(columns,rows);bed->tap=tap;
    floating=prefs.value("floating").toBool();
    bed->preview=[&](const Trace &path){
        if(!active || sensitive || !valid)return QString();
#ifdef MYKB_FROZEN_QUALIFICATION
        if(frozenQualification)return frozenQualification->gesture(editorGeneration,path,false);
#endif
        if(!glide.ready)glide.initWith(prefs,batches::forEngine(model.engine));
        return glide.decodeWith(path,model,prefs).value(0).word;
    };
    bed->swipe=[&](Trace path,bool upper){
        if(!active || sensitive || !valid || path.size()<2)return;
#ifdef MYKB_FROZEN_QUALIFICATION
        if(frozenQualification){(void)frozenQualification->gesture(editorGeneration,path,true);return;}
#endif
        if(!glide.ready)glide.initWith(prefs,batches::forEngine(model.engine));
        auto matches=glide.decodeWith(path,model,prefs);
        if(matches.isEmpty())return;
        auto word=matches.first().word;
        if(upper && !word.isEmpty())word[0]=word[0].toUpper();
        forgetEdit();
        bool separate=!acceptedAt.isEmpty() && acceptedAt==shown;
        acceptedAt.clear();optimistic=false;
        swiped=word+" ";swipeOptions=matches;swipePath=path;
        commit((separate?" ":"")+swiped);
        swipeAfter=shown;typed=false;
        words.clear();
        for(int rank:{1,0,2}){
            auto option=matches.value(rank).word;
            if(upper && !option.isEmpty())option[0]=option[0].toUpper();
            words.append(option);
        }
        paint();
        if(matches.size()!=3 || !late.ready())return;
        const auto trace=resample(path);
        late.submit(trace,[trace,upper,editor=editorGeneration,original=words,after=swipeAfter,
                           bank=std::weak_ptr(model.engine.bank)](QString extra){
            if(!active || sensitive || !valid || stale || !floating || editor!=editorGeneration ||
               swiped.isEmpty() || after!=swipeAfter || after!=shown || original!=words ||
               bank.lock()!=model.engine.bank || swipeOptions.size()!=3)return;
            if(!kb::improvesThird(model.engine,trace,{swipeOptions[0].word.toStdString(),
                swipeOptions[1].word.toStdString(),swipeOptions[2].word.toStdString()},extra.toStdString()))return;
            if(upper&&!extra.isEmpty())extra[0]=extra[0].toUpper();
            thirdFromC=true;words[2]=extra;paint();flushDisplay();
        });
    };
    auto registry=wl_display_get_registry(display);
    wl_registry_add_listener(registry,&globals,nullptr);
    if(wl_display_roundtrip(display)<0 || !seat || !manager || !keyboardManager || !shm || !compositor)return 4;
    wl_seat_add_listener(seat,&seatEvents,nullptr);
    passthrough=zwp_virtual_keyboard_manager_v1_create_virtual_keyboard(keyboardManager,seat);
    method=zwp_input_method_manager_v2_get_input_method(manager,seat);
    zwp_input_method_v2_add_listener(method,&methods,nullptr);
    QSocketNotifier socket(wl_display_get_fd(display),QSocketNotifier::Read);
    QSocketNotifier writable(wl_display_get_fd(display),QSocketNotifier::Write);
    writable.setEnabled(false);
    displayReadNotifier=&socket;displayWriteNotifier=&writable;
    ProviderTermination termination;
    QObject::connect(&writable,&QSocketNotifier::activated,[]{flushDisplay();});
    QObject::connect(&socket,&QSocketNotifier::activated,[&]{
        if(wl_display_dispatch(display)<0){stopDisplay();return;}
        flushDisplay();
    });
    // Chromium publishes its caret and surrounding text on IME done.
    // Only probe after a forwarded key, never during a live preedit.
    QTimer probe;
    refresh=&probe;
    probe.setSingleShot(true);
    QObject::connect(&probe,&QTimer::timeout,[]{
        if(!active || sensitive || composing)return;
        zwp_input_method_v2_set_preedit_string(method,"",0,0);
        zwp_input_method_v2_commit(method,serial);
        flushDisplay();
    });
    // Keep the raster palette in step with the effective application theme,
    // even when preferences are unchanged. One late owner shares DesktopUi's
    // settled revision; hidden popups update only the cache.
    const auto refreshPalette=[]{
        const auto current=QApplication::palette();
        if(current==palette)return false;
        palette=current;
        return true;
    };
    ui.observeRevision(keyboard,[refreshPalette](smallthingz::EffectiveThemeRevision change){
        if(change.paletteChanged && refreshPalette() && surface){paint();flushDisplay();}
    });
    auto applyPreferences=[&]{
        announceShortcut();
        bool enabled=prefs.value("floating").toBool();
        auto mode=smallthingz::ThemeMode(prefs.value("theme").toInt());
        const bool floatingChanged=enabled!=floating;
        if(!floatingChanged && mode==ui.themeMode())return;
        floating=enabled;
        ui.setThemeMode(mode);
        // A preference transition draws synchronously when needed. The
        // later coalesced observer sees the same cache and cannot draw twice.
        const bool paletteChanged=refreshPalette();
        if(floatingChanged || (surface && paletteChanged)){paint();flushDisplay();}
    };
    prefs.onChanged(&app,applyPreferences);
    QTimer sync;
    QObject::connect(&sync,&QTimer::timeout,[&]{prefs.refresh();applyPreferences();});
    sync.start(500);
    // The Wayland registry and basic input are ready before touching the network.
    keyboardModels::Loader loader(&app,[&](auto bank){
        Predictor fresh;fresh.engine.bank=std::move(bank);
        fresh.restore(batches::checkpoint(batches::forEngine(fresh.engine)));
        late.invalidate();
        if(keyboardModels::frozen::supplementEnabled)late.warm();
        base=std::move(fresh);model=base;
        model.apply(readFile(eventsFile()),false);
        auto peer=batches::checkpoint(batches::forEngine(model.engine))["phone"].toString();
        if(validWeights(versionKey,peer))model.apply(peer,true);
        auto local=Update::local(prefs,batches::forEngine(model.engine));
        model.samples=qMax(0,local.n-model.engine.examples);model.delta=local.values.mid(0,9);
        // Retire the old gesture engine before it can consume new model handles.
        glide.engine=kb::Engine{};glide.repairs.clear();glide.ready=false;
        if(active && !sensitive){showPredictions();flushDisplay();}
#ifdef MYKB_PACKAGED
    },QString{});
#else
    },QCoreApplication::applicationDirPath()+"/assets");
#endif
    if(!flushDisplay()){
        wl_display_disconnect(display);
        return 5;
    }
    app.exec();
    late.invalidate();supplement=nullptr;
    socket.setEnabled(false);writable.setEnabled(false);
    displayReadNotifier=displayWriteNotifier=nullptr;
    wl_display_disconnect(display);
    const auto deadline=std::chrono::steady_clock::now()+std::chrono::milliseconds(1500);
    training.beginFinish();prefs.beginFinish();
    auto trainingResult=training.finishUntil(deadline);
    if(!trainingResult.done || trainingResult.rejected){
        std::fprintf(stderr,"Keyboard training queue retired %zu/%zu accepted jobs, rejected %zu\n",
                     trainingResult.retired,trainingResult.accepted,trainingResult.rejected);
        if(!trainingResult.done)std::_Exit(5);
    }
    auto pending=prefs.finishUntil(deadline);
    if(pending==ProviderPreferences::Shutdown::Busy)std::_Exit(5);
    return pending==ProviderPreferences::Shutdown::Complete && !trainingResult.rejected?0:5;
}
