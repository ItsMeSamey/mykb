#include "editor.h"
#include "history.h"
#include <QTest>
#include <cassert>
int main(int argc,char**argv) {
    QTemporaryDir tmp;
    assert(tmp.isValid());
    qputenv("XDG_DATA_HOME",tmp.path().toUtf8());
    QApplication app(argc,argv);
    History h{tmp.path()};
    assert(h.refresh(0) && !h.available);
    QJsonArray entries;
    for(int i=1;i<=16;i++) {
        entries.append(QJsonArray{i,i==3});
        if(i!=4) assert(save(tmp.filePath(QString::number(i)+".blob"),QString::number(i)));
    }
    assert(save(tmp.filePath("index.json"),QJsonDocument(QJsonObject{{"history",entries},{"current",QJsonArray{2,false}}}).toJson()));
    assert(h.refresh(0) && h.available && h.current=="2" && h.more());
    assert(h.items.size()==11 && !h.items.contains("3") && !h.items.contains("4"));
    assert(h.refresh(1) && !h.more() && h.items.back()=="16");
    assert(save(tmp.filePath("index.json"),QJsonDocument(entries).toJson()));
    assert(h.refresh(0) && h.current=="1");
    assert(near("teh","the") && !near("cat","horse"));
    Predictor m;
    m.seed("app/src/main/assets");
    assert(m.suggest("on my ").first()=="way");
    assert(m.suggest("ki hoya ").first()=="bro");
    assert(m.suggest("ki hoya bro").first()=="bro");
    assert(m.suggest("altog").first()=="altogether");
    assert(m.suggest("altogether").first()=="altogether");
    assert(m.correction("teh").word=="the" && m.correction("teh").score>.98);
    assert(m.correction("jadon vadhiya").word.isEmpty());
    assert(m.correction("foo@teh").word.isEmpty());
    Glide glide;
    glide.init("app/src/main/assets",m);
    Trace trace;
    for(auto c:QString("helo")) trace.append(keyPoint(c));
    assert(glide.decode(trace,m).first().word=="hello");
    double initial=m.net.confidence("watre","water",75,20);
    m.net.train("watre","water",75,20,false);
    assert(m.net.confidence("watre","water",75,20)<initial);
    QString shared="the\tteh\t2\nZarvexa\t\t6";
    assert(validWeights(versionKey,shared) && !validWeights("old",shared) && !validWeights(versionKey,"a\t\t66"));
    m.apply(shared,true);
    assert(m.suggest("teh").first()=="the");
    assert(m.suggest("zar").first()=="Zarvexa");
    assert(snapshot("hi the\tteh\t2\nhi Zarvexa\t\t3\nZarvexa\t\t3")==shared);
    QWidget root;
    QLineEdit e(&root);
    e.setGeometry(10,10,420,40);
    root.resize(520,200);
    root.show();e.setFocus();
    QTest::qWait(80);
    QTest::keyClick(&e,Qt::Key_K,Qt::ControlModifier|Qt::AltModifier);
    auto bed=dynamic_cast<Keybed*>(root.childAt(40,32));
    assert(bed);
    for(auto c:QString("typewriter")) {
        int i=qwerty.first().indexOf(c);
        QTest::mouseClick(bed,Qt::LeftButton,Qt::NoModifier,{(2*i+1)*bed->width()/20,bed->height()/8});
    }
    assert(e.text()=="typewriter");
    e.clear();
    bed->swipe(trace,false);
    assert(e.text()=="hello");
    QTest::keyClick(&e,Qt::Key_Backspace);
    assert(e.text().isEmpty());
    QTest::keyClicks(&e,"hullo ");
    QSettings feedback(dataDir()+"/settings.ini",QSettings::IniFormat);
    assert(feedback.value("swipeCount").toInt()==1);
    assert(glide.decode(trace,m).first().word=="hullo");
    e.clear();
    QTest::keyClicks(&e,"teh ");
    assert(e.text()=="the ");
    QTest::keyClick(&e,Qt::Key_Backspace);
    assert(e.text()=="teh");
    QTest::keyClicks(&e,"ran ");
    feedback.sync();
    assert(e.text()=="tehran " && !feedback.value("skip/teh").toBool());
    QTest::keyClicks(&e,"teh ");
    assert(e.text()=="tehran the ");
    QTest::keyClick(&e,Qt::Key_Backspace);
    QTest::keyClick(&e,Qt::Key_Space);
    feedback.sync();
    assert(e.text()=="tehran teh " && feedback.value("skip/teh").toBool());
    QTest::keyClick(&e,Qt::Key_K,Qt::ControlModifier|Qt::AltModifier);
    e.clear();
    QTest::keyClicks(&e,"on my ");
    auto panel=root.findChild<QFrame*>("mykbSuggestions");
    assert(panel && panel->isVisible());
    QTest::keyClick(&e,Qt::Key_Tab);
    assert(e.text()=="on my way");
    QTest::keyClick(&e,Qt::Key_Tab);
    assert(e.text().startsWith("on my ") && e.text()!="on my way");
    QTest::keyClick(&e,Qt::Key_Escape);
    assert(e.text()=="on my ");
    QTest::keyClicks(&e,"w");
    QTest::keyClick(&e,Qt::Key_1,Qt::AltModifier);
    assert(e.text()=="on my way");
    assert(readFile(eventsFile()).contains("way\t\t3"));
    QTest::keyClicks(&e,"teh");
    QTest::keyClick(&e,Qt::Key_Backspace);
    QTest::keyClick(&e,Qt::Key_Backspace);
    QTest::keyClicks(&e,"he ");
    assert(readFile(eventsFile()).contains("the\tteh\t2"));
    for(auto tail:QStringList{"a","7",".",",","!","'"," ","  "}) {
        e.clear();QTest::keyClicks(&e,"on my w");
        QTest::keyClick(&e,Qt::Key_Tab);
        assert(e.text()=="on my way");
        QTest::keyClicks(&e,tail);
        assert(e.text()=="on my way"+(tail.front().isLetterOrNumber()?QString(" "):QString())+tail);
    }
    auto prior=readFile(eventsFile());
    e.setEchoMode(QLineEdit::Password);
    QTest::keyClicks(&e,"private ");
    assert(readFile(eventsFile())==prior);
    puts("mywm pages, model, Qt plugin completion, correction and password checks passed");
}
