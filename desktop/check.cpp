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
    QTest::keyClicks(&e,"on my ");
    auto panel=root.findChild<QFrame*>("mykbSuggestions");
    assert(panel && panel->isVisible());
    QTest::keyClick(&e,Qt::Key_1,Qt::AltModifier);
    assert(e.text()=="on my way ");
    assert(readFile(eventsFile()).contains("way\t\t3"));
    QTest::keyClicks(&e,"teh");
    QTest::keyClick(&e,Qt::Key_Backspace);
    QTest::keyClick(&e,Qt::Key_Backspace);
    QTest::keyClicks(&e,"he ");
    assert(readFile(eventsFile()).contains("the\tteh\t2"));
    auto prior=readFile(eventsFile());
    e.setEchoMode(QLineEdit::Password);
    QTest::keyClicks(&e,"private ");
    assert(readFile(eventsFile())==prior);
    puts("mywm pages, model, Qt plugin completion, correction and password checks passed");
}
