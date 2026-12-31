#pragma once
#include "glide.h"
#include "theme.h"
#include <smallthingz/swipe_preview.hpp>

class Keybed:public QWidget {
    QVector<QPair<QRectF,QString>> keys;
    bool upper=false,locked=false;
    int layer=0;
    QPointF start;
    QString down;
    Trace trace;
    QPolygonF trail;
    QElapsedTimer shifted,previewTime,strokeTime;
    QString guess;
    QTimer repeat;
    bool moved=false,held=false;
    int dx=0;
    QSize layoutSize;
    int layoutLayer=-1;
    bool layoutLocked=false;
    void layoutKeys() {
        if(layoutSize==size() && layoutLayer==layer && layoutLocked==locked)return;
        layoutSize=size();layoutLayer=layer;layoutLocked=locked;
        keys.clear();
        const double unit=width()/10., h=height()/4.;
        auto add=[&](double x,int y,double w,QString s){keys.append({QRectF(x*unit,y*h,w*unit,h),s});};
        QStringList rows=qwerty;
        if(layer==1) rows={"1234567890","@#%&-+()/","*!?'\":;"};
        if(layer==2) rows={"~`|•√π÷×{}","£¥^°=<>[]","_$€\\©®…"};
        if(layer==3) rows={"😀 😄 😂 🥹 😍 😘 😅 😎 🥰 😭","🤔 😬 🙃 😤 🤯 🤣 😌 🫡 🫠","👍 👏 🙏 🔥 ❤️ ✨ 💯"};
        for(int i=0;i<3;i++) {
            QStringList labels;
            if(layer==3) labels=rows[i].split(' ');
            else for(auto c:rows[i]) labels.append(QString(c));
            for(int j=0;j<labels.size();j++) add((10-labels.size())*.5+j,i,1,labels[j]);
        }
        add(0,2,1.5,layer==0?(locked?"Caps":"Shift"):layer==1?"Symbols":layer==2?"123":"ABC");
        add(8.5,2,1.5,"Backspace");
        add(0,3,1.5,layer?"ABC":"?123");
        add(1.5,3,1,",");add(2.5,3,1.15,"Emoji");add(3.65,3,3.7,"Space");add(7.35,3,1,".");add(8.35,3,1.65,"Enter");
    }
    QPointF point(QPointF pos) const {return {10*pos.x()/width()-.5,4*pos.y()/height()-.5};}
    void paintEvent(QPaintEvent *event) override {
        layoutKeys();
        QPainter p(this);
        p.setRenderHint(QPainter::Antialiasing);
        auto pal=palette();
        const bool compact=width()<420 || height()<180;
        const qreal gap=compact?1.5:2.5;
        const int letterSize=qBound(15,qMin(width()/16,height()/8),23);
        const bool dark=pal.window().color().lightness()<128;
        auto mix=smallthingz::SystemPalette::mix;
        const auto bed=mix(pal.window().color(),pal.windowText().color(),dark?.015:.065);
        const auto letter=dark?mix(bed,pal.windowText().color(),.14):pal.base().color();
        const auto control=mix(bed,pal.windowText().color(),dark?.065:.09);
        p.fillRect(rect(),bed);
        for(auto &[rect,key]:keys) {
            if(!event->rect().intersects(rect.toAlignedRect()))continue;
            bool active=key=="Enter" || key==down || ((key=="Shift" || key=="Caps") && upper);
            auto r=rect.adjusted(gap,gap,-gap,-gap);
            p.setPen(Qt::NoPen);
            bool action=key.size()>1 && key!="Space" && (layer!=3 || key.front().isLetter());
            p.setBrush(active?pal.highlight():QBrush(action?control:letter));
            p.drawRoundedRect(r,compact?6:9,compact?6:9);
            auto ink=(action || dark)?pal.windowText().color():pal.text().color();
            p.setPen(active?pal.highlightedText().color():ink);
            auto f=font();
            f.setPixelSize(key.size()==1?letterSize:compact?12:14);
            p.setFont(f);
            static const QMap<QString,QString> symbols{
                {"Shift","⇧"},{"Caps","⇪"},{"Backspace","⌫"},{"Enter","↵"},{"Emoji","☺"},{"Space","space"}};
            if(symbols.contains(key)){
                f.setPixelSize(key=="Space"?13:qMin(20,letterSize));p.setFont(f);
                p.drawText(r,Qt::AlignCenter,symbols.value(key));
                continue;
            }
            auto icon=key=="Symbols"?QIcon::fromTheme("view-refresh"):QIcon{};
            if(!icon.isNull()) {
                auto box=QRect(0,0,22,22);box.moveCenter(r.center().toPoint());
                icon.paint(&p,box);
            } else {
                if(key.size()>4){f.setPixelSize(12);p.setFont(f);}
                p.drawText(r,Qt::AlignCenter,upper && key.size()==1?key.toUpper():key);
            }
            if(!layer && key.size()==1 && qwerty[0].contains(key) && r.width()>=34 && r.height()>=34) {
                p.setPen(active?pal.highlightedText().color():pal.placeholderText().color());f.setPixelSize(compact?9:11);p.setFont(f);
                p.drawText(r.adjusted(0,2,-5,0),Qt::AlignRight|Qt::AlignTop,QString::number((qwerty[0].indexOf(key)+1)%10));
            }
        }
        if(moved) {
            p.setPen(QPen(pal.windowText(),3,Qt::SolidLine,Qt::RoundCap,Qt::RoundJoin));
            p.drawPolyline(trail);
            if(!trail.isEmpty())smallthingz::drawSwipePreview(p,trail.last(),size(),guess);
        }
    }
    void mousePressEvent(QMouseEvent *e) override {
        if(e->button()!=Qt::LeftButton) return;
        cancelPress();
        layoutKeys();
        guess.clear();previewTime.invalidate();
        start=e->position();moved=held=false;dx=0;
        for(auto &[r,s]:keys) if(r.contains(start)) {down=s;break;}
        if(!layer && down.size()==1 && qwerty[0].contains(down)) repeat.start(420);
        trace=Trace{};strokeTime.start();trace.point(point(start),0);trail={start};update();
        // A tap may synchronously hide the keyboard and cancel this press.
        if(down=="Backspace") {repeat.start(380);tap(down);}
    }
    void mouseMoveEvent(QMouseEvent *e) override {
        if(down=="Space") {
            int n=(e->position().x()-start.x())/12;
            if(n!=dx){moved=true;for(int j=0;j<qAbs(n-dx);j++)tap(n>dx?"Right":"Left");dx=n;}
        } else if(!layer && down.size()==1 && down[0].isLetter() && !held) {
            const auto previous=trail.last();
            const bool append=trace.size()<384;
            if(append){trace.point(point(e->position()),strokeTime.elapsed());trail.append(e->position());}
            if(moved || QLineF(trace.first(),trace.back()).length()>1.3) {
                const bool full=!moved;
                repeat.stop();moved=true;
                if(preview && (!previewTime.isValid() || previewTime.elapsed()>=32)){
                    previewTime.start();guess=preview(trace);
                    if(upper && !guess.isEmpty())guess[0]=guess[0].toUpper();
                }else if(!append)return;
                // Only the newest segment and the moving preview change.
                // The first frame also includes any pre-threshold motion.
                if(full)update();
                else {
                    int a=qBound(0,qRound(previous.y()),height());
                    int b=qBound(0,qRound(trail.last().y()),height());
                    update(0,qMin(a,b)-66,width(),qAbs(a-b)+108);
                }
            }
        }
    }
    void mouseReleaseEvent(QMouseEvent *e) override {
        if(e->button()!=Qt::LeftButton)return;
        repeat.stop();
        const auto key=down;down.clear();
        if(moved && key!="Space") {
            trace.point(point(e->position()),strokeTime.elapsed());swipe(trace,upper);upper=locked;
        } else if(!moved && !held && !key.isEmpty() && key!="Backspace") {
            if(key=="Shift" || key=="Caps") {
                locked=!locked && shifted.isValid() && shifted.elapsed()<360;
                upper=locked || !upper;shifted.start();
            } else if(key=="ABC") layer=0;
            else if(key=="?123" || key=="123") layer=1;
            else if(key=="Symbols") layer=2;
            else if(key=="Emoji") layer=3;
            else {tap(key.size()==1 && upper?key.toUpper():key);upper=locked;}
        }
        moved=false;trail.clear();update();
    }
    void hideEvent(QHideEvent *event) override {cancelPress();QWidget::hideEvent(event);}
public:
    void cancelPress(){repeat.stop();down.clear();moved=held=false;trail.clear();}
    std::function<void(QString)> tap;
    std::function<QString(const Trace&)> preview;
    std::function<void(Trace,bool)> swipe;
    Keybed(QWidget *parent=nullptr):QWidget(parent) {
        setFocusPolicy(Qt::NoFocus);
        setMinimumSize(360,176);
        setSizePolicy(QSizePolicy::Expanding,QSizePolicy::Preferred);
        repeat.setSingleShot(true);
        connect(&repeat,&QTimer::timeout,this,[&]{
            if(down=="Backspace") {repeat.start(60);tap(down);}
            else if(down.size()==1 && qwerty[0].contains(down)){held=true;tap(QString::number((qwerty[0].indexOf(down)+1)%10));}
        });
    }
    QSize sizeHint() const override {return {600,210};}
};
