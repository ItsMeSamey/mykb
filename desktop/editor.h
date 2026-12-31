#pragma once
#include "paths.h"
#include "keys.h"
#include "model_cache.h"

// Keep the complete label for accessibility and acceptance. Only elide
// the painted text when three candidates share a narrow strip.
class SuggestionButton final: public QPushButton {
public:
    explicit SuggestionButton(QWidget *parent):QPushButton(parent){
        setSizePolicy(QSizePolicy::Ignored,QSizePolicy::Preferred);
    }
    void paintEvent(QPaintEvent *) override {
        QStyleOptionButton opt;
        initStyleOption(&opt);
        QStylePainter painter(this);
        int space=qMax(0,width()-16);
        int advance=opt.fontMetrics.horizontalAdvance(opt.text);
        if(advance>space){
            auto f=font();
            int px=QFontInfo(f).pixelSize();
            f.setPixelSize(qMax(qMin(px,12),px*space/advance));
            painter.setFont(f);
            opt.fontMetrics=painter.fontMetrics();
            opt.text=opt.fontMetrics.elidedText(opt.text,Qt::ElideMiddle,space);
        }
        painter.drawControl(QStyle::CE_PushButton,opt);
    }
};

// Only ordinary Qt editors in the application that explicitly loaded mykb.
class Suggestions final: public QObject {
    Predictor base,model;
    QPointer<QWidget> editor;
    QPointer<QFrame> panel,strip;
    QPointer<QWidget> owner;
    QPointer<QPushButton> buttons[3];
    QString acceptedAt,shown,erased,origin,previous,local,peer;
    QStringList words;
    bool accepting=false;
    Glide glide;
    QList<Gesture> options;
    Trace swipePath;
    SwipeRepair retry;
    QString restored,replaced;
    QString original,cycleLeft,inserted,autoFrom,autoAfter;
    QString assetsDir;
    int cycle=-1;
    QPointer<Keybed> floating;
    QPointer<QProcess> listener;
    QSettings settings{dataDir()+"/settings.ini",QSettings::IniFormat};
    void finish(bool keep) {
        if(keep && cycle>=0 && !inserted.isEmpty()) {
            retry.learn(cycleLeft+inserted.trimmed(),glide,model);
            record(model.engine,cycleLeft+inserted.trimmed(),"",true);
            if(cycle==0 && !options.isEmpty() && swipePath.size()>1)archive::swipe(inserted.trimmed(),{},resample(swipePath));
            if(cycle>0 && cycle<options.size()) glide.adapt(options[cycle],options[0],swipePath);
            if(!original.isEmpty() && !inserted.startsWith(original,Qt::CaseInsensitive)) feedback(original,inserted.trimmed(),true);
            reload();
        }
        cycle=-1;inserted.clear();options.clear();
    }
    void feedback(QString typed,QString word,bool yes) {
        word=word.toLower();
        typed=typed.toLower();
        auto samples=settings.value("feedback").toStringList();
        samples.append(typed+"\t"+word+"\t"+(yes?"1":"0"));
        archive::append("desktop",("feedback\t"+samples.last()).toUtf8());
        settings.setValue("feedback",samples.mid(qMax(0,samples.size()-256)));
        if(model.engine.bank && !typed.isEmpty() && !word.isEmpty())batches::enqueue(model.engine.evidence("",word.toStdString(),typed.toStdString(),yes?2:-3),batches::forEngine(model.engine));
        base.train(typed,word,yes);

        model.samples=base.samples;
        model.delta=base.delta;
        if(model.engine.bank)settings.setValue(batches::setting(batches::forEngine(model.engine),"trained"),model.trained());
        auto key="skip/"+typed.toLower();
        if(yes) settings.remove(key); else settings.setValue(key,true);
        double threshold=settings.value("threshold",.98).toDouble();
        settings.setValue("threshold",qBound(.94,threshold+(yes?-.002:.02),.9999));
    }
    void put(QString text,int remove=0) {
        if(!allowed(editor)) return;
        QInputMethodEvent e;
        e.setCommitString(text,-remove,remove);
        accepting=true;
        QApplication::sendEvent(editor,&e);
        accepting=false;
        previous=before();
    }
    bool allowed(QWidget *w) const {
        if(!w || !w->hasFocus() || !w->isEnabled() || w->property("mykbOff").toBool()) return false;
        if((w->inputMethodHints() & Qt::ImhNoPredictiveText) && settings.value("respectSuggestions",true).toBool())return false;
        if(w->inputMethodHints() & (Qt::ImhHiddenText|Qt::ImhSensitiveData|
            Qt::ImhDigitsOnly|Qt::ImhEmailCharactersOnly|Qt::ImhUrlCharactersOnly)) return false;
        if(auto e=qobject_cast<QLineEdit*>(w)) return e->echoMode()==QLineEdit::Normal && !e->isReadOnly() && !e->hasSelectedText();
        if(auto e=qobject_cast<QTextEdit*>(w)) return !e->isReadOnly() && !e->textCursor().hasSelection();
        if(auto e=qobject_cast<QPlainTextEdit*>(w)) return !e->isReadOnly() && !e->textCursor().hasSelection();
        return false;
    }
    QString before() const {
        if(!allowed(editor)) return {};
        auto s=editor->inputMethodQuery(Qt::ImSurroundingText).toString();
        return s.left(editor->inputMethodQuery(Qt::ImCursorPosition).toInt()).right(120);
    }
    void hide() {
        if(panel && panel==strip) {for(auto b:buttons) if(b) b->hide();}
        else if(panel) panel->hide();
        words.clear();
    }
    void reload() {
        if(!base.engine.bank)return;
        settings.sync();
        auto checkpoint=batches::checkpoint(batches::forEngine(base.engine));
        base.restore(checkpoint);
        auto a=readFile(eventsFile()),b=checkpoint["phone"].toString();
        if(a==local && b==peer && model.generation==base.generation) return;
        local=a;peer=b;model=base;
        model.apply(a,false);
        if(model.engine.bank)settings.setValue(batches::setting(batches::forEngine(model.engine),"trained"),model.trained());
        if(validWeights(versionKey,b)) model.apply(b,true);
    }
    void update(bool typed) {
        if(accepting) return;
        if(!allowed(editor)) {hide();return;}
        if(cycle>=0) finish(true);
        auto text=before();
        if(typed && text.size()<previous.size() && previous.startsWith(text) && (erased.isEmpty() || !text.startsWith(origin))) {
            erased=prefixOf(previous);
            origin=previous.chopped(erased.size());
        }
        if(typed && !text.isEmpty() && text.chopped(1)==previous && QString(" .,!?\n").contains(text.back())) {
            retry.learn(previous,glide,model);
            if(!prefixOf(previous).isEmpty()) record(model.engine,previous,previous.chopped(prefixOf(previous).size())==origin?erased:"",false);
            erased.clear();
            reload();
        }
        previous=text;
        if(text.isEmpty()) {hide();return;}
        shown=text;
        if(text!=acceptedAt)acceptedAt.clear();
        words=model.suggest(acceptedAt.isEmpty()?text:text+" ");
        render();
    }
    void layoutFloating(){
        auto root=editor->window();
        int width=qMin(root->width(),680);
        // Reserve the strip even between words so a held key never moves
        // when suggestions arrive or disappear.
        int stripHeight=qMax(34,root->fontMetrics().height()+14);
        int top=editor->mapTo(root,QPoint(0,0)).y();
        int line=qMin(editor->height(),editor->fontMetrics().height()+26);
        int reserve=qBound(0,top+line,qMax(0,root->height()-stripHeight-116));
        int height=qBound(1,root->height()-stripHeight-reserve,210);
        floating->setGeometry((root->width()-width)/2,root->height()-height,width,height);
        if(panel && panel!=strip)
            panel->setGeometry(floating->x(),qMax(0,floating->y()-stripHeight),width,stripHeight);
    }
    void render() {
        if(words.isEmpty()) {hide();return;}
        if(!panel || !buttons[0]) {
            if(!panel) panel=new QFrame(editor->window());
            panel->setObjectName("mykbSuggestions");
            panel->setPalette(editor->palette());
            auto font=editor->window()->font();
            font.setPixelSize(qMax(14,QFontInfo(font).pixelSize()));
            panel->setStyleSheet("#mykbSuggestions {background:palette(base);border-bottom:1px solid palette(mid)} #mykbSuggestions QPushButton {background:palette(base);color:palette(text);border:none;border-radius:5px;padding:5px 6px;font-weight:500;} #mykbSuggestions QPushButton:hover,#mykbSuggestions QPushButton:checked {background:palette(highlight);color:palette(highlighted-text)}");
            auto box=new QHBoxLayout(panel);
            box->setContentsMargins(2,1,2,2);box->setSpacing(3);
            for(int i=0;i<3;i++) {
                buttons[i]=new SuggestionButton(panel);
                buttons[i]->setFont(font);
                buttons[i]->setFocusPolicy(Qt::NoFocus);buttons[i]->setCheckable(true);
                box->addWidget(buttons[i],1);
                connect(buttons[i],&QPushButton::clicked,this,[this,i]{choose(i);});
            }
        }
        for(int i=0;i<3;i++) {
            buttons[i]->setVisible(i<words.size());
            buttons[i]->setChecked(i==cycle);
            buttons[i]->setText(words.value(i));
        }
        if(panel==strip) return;
        if(floating && floating->isVisible()){
            layoutFloating();panel->show();panel->raise();return;
        }
        auto root=editor->window();
        int width=4;
        for(int i=0;i<3;i++)if(!buttons[i]->isHidden())width+=buttons[i]->sizeHint().width()+3;
        panel->resize(qMin(root->width(),qMax(240,width)),panel->sizeHint().height());
        auto caret=editor->inputMethodQuery(Qt::ImCursorRectangle).toRect();
        auto pt=editor->mapTo(root,caret.bottomLeft());
        int y=pt.y()+5;
        if(y+panel->height()>root->height()) y=pt.y()-caret.height()-panel->height()-5;
        panel->move(qBound(0,pt.x(),qMax(0,root->width()-panel->width())),qMax(0,y));
        panel->show();panel->raise();
    }
    void choose(int i,bool cycling=false) {
        if(!allowed(editor) || before()!=shown || i<0 || i>=words.size()) {finish(false);hide();return;}
        if(cycle<0) {original=acceptedAt==shown?QString():prefixOf(shown);cycleLeft=shown.chopped(original.size());}
        int n=cycle<0?original.size():inserted.size();
        inserted=words[i];
        if(!cycleLeft.isEmpty() && cycleLeft==acceptedAt)inserted.prepend(' ');
        put(inserted,n);
        if(previous!=(cycleLeft+inserted).right(120)) {finish(false);hide();return;}
        cycle=i;shown=previous;erased.clear();
        if(cycling) render();
        else {finish(true);acceptedAt=shown;update(false);}
    }
    bool fixSpace() {
        auto text=before(),raw=prefixOf(text);
        auto cursor=editor->inputMethodQuery(Qt::ImCursorPosition).toInt();
        auto line=editor->inputMethodQuery(Qt::ImSurroundingText).toString();
        if(cursor>=0 && cursor<line.size() && line.at(cursor).isLetterOrNumber()) return false;
        if(retry.matches(text) || raw.isEmpty() || settings.value("skip/"+raw.toLower(),false).toBool()) return false;
        auto fix=model.correction(text);
        if(fix.score<.88) return false;
        double threshold=settings.value("threshold",.98).toDouble()-.06;
        int n=settings.value("count").toInt()+1;
        settings.setValue("count",n);
        if(fix.score<threshold && (n%100 || fix.score<threshold-.015)) return false;
        if(raw.front().isUpper()) fix.word[0]=fix.word.at(0).toUpper();
        put(fix.word+" ",raw.size());
        autoFrom=raw;autoAfter=previous;inserted=fix.word+" ";
        update(false);
        return true;
    }
    void focus(QWidget *w) {
        if(w==editor) return;
        retry={};restored.clear();swipePath.clear();finish(false);autoFrom.clear();
        if(listener) {listener->closeWriteChannel();listener=nullptr;}
        if(floating) {floating->hide();floating->deleteLater();floating=nullptr;}
        if(editor) disconnect(editor,nullptr,this,nullptr);
        if(panel && panel!=strip) {panel->hide();panel->deleteLater();panel=nullptr;}
        else if(panel) {hide();panel=nullptr;}
        if(w==owner && strip) {
            panel=strip;
            auto refs=panel->findChildren<QPushButton*>();
            for(int i=0;i<3;i++) buttons[i]=refs.value(i);
        }
        editor=w;erased.clear();hide();
        if(!allowed(w)) return;
        previous=before();reload();
        auto edited=[this]{update(true);};
        if(auto e=qobject_cast<QLineEdit*>(w)) connect(e,&QLineEdit::textEdited,this,edited);
        else if(auto e=qobject_cast<QTextEdit*>(w)) connect(e,&QTextEdit::textChanged,this,edited);
        else if(auto e=qobject_cast<QPlainTextEdit*>(w)) connect(e,&QPlainTextEdit::textChanged,this,edited);
    }
    bool eventFilter(QObject *obj,QEvent *event) override {
        if(editor && event->type()==QEvent::Resize && obj==editor->window()){
            if(floating && floating->isVisible())layoutFloating();
            else if(panel && panel!=strip && panel->isVisible())render();
        }
        if(!editor || obj!=editor || accepting) return false;
        if(event->type()==QEvent::MouseButtonPress || event->type()==QEvent::FocusOut) {acceptedAt.clear();finish(false);hide();return false;}
        if(event->type()!=QEvent::KeyPress && event->type()!=QEvent::ShortcutOverride) return false;
        auto e=static_cast<QKeyEvent*>(event);
        if(!allowed(editor)) return false;
        bool shortcut=e->type()==QEvent::ShortcutOverride;
        if(!shortcut && (!e->text().isEmpty() || e->key()==Qt::Key_Backspace)){
            auto selected=editor->inputMethodQuery(Qt::ImCurrentSelection).toString();
            if(!selected.isEmpty() && selected==prefixOf(selected)){
                auto start=qMin(editor->inputMethodQuery(Qt::ImCursorPosition).toInt(),editor->inputMethodQuery(Qt::ImAnchorPosition).toInt());
                origin=editor->inputMethodQuery(Qt::ImSurroundingText).toString().left(start).right(120);
                erased=selected;
            }
        }
        bool visible=panel && panel->isVisible() && !words.isEmpty() && before()==shown;
        int index=e->key()-Qt::Key_1;
        bool tab=visible && e->key()==Qt::Key_Tab && !e->modifiers();
        bool accept=visible && e->modifiers()==Qt::AltModifier && index>=0 && index<words.size();
        bool cancel=(visible && e->key()==Qt::Key_Escape) ||
            (cycle>=0 && e->key()==Qt::Key_Backspace && !e->modifiers() && before()==shown && (visible || !options.isEmpty()));
        bool mic=e->modifiers()==(Qt::ControlModifier|Qt::AltModifier) && e->key()==Qt::Key_D;
        bool keyboard=e->modifiers()==(Qt::ControlModifier|Qt::AltModifier) && e->key()==Qt::Key_K;
        bool revert=!autoFrom.isEmpty() && e->key()==Qt::Key_Backspace && before()==autoAfter;
        if(!shortcut && !restored.isEmpty()){
            if(before()==restored && !e->modifiers() && e->key()==Qt::Key_Space){
                feedback(prefixOf(restored),replaced,false);
                restored.clear();
                return false;
            }
            restored.clear();
        }
        if(!shortcut && e->key()!=Qt::Key_Backspace) autoFrom.clear();
        if(!tab && !accept && !cancel && !mic && !keyboard && !revert) {
            if(!shortcut && e->key()<Qt::Key_Shift) {
                bool after=(cycle>=0 && before()==shown) || (!acceptedAt.isEmpty() && before()==acceptedAt);
                acceptedAt.clear();
                if(cycle>=0) {finish(true);hide();}
                if(after && !e->text().isEmpty() && e->text().front().isLetterOrNumber() &&
                   !(e->modifiers() & (Qt::ControlModifier|Qt::AltModifier|Qt::MetaModifier)))put(" ");
                if(after && e->key()==Qt::Key_Space)return false;
                if(e->key()>=Qt::Key_Home && e->key()<=Qt::Key_PageDown) hide();
                if(!e->modifiers() && e->key()==Qt::Key_Space && fixSpace()) return true;
            }
            return false;
        }
        if(shortcut) e->accept();
        else if(mic) dictate();
        else if(keyboard) toggleKeys();
        else if(revert) {
            replaced=inserted.trimmed();
            put(autoFrom,inserted.size());
            restored=previous;
            autoFrom.clear();hide();
        } else if(tab) choose((cycle+1)%words.size(),true);
        else if(accept) choose(index);
        else {
            if(cycle>=0 && cycle<options.size() && e->key()==Qt::Key_Backspace){
                auto separator=inserted.startsWith(' ')?QString(" "):QString();
                retry.start(swipePath,cycleLeft+separator,options[cycle]);
                original=separator;
            }
            if(cycle>=0) put(original,inserted.size());
            finish(false);hide();
        }
        return true;
    }
public:
    std::function<void(QString)> status;
    void dock(QFrame *frame,QWidget *draft) {strip=frame;owner=draft;}
    void bind(Keybed *k) {
        k->tap=[this](QString key) {
            if(!allowed(editor)) return;
            const QMap<QString,int> controls{{"Space",Qt::Key_Space},{"Enter",Qt::Key_Return},{"Backspace",Qt::Key_Backspace},{"Left",Qt::Key_Left},{"Right",Qt::Key_Right}};
            if(controls.contains(key)) {
                QString text=key=="Space"?" ":key=="Enter"?"\r":"";
                QKeyEvent press(QEvent::KeyPress,controls[key],Qt::NoModifier,text);
                QApplication::sendEvent(editor,&press);
            } else {
                bool after=(cycle>=0 && before()==shown) || (!acceptedAt.isEmpty() && before()==acceptedAt);
                acceptedAt.clear();
                if(cycle>=0) finish(true);
                restored.clear();autoFrom.clear();
                put(after && !key.isEmpty() && key.front().isLetterOrNumber()?" "+key:key);update(false);
            }
        };
        k->preview=[this](const Trace &path){
            if(!allowed(editor))return QString();
            if(!glide.ready)glide.init(assetsDir,model);
            return glide.decode(path,model).value(0).word;
        };
        k->swipe=[this](const Trace& trace,bool upper){
            if(!allowed(editor)) return;
            finish(true);
            if(!glide.ready) glide.init(assetsDir,model);
            swipePath=trace;options=glide.decode(trace,model);
            if(options.isEmpty()) return;
            words.clear();
            for(auto &g:options) {
                auto w=g.word;if(upper)w[0]=w.at(0).toUpper();words.append(w);
            }
            shown=before();choose(0,true);
        };
    }
    void toggleKeys() {
        if(!editor || editor==owner) return;
        if(!floating){
            floating=new Keybed(editor->window());
            floating->setMinimumSize(0,0); // constrained by the host window
            bind(floating);
        }
        if(floating->isVisible())floating->hide();
        else {layoutFloating();floating->show();floating->raise();}
        if(panel && panel->isVisible())render();
    }
    void dictate() {
        if(listener) {listener->closeWriteChannel();return;}
        if(!allowed(editor)) return;
        auto target=editor;
        auto context=before();
        auto p=new QProcess(this);
        listener=p;
        if(status) status("Listening…  Press again to stop");
        connect(p,&QProcess::readyReadStandardError,this,[this,p]{
            const auto line=QString::fromUtf8(p->readAllStandardError()).trimmed().section('\n',-1);
            if(p==listener && status && !line.isEmpty())status(line.right(90));
        });
        connect(p,&QProcess::finished,this,[this,p,target,context](int code) {
            p->deleteLater();
            if(p!=listener) return;
            listener=nullptr;
            QString text=QString::fromUtf8(p->readAllStandardOutput()).trimmed();
            if(status) status(code?"Check the speech model and microphone":text.isEmpty()?"No speech detected":"Dictation finished");
            if(!code && !text.isEmpty() && target==editor && allowed(editor) && before()==context) {
                finish(true);put(text+" ");update(false);
            }
        });
#ifdef MYKB_PACKAGED
        configureSpeechRuntime();
        p->start("python3",{packagedSpeech(),"listen"});
#else
        p->start("python3",{QDir(assetsDir).absoluteFilePath("../../../../desktop/speech.py"),"listen"});
#endif
    }
    Suggestions(QString assets,QApplication *app):QObject(app) {
        assetsDir=QDir(assets).absolutePath();
        new keyboardModels::Loader(this,[this](auto bank){
        Predictor fresh;fresh.engine.bank=std::move(bank);base=std::move(fresh);
        for(auto line:settings.value("feedback").toStringList()) {
            auto row=line.split('\t');
            if(row.size()==3) base.train(row[0],row[1],row[2]=="1");
        }
        model=base;glide.engine=kb::Engine{};glide.repairs.clear();glide.ready=false;local.clear();peer.clear();model.generation="reload";reload();
        if(editor && allowed(editor))update(false);
#ifdef MYKB_PACKAGED
        },QString{});
#else
        },assetsDir);
#endif
        app->installEventFilter(this);
        connect(app,&QApplication::focusChanged,this,[this](QWidget*,QWidget *w){focus(w);});
        focus(app->focusWidget());
    }
};
