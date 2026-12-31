#include "editor.h"
#include "history.h"
#include <QTest>
#include <cassert>
int main(int argc,char**argv) {
    QTemporaryDir tmp;
    assert(tmp.isValid());
    qputenv("XDG_DATA_HOME",tmp.path().toUtf8());
    QApplication app(argc,argv);
    {
        QImage image(324,34,QImage::Format_ARGB32_Premultiplied);
        QPainter painter(&image);
        auto font=painter.font();font.setPixelSize(15);painter.setFont(font);
        const QString word="internationalization";
        for(int width:{0,36,100,149,320}){
            painter.save();
            auto label=fitSuggestion(painter,word,width);
            assert(painter.fontMetrics().horizontalAdvance(label)<=width);
            assert(painter.font().pixelSize()>=12);
            if(width==100)assert(label.startsWith("i") && label.endsWith("n"));
            if(width==320)assert(label==word);
            painter.restore();
            assert(painter.font().pixelSize()==15);
        }
    }
    const auto generation=tmp.filePath("mykb/keyboard-models/keyboard-model-v1");
    assert(QDir().mkpath(generation));
    keyboardModels::Catalog catalog;assert(keyboardModels::parse(keyboardModels::bundledCatalog,catalog));
    for(const auto &part:catalog.files)
        assert(QFile::link(QFileInfo("app/src/main/assets/"+part.name).absoluteFilePath(),generation+"/"+part.name));
    QFile catalogCopy(generation+"/catalog.json");
    assert(catalogCopy.open(QIODevice::WriteOnly));assert(catalogCopy.write(keyboardModels::bundledCatalog)>0);catalogCopy.close();
    QFile checked(tmp.filePath("mykb/keyboard-models/checked"));assert(checked.open(QIODevice::WriteOnly));checked.close();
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
    assert(h.refresh(0,"16") && h.items==QStringList{"16"} && !h.more());
    assert(h.refresh(0,"3") && h.items==QStringList{"13"});
    assert(save(tmp.filePath("index.json"),QJsonDocument(entries).toJson()));
    assert(h.refresh(0) && h.current=="1");
    Predictor m;
    m.seed("app/src/main/assets");
    assert(m.suggest("on my ").first()=="way");
    assert(m.suggest("ki hoya ").first()=="bro");
    assert(m.suggest("ki hoya bro").first()=="bro");
    m.learn("Altogether");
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
    struct PreviewSettings {
        int reads=0;
        QVariant value(const QString &){++reads;return {};}
    } previewSettings;
    assert(glide.decodeWith(trace,m,previewSettings).first().word=="hello");
    assert(previewSettings.reads==2); // One weight count and one repair list.
    double initial=m.correction("watre").score;
    m.train("watre","water",false);
    assert(m.correction("watre").score<initial);
    QString shared="the\tteh\t2\nZarvexa\t\t6";
    assert(validWeights(versionKey,shared) && !validWeights("old",shared) && !validWeights(versionKey,"a\t\t66"));
    m.apply(shared,true);
    assert(m.suggest("teh").first()=="the");
    assert(m.suggest("zar").first()=="Zarvexa");
    assert(snapshot("hi the\tteh\t2\nhi Zarvexa\t\t3\nZarvexa\t\t3")==shared);
    QStringList history;
    for(int i=0;i<2048;i++)history.append(QString("test ")+QChar('a'+i/676)+QChar('a'+i/26%26)+QChar('a'+i%26)+"\t\t1");
    assert(save(eventsFile(),history.join('\n')));
    QJsonObject request{{"base",batches::base},{"desktopHash",batches::digest("")},
        {"phoneHash",batches::digest(shared)},{"words",shared},{"seen",""},{"modelHash",batches::digest("")}},reply;
    batches::exchange(request,reply);
    auto desktop=reply["words"].toString();
    assert(desktop.count('\n')==2047 && validWeights(versionKey,desktop));
    assert(!desktop.contains("test ") && !desktop.contains("Zarvexa"));
    assert(batches::checkpoint()["phone"]==shared);
    request.remove("words");
    request["desktopHash"]=reply["desktopHash"];
    reply={};
    batches::exchange(request,reply);
    assert(!reply.contains("words") && !reply.contains("projection"));
    assert(QFile::remove(eventsFile()));
    reply={};
    batches::exchange(request,reply);
    assert(reply["words"].isString() && reply["words"].toString().isEmpty());
    auto row=m.engine.evidence("meet","zorvanel","",3);
    for(int i=0;i<127;i++)batches::enqueue(row);
    assert(batches::files().isEmpty());
    batches::enqueue(row);
    assert(batches::files().size()==1);
    batches::processLocal();
    assert(batches::files().isEmpty());
    Predictor trained=m;
    trained.restore(batches::checkpoint());
    assert(trained.engine.shared && !trained.generation.isEmpty());
    auto x=m.engine.previous("meet"),y=m.engine.previous("zorvanel");
    auto residual=trained.engine.shared->run(kb::Context,x);
    assert(kb::dot(residual.data(),y.data(),64)>0);
    batches::clear();
    record(m.engine,"hello friend","",false);
    QFile samples(batches::partial());
    assert(samples.open(QIODevice::ReadOnly));
    auto rows=samples.readAll();
    assert(rows.size()==3*kb::SampleBytes && rows[0]==kb::Context &&
        rows[kb::SampleBytes]==kb::Correction && rows[2*kb::SampleBytes]==kb::Prefix);
    samples.close();batches::clear();QFile::remove(eventsFile());
    QWidget root;
    QLineEdit e(&root);
    e.setGeometry(10,10,420,40);
    root.resize(520,200);
    root.show();e.setFocus();
    QTest::keyClicks(&e,"on my ");
    assert(QTest::qWaitFor([&]{auto panel=root.findChild<QFrame*>("mykbSuggestions");return panel&&panel->isVisible();},5000));
    e.clear();QTest::qWait(80);
    QTest::keyClick(&e,Qt::Key_K,Qt::ControlModifier|Qt::AltModifier);
    auto bed=dynamic_cast<Keybed*>(root.childAt(40,root.height()-20));
    assert(bed);
    for(auto c:QString("typewriter")) {
        int i=qwerty.first().indexOf(c);
        QTest::mouseClick(bed,Qt::LeftButton,Qt::NoModifier,{(2*i+1)*bed->width()/20,bed->height()/8});
    }
    assert(e.text()=="typewriter");
    auto floatingPanel=root.findChild<QFrame*>("mykbSuggestions");
    for(auto sz:{QSize(520,200),QSize(320,350),QSize(820,500)}){
        root.resize(sz);app.processEvents();
        assert(floatingPanel && floatingPanel->isVisible());
        assert(root.rect().contains(floatingPanel->geometry()));
        assert(root.rect().contains(bed->geometry()));
        assert(floatingPanel->geometry().bottom()+1==bed->geometry().top());
        assert(floatingPanel->geometry().width()==bed->width());
        assert(floatingPanel->y()>e.geometry().bottom());
        auto candidates=floatingPanel->findChildren<QPushButton*>();
        assert(candidates.size()==3);
        for(auto button:candidates){
            assert(button->isVisible() && floatingPanel->rect().contains(button->geometry()));
            assert(root.childAt(button->mapTo(&root,button->rect().center()))==button);
            assert(qAbs(button->width()-candidates.front()->width())<=1);
        }
        assert(!root.grab().isNull());
    }
    root.resize(520,200);app.processEvents();
    e.clear();
    bed->swipe(trace,false);
    assert(e.text()=="hello");
    QTest::keyClick(&e,Qt::Key_Backspace);
    assert(e.text().isEmpty());
    bed->swipe(trace,false);
    QTest::keyClick(&e,Qt::Key_Backspace);
    QTest::keyClicks(&e,"hullo ");
    QSettings feedback(dataDir()+"/settings.ini",QSettings::IniFormat);
    assert(feedback.value("swipeCount").toInt()==2);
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
    {
        Keybed keys;
        keys.resize(540,206);
        QStringList taps;
        keys.tap=[&](QString key){
            taps<<key;
            // A synchronous provider refresh can hide the surface on tap.
            keys.cancelPress();
        };
        QTest::mousePress(&keys,Qt::LeftButton,{},QPoint(510,126));
        QTest::qWait(500);
        assert(taps==QStringList{"Backspace"});
        keys.tap=[&](QString key){taps<<key;};
        keys.show();
        QTest::mousePress(&keys,Qt::LeftButton,{},QPoint(510,126));
        keys.hide();
        QTest::qWait(500);
        assert(taps.size()==2);
        keys.show();
        QTest::mousePress(&keys,Qt::LeftButton,{},QPoint(510,126));
        for(int i=0;i<60 && taps.size()<4;i++)QTest::qWait(20);
        assert(taps.size()>=4);
        QTest::mouseRelease(&keys,Qt::LeftButton,{},QPoint(510,126));
        const auto count=taps.size();
        QTest::qWait(180);
        assert(taps.size()==count);
        // Press before another paint to check both layout cache keys.
        auto click=[&](int x,int y){QTest::mouseClick(&keys,Qt::LeftButton,{},QPoint(x,y));};
        click(24,25);
        assert(taps.last()=="q");
        click(30,180);
        click(24,25);
        assert(taps.last()=="1");
        click(30,180);
        keys.resize(900,206);
        click(72,25);
        assert(taps.last()=="q");
    }
    puts("mywm pages, model, Qt plugin completion, correction and password checks passed");
}
