// MyWM starts this process on a private Wayland connection as the desktop user.
#include "predict.h"
#include "theme.h"
#include <sys/mman.h>
#include <unistd.h>
#include <linux/input-event-codes.h>
#include <wayland-client.h>
#include "input-method-unstable-v2.h"
#include "virtual-keyboard-unstable-v1.h"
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
zwp_input_popup_surface_v2 *popup;
uint32_t serial,mods,consumed;
bool active,sensitive,valid;
QString pending,shown,original,inserted,left;
QStringList words;
int cycle=-1;
Predictor base,model;
QPalette palette;
const wl_buffer_listener releaseBuffer={[](void*,wl_buffer *b){wl_buffer_destroy(b);}};
const zwp_input_popup_surface_v2_listener position={[](void*,auto*,int,int,int,int){}};
void hide(){
    if(popup) zwp_input_popup_surface_v2_destroy(popup);
    if(surface) wl_surface_destroy(surface);
    popup=nullptr;surface=nullptr;
    words.clear();cycle=-1;inserted.clear();original.clear();left.clear();
}
void paint(){
    if(words.isEmpty()){hide();return;}
    constexpr int h=32;
    int w=words.size()*108;
    int fd=memfd_create("mykb-choices",MFD_CLOEXEC);
    if(fd<0){hide();return;}
    QImage im(w,h,QImage::Format_RGB32);
    im.fill(palette.base().color());
    QPainter p(&im);
    auto f=p.font();f.setPixelSize(15);p.setFont(f);
    for(int i=0;i<words.size();i++){
        QRect box(i*108,0,108,h);
        if(i==cycle)p.fillRect(box,palette.highlight());
        p.setPen((i==cycle?palette.highlightedText():palette.text()).color());
        p.drawText(box,Qt::AlignCenter,p.fontMetrics().elidedText(words[i],Qt::ElideRight,100));
    }
    p.end();
    if(write(fd,im.bits(),im.sizeInBytes())!=im.sizeInBytes()){close(fd);hide();return;}
    auto pool=wl_shm_create_pool(shm,fd,im.sizeInBytes());
    auto buf=wl_shm_pool_create_buffer(pool,0,w,h,4*w,WL_SHM_FORMAT_XRGB8888);
    wl_shm_pool_destroy(pool);close(fd);
    wl_buffer_add_listener(buf,&releaseBuffer,nullptr);
    if(!popup){
        surface=wl_compositor_create_surface(compositor);
        auto empty=wl_compositor_create_region(compositor);
        wl_surface_set_input_region(surface,empty);wl_region_destroy(empty);
        popup=zwp_input_method_v2_get_input_popup_surface(method,surface);
        zwp_input_popup_surface_v2_add_listener(popup,&position,nullptr);
    }
    wl_surface_attach(surface,buf,0,0);wl_surface_damage(surface,0,0,w,h);wl_surface_commit(surface);
}
void release(){
    hide();pending.clear();shown.clear();valid=false;mods=consumed=0;
    if(grab) zwp_input_method_keyboard_grab_v2_release(grab);
    grab=nullptr;
}
void key(void*,Grab *source,uint32_t,uint32_t time,uint32_t code,uint32_t down){
    if(source!=grab || !active || sensitive) return;
    if(!down && code==consumed){consumed=0;return;}
    if(down && !mods && !words.isEmpty() && (code==KEY_TAB || code==KEY_ESC)){
        consumed=code;
        bool cancel=code==KEY_ESC;
        if(cancel && cycle<0){hide();return;}
        if(cycle<0){original=prefixOf(shown);left=shown.chopped(original.size());}
        QString remove=cycle<0?original:inserted;
        cycle=(cycle+1)%words.size();
        inserted=cancel?original:words[cycle]+" ";
        if(!remove.isEmpty())zwp_input_method_v2_delete_surrounding_text(method,remove.toUtf8().size(),0);
        zwp_input_method_v2_commit_string(method,inserted.toUtf8().constData());
        zwp_input_method_v2_commit(method,serial);
        shown=pending=(left+inserted).right(120);
        if(cancel) hide(); else paint();
        return;
    }
    // MyWM verifies time, key, state and the editor generation of every return.
    if(down && code!=KEY_LEFTSHIFT && code!=KEY_RIGHTSHIFT){
        if(cycle>=0 && !mods && code!=KEY_BACKSPACE && code!=KEY_DELETE && code!=KEY_LEFTCTRL &&
           code!=KEY_RIGHTCTRL && code!=KEY_LEFTALT && code!=KEY_RIGHTALT && code!=KEY_LEFTMETA && code!=KEY_RIGHTMETA)
            record(left+inserted.trimmed(),"",true);
        hide();
    }
    zwp_virtual_keyboard_v1_key(passthrough,time,code,down);
}
const zwp_input_method_keyboard_grab_v2_listener keys={
    [](void*,Grab*,uint32_t format,int fd,uint32_t size){zwp_virtual_keyboard_v1_keymap(passthrough,format,fd,size);close(fd);},key,
    [](void*,Grab*,uint32_t,uint32_t depressed,uint32_t latched,uint32_t,uint32_t){mods=depressed|latched;},
    [](void*,Grab*,int,int){}
};
void done(void*,Method*){
    ++serial;
    if(!active || sensitive || !valid){release();return;}
    if(shown==pending) return;
    hide();shown=pending;
    if(shown.isEmpty()) return;
    words=model.suggest(shown);
    if(words.isEmpty())return;
    if(!grab){
        grab=zwp_input_method_v2_grab_keyboard(method);
        zwp_input_method_keyboard_grab_v2_add_listener(grab,&keys,nullptr);
    }
    paint();
}
const zwp_input_method_v2_listener methods={
    [](void*,Method*){
        release();active=true;sensitive=false;
        model=base;model.apply(readFile(eventsFile()),false);
        auto peer=readFile(peerFile());if(validWeights(versionKey,peer))model.apply(peer,true);
        QSettings prefs(dataDir()+"/settings.ini",QSettings::IniFormat);
        auto local=Update::local(prefs);
        model.net.samples=local.n;model.net.delta=local.values.mid(0,9);
        model.net.peer=Update::parse(prefs.value("remoteNet").toString()).value_or(Update{});
    },
    [](void*,Method*){active=false;release();},
    [](void*,Method*,const char *text,uint32_t cursor,uint32_t anchor){
        auto n=strlen(text);
        valid=active && cursor==anchor && cursor<=n && n<=4000 && (cursor==n || !QString::fromUtf8(text+cursor).at(0).isLetterOrNumber());
        pending=valid?QString::fromUtf8(text,cursor).right(120):QString();
    },
    [](void*,Method*,uint32_t){},
    [](void*,Method*,uint32_t hint,uint32_t purpose){
        sensitive=(hint & (64|128)) || (purpose!=0 && purpose!=1 && purpose!=2 && purpose!=11);
    },done,[](void*,Method*){release();std::exit(2);}
};
const wl_registry_listener globals={
    [](void*,wl_registry *reg,uint32_t id,const char *name,uint32_t){
#define BIND(var,type) if(!strcmp(name,type##_interface.name))var=static_cast<type*>(wl_registry_bind(reg,id,&type##_interface,1))
        BIND(compositor,wl_compositor);BIND(shm,wl_shm);BIND(seat,wl_seat);
        BIND(manager,zwp_input_method_manager_v2);BIND(keyboardManager,zwp_virtual_keyboard_manager_v1);
#undef BIND
    },[](void*,wl_registry*,uint32_t){}
};
}
int main(int argc,char **argv){
    if(!getenv("WAYLAND_SOCKET") || getuid()==0)return 1;
    auto display=wl_display_connect(nullptr);if(!display)return 2;
    qputenv("QT_QPA_PLATFORM","offscreen");
    QApplication app(argc,argv);
    smallthingz::SystemPalette::apply();
    palette=neutral(app.palette(),QSettings(dataDir()+"/settings.ini",QSettings::IniFormat).value("theme").toInt());
    auto assets=QCoreApplication::applicationDirPath()+"/assets";
    base.seed(assets);
    if(base.vocab.isEmpty())return 3;
    auto registry=wl_display_get_registry(display);
    wl_registry_add_listener(registry,&globals,nullptr);
    if(wl_display_roundtrip(display)<0 || !seat || !manager || !keyboardManager || !shm || !compositor)return 4;
    passthrough=zwp_virtual_keyboard_manager_v1_create_virtual_keyboard(keyboardManager,seat);
    method=zwp_input_method_manager_v2_get_input_method(manager,seat);
    zwp_input_method_v2_add_listener(method,&methods,nullptr);
    while(wl_display_dispatch(display)>=0){}
    wl_display_disconnect(display);
}
