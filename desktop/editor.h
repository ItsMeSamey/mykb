#pragma once
#include "predict.h"

// Only ordinary Qt editors in the application that explicitly loaded mykb.
class Suggestions final: public QObject {
    Predictor base,model;
    QPointer<QWidget> editor;
    QPointer<QFrame> panel;
    QPointer<QPushButton> buttons[3];
    QString shown,erased,origin,previous,local,peer;
    QStringList words;
    bool accepting=false;
    bool allowed(QWidget *w) const {
        if(!w || !w->hasFocus() || !w->isEnabled() || w->property("mykbOff").toBool()) return false;
        if(w->inputMethodHints() & (Qt::ImhHiddenText|Qt::ImhSensitiveData|Qt::ImhNoPredictiveText|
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
    void hide() {if(panel) panel->hide(); words.clear();}
    void reload() {
        auto a=readFile(eventsFile()),b=readFile(peerFile());
        if(a==local && b==peer) return;
        local=a;peer=b;model=base;
        model.apply(a,false);
        if(validWeights(versionKey,b)) model.apply(b,true);
    }
    void update(bool typed) {
        if(accepting || !allowed(editor)) {hide();return;}
        auto text=before();
        if(typed && text.size()<previous.size() && previous.startsWith(text) && erased.isEmpty()) {
            erased=prefixOf(previous);
            origin=previous.chopped(erased.size());
        }
        if(typed && !text.isEmpty() && text.chopped(1)==previous && QString(" .,!?\n").contains(text.back())) {
            if(!prefixOf(previous).isEmpty()) record(previous,previous.chopped(prefixOf(previous).size())==origin?erased:"",false);
            erased.clear();
            reload();
        }
        previous=text;
        if(text.isEmpty()) {hide();return;}
        shown=text;
        words=model.suggest(text);
        if(words.isEmpty()) {hide();return;}
        if(!panel) {
            panel=new QFrame(editor->window());
            panel->setObjectName("mykbSuggestions");
            panel->setStyleSheet("#mykbSuggestions {background:#101934;border-radius:9px;} #mykbSuggestions QPushButton {color:#71efdb;background:#182947;padding:7px;border-radius:6px;}");
            auto box=new QHBoxLayout(panel);
            box->setContentsMargins(4,4,4,4);
            for(int i=0;i<3;i++) {
                buttons[i]=new QPushButton(panel);
                buttons[i]->setFocusPolicy(Qt::NoFocus);
                box->addWidget(buttons[i]);
                connect(buttons[i],&QPushButton::clicked,this,[this,i]{choose(i);});
            }
        }
        for(int i=0;i<3;i++) {
            buttons[i]->setVisible(i<words.size());
            buttons[i]->setText(QString::number(i+1)+"  "+words.value(i));
        }
        panel->adjustSize();
        auto root=editor->window();
        auto caret=editor->inputMethodQuery(Qt::ImCursorRectangle).toRect();
        auto pt=editor->mapTo(root,caret.bottomLeft());
        int y=pt.y()+5;
        if(y+panel->height()>root->height()) y=pt.y()-caret.height()-panel->height()-5;
        panel->move(qBound(0,pt.x(),qMax(0,root->width()-panel->width())),qMax(0,y));
        panel->show();panel->raise();
    }
    void choose(int i) {
        if(!allowed(editor) || before()!=shown || i>=words.size()) {hide();return;}
        QString word=words[i],old=prefixOf(shown),left=shown.chopped(old.size());
        QInputMethodEvent e;
        e.setCommitString(word+" ",-old.size(),old.size());
        accepting=true;
        QApplication::sendEvent(editor,&e);
        accepting=false;
        previous=before();
        if(previous==(left+word+" ").right(120)) record(left+word,"",true);
        erased.clear();reload();update(false);
    }
    void focus(QWidget *w) {
        if(editor) disconnect(editor,nullptr,this,nullptr);
        if(panel) {panel->hide();panel->deleteLater();panel=nullptr;}
        editor=w;erased.clear();hide();
        if(!allowed(w)) return;
        previous=before();reload();
        auto edited=[this]{update(true);};
        if(auto e=qobject_cast<QLineEdit*>(w)) connect(e,&QLineEdit::textEdited,this,edited);
        else if(auto e=qobject_cast<QTextEdit*>(w)) connect(e,&QTextEdit::textChanged,this,edited);
        else if(auto e=qobject_cast<QPlainTextEdit*>(w)) connect(e,&QPlainTextEdit::textChanged,this,edited);
    }
    bool eventFilter(QObject *obj,QEvent *event) override {
        if(!editor || obj!=editor || !panel || !panel->isVisible()) return false;
        if(event->type()==QEvent::MouseButtonPress || event->type()==QEvent::FocusOut) {hide();return false;}
        if(event->type()!=QEvent::KeyPress && event->type()!=QEvent::ShortcutOverride) return false;
        auto e=static_cast<QKeyEvent*>(event);
        int index=e->key()-Qt::Key_1;
        bool accept=e->modifiers()==Qt::AltModifier && index>=0 && index<words.size();
        if(!accept && e->key()!=Qt::Key_Escape) {
            if(e->key()>=Qt::Key_Home && e->key()<=Qt::Key_PageDown) hide();
            return false;
        }
        if(event->type()==QEvent::ShortcutOverride) e->accept();
        else if(accept) choose(index); else hide();
        return true;
    }
public:
    Suggestions(QString assets,QApplication *app):QObject(app) {
        base.seed(assets);model=base;
        app->installEventFilter(this);
        connect(app,&QApplication::focusChanged,this,[this](QWidget*,QWidget *w){focus(w);});
        focus(app->focusWidget());
    }
};
