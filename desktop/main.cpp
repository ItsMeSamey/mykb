#include <QtWidgets>
#include <QtNetwork>
#include <memory>
#include <sys/stat.h>
#include <unistd.h>
#include "editor.h"
#include <smallthingz/desktop_ui.hpp>
#include "history.h"

int main(int argc, char **argv) {
#ifdef MYKB_QA
    constexpr bool test = true;
    const auto tlsDir=qEnvironmentVariable("MYKB_QA_TLS_DIR");
    const QFileInfo tls(tlsDir);
    const QDir scratch(QDir::current().absoluteFilePath(".tmp"));
    if(tlsDir.isEmpty() || !QDir::isAbsolutePath(tlsDir) || !tls.isDir() || tls.isSymLink()
        || tls.dir().canonicalPath()!=scratch.canonicalPath()
        || !tls.fileName().startsWith("mykb-qa-tls-")) return 64;
    const auto ownedFile=[&](const QString &name) {
        const QFileInfo file(QDir(tlsDir).filePath(name));
        return file.isFile() && !file.isSymLink();
    };
    if(!ownedFile("dc.pem") || !ownedFile("dc.key")) return 64;
    QTemporaryDir fixture(scratch.absoluteFilePath("fixture-XXXXXX"));
    if(!fixture.isValid()) return 4;
    qputenv("XDG_DATA_HOME",fixture.path().toUtf8());
#endif
    QApplication app(argc, argv);
#ifdef MYKB_QA
    if(!app.arguments().contains("--test")) return 64;
    if(dataDir()!=fixture.path()+"/mykb") return 7;
#else
    constexpr bool test = false;
    const auto args = app.arguments();
    if(args.size()>1 && !(args.size()==2 && (args.at(1)=="--background" || args.at(1)=="--float"))
        && !(args.size()==3 && args.at(1)=="--icon")) return 64;
#endif
    app.setApplicationVersion("0.1.0");
    app.setDesktopFileName("dev.mykb");
    smallthingz::DesktopUi desktop(app);
    if(app.arguments().contains("--icon"))
        return logo().save(app.arguments().last())?0:5;
    archive::migrate();
    QSettings prefs(dataDir()+"/settings.ini",QSettings::IniFormat);
    if(app.arguments().contains("--float")){
        prefs.setValue("floating",true);prefs.sync();
        return prefs.status()==QSettings::NoError?0:1;
    }
    prefs.setValue("speechRoot",QDir::currentPath());
    prefs.sync();
    const bool background=app.arguments().contains("--background");
    QLocalServer launcher;
    QString launcherPath;
    std::unique_ptr<QLockFile> startupLock;
    enum class Forward { Absent, Stale, Accepted, Failed };
    auto forwardExisting=[&] {
        QLocalSocket existing;
        existing.connectToServer(launcherPath);
        if(!existing.waitForConnected(350)){
            if(existing.error()==QLocalSocket::ServerNotFoundError)return Forward::Absent;
            if(existing.error()==QLocalSocket::ConnectionRefusedError)return Forward::Stale;
            return Forward::Failed;
        }
        const QByteArray request=background?"wake":"show";
        if(existing.write(request)!=request.size() ||
            (existing.bytesToWrite()>0 && !existing.waitForBytesWritten(500)))return Forward::Failed;
        QByteArray reply;
        QDeadlineTimer deadline(1500);
        for(;;){
            reply+=existing.readAll();
            if(reply.size()>1)return Forward::Failed;
            if(existing.state()==QLocalSocket::UnconnectedState)break;
            if(deadline.hasExpired())return Forward::Failed;
            existing.waitForReadyRead(qMax(1,int(deadline.remainingTime())));
        }
        return reply==QByteArray(1,'\1')?Forward::Accepted:Forward::Failed;
    };
    if(!test){
        app.setQuitOnLastWindowClosed(true);
        launcherPath=QStandardPaths::writableLocation(QStandardPaths::RuntimeLocation)+"/dev.mykb.launch";
        auto forwarded=forwardExisting();
        if(forwarded==Forward::Accepted)return 0;
        if(forwarded==Forward::Failed)return 9;
        // Serialize only actual cold initialization, not ordinary wake/raise.
        // The socket itself is published only when all receiver state exists.
        startupLock=std::make_unique<QLockFile>(launcherPath+".startup");
        if(!startupLock->tryLock(5000))return forwardExisting()==Forward::Accepted?0:9;
        forwarded=forwardExisting();
        if(forwarded==Forward::Accepted)return 0;
        if(forwarded==Forward::Failed)return 9;
        if(forwarded==Forward::Stale){
            struct stat st{};
            const auto native=QFile::encodeName(launcherPath);
            if(lstat(native.constData(),&st)!=0 || !S_ISSOCK(st.st_mode) || st.st_uid!=getuid()
                || !QLocalServer::removeServer(launcherPath))return 9;
        }
        launcher.setSocketOptions(QLocalServer::UserAccessOption);
    }
    auto theme=[&](int mode) {
        desktop.setThemeMode(smallthingz::ThemeMode(mode));
        app.setStyleSheet(flatStyle());
        app.setWindowIcon(QIcon::fromTheme(QStringLiteral("dev.mykb"), QIcon(logo())));
    };
    theme(prefs.value("theme").toInt());
    using namespace smallthingz;
    Panel window(Surface::Content);
    window.setWindowTitle("mykb");
    window.setPalette(app.palette());
    window.resize(748,390);
    auto shell=window.box();
    shell->setContentsMargins(6,6,6,6);shell->setSpacing(4);
    auto tools=new Panel(Surface::Chrome,nullptr,QBoxLayout::LeftToRight);
    auto stack=new QStackedWidget;
    auto kb=new Keybed;
    stack->addWidget(kb);
    auto drawer=[&](){
        auto panel=new Panel(Surface::Side);
        stack->addWidget(panel);
        auto scroll=new QScrollArea;
        scroll->setFrameShape(QFrame::NoFrame);
        scroll->setWidgetResizable(true);
        auto inner=new Panel(Surface::Side);
        scroll->setWidget(inner);panel->box()->addWidget(scroll);
        return inner->box();
    };
    auto layout=drawer(),settings=drawer();
    auto status = new QLabel("Waiting for phone");
    auto clipboard = app.clipboard();
    QSslServer server;
#ifdef MYKB_QA
    QFile certFile(QDir(tlsDir).filePath("dc.pem")), keyFile(QDir(tlsDir).filePath("dc.key"));
#else
    QFile certFile(".tmp/dc.pem"), keyFile(".tmp/dc.key");
#endif
    if (!certFile.open(QIODevice::ReadOnly) || !keyFile.open(QIODevice::ReadOnly)) return 1;
    QSslCertificate cert(&certFile);
    QSslKey key(&keyFile,QSsl::Rsa);
    if (cert.isNull() || key.isNull()) return 2;
    auto config = QSslConfiguration::defaultConfiguration();
    config.setLocalCertificate(cert);
    config.setPrivateKey(key);
    server.setSslConfiguration(config);
    if (!server.listen(QHostAddress::LocalHost,test ? 0 : 41657)) {
        qCritical() << server.errorString();
        return 3;
    }
    QString code;
    for(int i=0;i<8;i++) code+=QString("%1").arg(QRandomGenerator::system()->generate(),8,16,QChar('0'));
    QString pin = cert.digest(QCryptographicHash::Sha256).toHex() + code.toLatin1();
#ifdef MYKB_QA
    QTextStream(stdout) << server.serverPort() << " " << pin << Qt::endl;
#endif
    auto draft=new QPlainTextEdit;
    draft->setPlaceholderText("Type or swipe");
    draft->setFixedHeight(62);
    shell->addWidget(draft);
    shell->addWidget(tools);
    shell->addWidget(stack,1);
    Suggestions suggestions("app/src/main/assets",&app);
    suggestions.bind(kb);
    auto tool=[&](QString name,QString icon,QStyle::StandardPixmap fallback) {
        auto b=new IconButton(name,icon,fallback);
        b->setFocusPolicy(Qt::NoFocus);
        b->setFixedSize(40,38);b->setIconSize({21,21});
        tools->box()->addWidget(b);
        return b;
    };
    auto floating=tool("Show keyboard in the focused app","input-keyboard",QStyle::SP_TitleBarNormalButton);
    QObject::connect(floating,&QToolButton::clicked,[&]{
        prefs.setValue("floating",true);prefs.sync();
        window.showMinimized();
    });
    auto clips=tool("Clipboard","edit-paste",QStyle::SP_FileDialogListView);
    auto undo=tool("Undo","edit-undo",QStyle::SP_ArrowBack);
    auto redo=tool("Redo","edit-redo",QStyle::SP_ArrowForward);
    QObject::connect(undo,&QToolButton::clicked,draft,&QPlainTextEdit::undo);
    QObject::connect(redo,&QToolButton::clicked,draft,&QPlainTextEdit::redo);
    auto strip=new QFrame;
    tools->box()->addWidget(strip,1);
    suggestions.dock(strip,draft);
    auto mic=tool("Dictate","audio-input-microphone",QStyle::SP_MediaVolume);
    auto configButton=tool("Settings","configure",QStyle::SP_FileDialogDetailedView);
    auto switchTo=[=](int n){
        stack->setCurrentIndex(n);clips->setChecked(n==1);configButton->setChecked(n==2);
        draft->setFocus();
    };
    clips->setCheckable(true);configButton->setCheckable(true);
    QObject::connect(clips,&QToolButton::clicked,[=](bool checked){switchTo(checked?1:0);});
    QObject::connect(configButton,&QToolButton::clicked,[=](bool checked){switchTo(checked?2:0);});
    auto back=new QShortcut(QKeySequence(Qt::Key_Escape),stack);
    QObject::connect(back,&QShortcut::activated,[=]{switchTo(0);});
    auto hints=new QLabel;
    hints->hide();shell->addWidget(hints);
    suggestions.status=[=](QString message){hints->setText(message);hints->show();};
    QObject::connect(mic,&QToolButton::clicked,[&]{suggestions.dictate();});
    auto header=new QHBoxLayout;
    auto source=new QComboBox;
    source->addItems({"DC   /   mywm","Phone"});
    header->addWidget(source);
    auto copy=new QPushButton("Copy draft to DC"),send=new QPushButton("Copy draft to phone");
    send->setEnabled(false);
    header->addWidget(copy);header->addWidget(send);header->addStretch();
    auto close=new QPushButton("Back to keys");
    QObject::connect(close,&QPushButton::clicked,[=]{switchTo(0);});
    header->addWidget(close);layout->addLayout(header);
    auto section=[&](QString text){
        auto label=new QLabel(text);label->setObjectName("section");settings->addWidget(label);
    };
    section("Appearance");
    auto mode=new QComboBox;
    mode->addItems({"System","Light","Dark"});
    mode->setCurrentIndex(prefs.value("theme").toInt());settings->addWidget(mode);
    QObject::connect(mode,&QComboBox::currentIndexChanged,[&](int i){prefs.setValue("theme",i);theme(i);window.setPalette(app.palette());});
    settings->addSpacing(10);section("Typing");
    auto respect=new QCheckBox("Respect app suggestion settings");
    respect->setChecked(prefs.value("respectSuggestions",true).toBool());
    QObject::connect(respect,&QCheckBox::toggled,[&](bool on){prefs.setValue("respectSuggestions",on);prefs.sync();});
    settings->addWidget(respect);
    auto correct=new QCheckBox("Correct spelling on Space. Backspace restores your word.");
    correct->setChecked(prefs.value("correct",true).toBool());
    QObject::connect(correct,&QCheckBox::toggled,[&](bool on){prefs.setValue("correct",on);});
    settings->addWidget(correct);
    auto reset=new QPushButton("Forget DC learning");
    settings->addWidget(reset,0,Qt::AlignLeft);
    settings->addSpacing(10);section("Offline dictation");
    auto row=new QHBoxLayout;
    auto lang=new QComboBox;
    for(auto value:QJsonDocument::fromJson(readFile("app/src/main/assets/speech.json").toUtf8()).array()){
        auto row=value.toObject();
        lang->addItem(row["label"].toString(),row["id"].toString());
    }
    lang->addItem("Whisper Small · NVIDIA · 486 MB + CUDA runtime","small");
    lang->addItem("Vosk · US English · 40 MB","US");
    lang->addItem("Vosk · Indian English · 36 MB","India");
    auto current=readFile(".tmp/speech/active").trimmed();
    if(current.contains("en-us"))current="US";
    if(current.contains("en-in"))current="India";
    lang->setCurrentIndex(qMax(0,lang->findData(current)));
    auto download=new QPushButton("Download and use");
    auto removeModel=new QPushButton("Remove");
    row->addWidget(lang,1);row->addWidget(download);row->addWidget(removeModel);settings->addLayout(row);
    QProcess installer;
    auto shortcut=new QComboBox;
    for(auto key:{"W","R","D","X","Z","Off"})shortcut->addItem(QString(key)=="Off"?"Hold to dictate · Off":"Hold Super + "+QString(key)+" to dictate",key);
    shortcut->setCurrentIndex(qMax(0,shortcut->findData(prefs.value("dictateKey","W"))));
    QObject::connect(shortcut,&QComboBox::currentIndexChanged,[&](int){prefs.setValue("dictateKey",shortcut->currentData());prefs.sync();});
    settings->addWidget(shortcut);
    auto info=new QLabel("Release to finish dictation");
    settings->addWidget(info);settings->addStretch();
    auto updateModels=[&]{
        auto id=lang->currentData().toString();
        auto path=id=="US"?".tmp/speech/vosk-model-small-en-us-0.15":
            id=="India"?".tmp/speech/vosk-model-small-en-in-0.4":".tmp/asr/"+id;
        removeModel->setEnabled(QFileInfo(path).isDir() && installer.state()==QProcess::NotRunning);
    };
    QObject::connect(lang,&QComboBox::currentIndexChanged,updateModels);
    updateModels();
    auto manageModel=[&](bool remove){
        if(remove && QMessageBox::question(&window,"Remove speech model",
            "Remove "+lang->currentText()+" from DC? If active, dictation will stop until you select another model.",
            QMessageBox::Yes|QMessageBox::Cancel,QMessageBox::Cancel)!=QMessageBox::Yes)return;
        lang->setEnabled(false);download->setEnabled(false);removeModel->setEnabled(false);
        info->setText(remove?"Removing speech model…":"Downloading speech model…");
        installer.start("python3",{"desktop/speech.py",remove?"remove":"install",lang->currentData().toString()});
    };
    QObject::connect(download,&QPushButton::clicked,[&]{manageModel(false);});
    QObject::connect(removeModel,&QPushButton::clicked,[&]{manageModel(true);});
    auto finished=[&](int code){
        bool removing=installer.arguments().value(1)=="remove";
        lang->setEnabled(true);download->setEnabled(true);updateModels();
        info->setText(code==2?"Finish dictation or downloads and retry":code?"Speech model change failed":
            removing?"Speech model removed":"Speech model ready");
    };
    QObject::connect(&installer,&QProcess::finished,finished);
    QObject::connect(&installer,&QProcess::errorOccurred,[&](auto error){if(error==QProcess::FailedToStart)finished(1);});
    QObject::connect(copy,&QPushButton::clicked,[&] {
        if(!draft->toPlainText().isEmpty()) clipboard->setText(draft->toPlainText());
    });
    QObject::connect(reset,&QPushButton::clicked,[&] {
        if(QMessageBox::question(&window,"mykb","Forget all DC examples and imported weights?",
            QMessageBox::Yes|QMessageBox::Cancel,QMessageBox::Cancel)==QMessageBox::Yes) {
            save(eventsFile(),{});save(peerFile(),{});batches::clear();
            for(auto k:{"skip","swipe","threshold","count","feedback","trained","remoteNet","swipeCount","gesturePairs"}) prefs.remove(k);
            suggestions.reset();
        }
    });
    QProcess bridge;
    bool connected=false;
    auto network=new QLabel("Connecting to MySync…");
    section("MySync");settings->addWidget(network);
    QTimer idle,notify;
    bool queued=false;
    idle.setSingleShot(true);
    notify.setSingleShot(true);
    QObject::connect(&idle,&QTimer::timeout,[&]{if(!window.isVisible())app.quit();});
    QObject::connect(&bridge,&QProcess::errorOccurred,[&]{
        if(!connected)network->setText("Offer process failed: "+bridge.errorString());
    });
    QObject::connect(&bridge,&QProcess::finished,[&](int exitCode){
        if(queued){queued=false;notify.start(120);}
        if(!connected)network->setText(exitCode?QString("Offer failed (exit %1)").arg(exitCode):"Offer sent; awaiting phone");
    });
    QObject::connect(&notify,&QTimer::timeout,[&]{
        if(bridge.state()!=QProcess::NotRunning){queued=true;return;}
        bridge.start(".tmp/target/release/mykb-centeral",QStringList{"offer"});
        bridge.write(pin.toLatin1()+"\n");
        bridge.closeWriteChannel();
    });
    auto publish=[&]{
        batches::processLocal();
        if(test)return;
        idle.start(20000);
        notify.start(120);
    };
    QObject::connect(clips,&QToolButton::clicked,[&](bool on){if(on)publish();});
    QObject::connect(correct,&QCheckBox::toggled,[&]{prefs.sync();publish();});
    QObject::connect(mode,&QComboBox::currentIndexChanged,[&]{prefs.sync();publish();});
    publish();
    layout->addWidget(status);
    auto dc = new QListWidget;
    auto phone = new QListWidget;
    QStringList local,remote;
    QString now,other,last;
    QJsonObject pending;
    auto draw = [](QListWidget *view,const QStringList &items,QString current) {
        auto selected = view->currentRow();
        view->clear();
        for(auto &s:items) {
            auto item = new QListWidgetItem(s.simplified().left(160),view);
            if(s==current)item->setIcon(QApplication::style()->standardIcon(QStyle::SP_DialogApplyButton));
            item->setData(Qt::UserRole,s);
        }
        view->setCurrentRow(view->count()>0?qBound(0,selected,view->count()-1):-1);
    };
    auto putPhone = [&](QString text) {
        if(!connected || !pending.isEmpty() || text.size()>2048) {
            status->setText("Connect phone • Wait for transfer • Limit 2048 characters");return;
        }
        pending={{"id",QUuid::createUuid().toString()},{"text",text}};
        publish();
    };
    QObject::connect(send,&QPushButton::clicked,[&]{
        if(!draft->toPlainText().isEmpty()) putPhone(draft->toPlainText());
    });
    auto home=qEnvironmentVariable("XDG_STATE_HOME",QDir::homePath()+"/.local/state");
#ifdef MYKB_QA
    History history{fixture.path()};
#else
    History history{home+"/mywm/clipboard-blobs"};
#endif
    History shared{history.dir};
    auto pages=new QStackedWidget;
    layout->addWidget(pages);
    pages->setMinimumHeight(184);
    QObject::connect(source,&QComboBox::currentIndexChanged,pages,&QStackedWidget::setCurrentIndex);
    auto nav=new QHBoxLayout;
    auto newer=new QPushButton("Newer"),older=new QPushButton("Older");
    auto pageLabel=new QLabel;
    nav->addWidget(pageLabel,1);nav->addWidget(newer);nav->addWidget(older);
    auto refresh=[&](int page) {
        if(!history.refresh(page)) return;
        draw(dc,history.items,history.current);
        newer->setEnabled(history.page>0);older->setEnabled(history.more());
        pageLabel->setText(history.available?QString("mywm   •   Page %1").arg(history.page+1):"mywm unavailable");
    };
    QObject::connect(newer,&QPushButton::clicked,[&]{refresh(history.page-1);});
    QObject::connect(older,&QPushButton::clicked,[&]{refresh(history.page+1);});
    QFileSystemWatcher watcher;
    if(!test) {
        watcher.addPath(history.dir);
        QObject::connect(&watcher,&QFileSystemWatcher::directoryChanged,[&]{refresh(history.page);});
        refresh(0);
    }
    for(auto view:{dc,phone}) {
        auto pane=new QWidget;
        pages->addWidget(pane);
        auto box=new QVBoxLayout(pane);
        box->setContentsMargins(0,0,0,0);
        if(view==dc) box->addLayout(nav);
        box->addWidget(view);
        compact(*view);
        auto buttons = new QHBoxLayout;
        box->addLayout(buttons);
        auto paste=[=]{
            if(auto item=view->currentItem()) {
                switchTo(0);draft->insertPlainText(item->data(Qt::UserRole).toString());
            }
        };
        auto insert=new QPushButton("Insert");
        buttons->addWidget(insert);
        QObject::connect(insert,&QPushButton::clicked,paste);
        QObject::connect(view,&QListWidget::itemActivated,paste);
        for(bool toPhone:{false,true}) {
            auto b = new QPushButton(toPhone?"Copy to phone":"Copy to DC");
            buttons->addWidget(b);
            QObject::connect(b,&QPushButton::clicked,[&,view,toPhone] {
                if(auto item=view->currentItem()) {
                    auto s=item->data(Qt::UserRole).toString();
                    if(toPhone) putPhone(s); else clipboard->setText(s);
                }
            });
        }
        auto clear = new QPushButton(view==dc?"Clear DC clipboard":"Clear phone clipboard");
        buttons->addWidget(clear);
        QObject::connect(clear,&QPushButton::clicked,[&,view] {
            if(view==dc) clipboard->clear(); else putPhone("");
        });
    }
    QTimer expiry;
    expiry.setSingleShot(true);
    QObject::connect(&expiry,&QTimer::timeout,[&]{
        connected=false;send->setEnabled(false);network->setText("Disconnected");
        local.clear(); remote.clear(); now.clear(); other.clear(); pending={};
        phone->clear(); shared=History{history.dir};
        status->setText("Disconnected   •   Phone history cleared");
    });
    QObject::connect(&server,&QSslServer::pendingConnectionAvailable,[&]{
        while(auto socket=server.nextPendingConnection()) {
            socket->setReadBufferSize(1200000);
            QObject::connect(socket,&QTcpSocket::disconnected,socket,&QObject::deleteLater);
            QTimer::singleShot(5000,socket,&QTcpSocket::abort);
            auto read = [&,socket] {
                if(!socket->canReadLine() || socket->property("done").toBool()) return;
                socket->setProperty("done",true);
                auto r=QJsonDocument::fromJson(socket->readLine()).object();
                auto items=r["items"].toArray();
                if(r["code"].toString()!=code || items.size()>12) { socket->disconnectFromHost(); return; }
                if(!test && !connected)qInfo("Authenticated mykb sync");
                connected=true;send->setEnabled(true);network->setText("Connected");
                expiry.start(120000);
                if(!test)idle.start(15000);
                status->setText("Connected   •   Sharing recent text");
                QStringList values;
                for(auto item:items) if(item.toString().size()<=2048) values.append(item.toString());
                if(remote!=values || other!=r["now"].toString()) {
                    remote=values; other=r["now"].toString();
                    draw(phone,remote,other);
                }
                if(!pending.isEmpty() && r["ack"]==pending.value("id")) pending={};
                auto cmd=QJsonDocument::fromJson(r["set"].toString().toUtf8()).object();
                auto value=cmd["text"].toString();
                auto id=cmd["id"].toString();
                bool blocked=false;
                if(!id.isEmpty() && id!=last && value.size()<=2048) {
#ifdef MYKB_QA
                    last=id;
                    now=value; local.prepend(value);
#else
                    blocked=!window.isActiveWindow();
                    if(!blocked) {
                        last=id;
                        if(value.isEmpty()) clipboard->clear(); else clipboard->setText(value);
                    }
#endif
                }
#ifdef MYKB_QA
                if(r["test"].toBool()) putPhone("desktop fixture");
#endif
                QJsonObject result{{"ok",true},{"items",QJsonArray::fromStringList(local)},{"now",now}};
                if(!test) {
                    shared.refresh(r["page"].toInt(),r["query"].toString().left(128));
                    result["items"]=QJsonArray::fromStringList(shared.items);
                    result["now"]=shared.current;
                    result["missing"]=!shared.available;
                    result["more"]=shared.more();
                    result["blocked"]=blocked;
                }
                if(r.contains("training")){
                    auto token=r["transfer"].toString();
                    auto data=r["training"].toString().toUtf8();
                    if(token.size()==64 && batches::digest(r["training"].toString())==token &&
                       archive::append("phone",data,"phone-"+token))result["stored"]=token;
                }
                if(r.contains("preferences")){
                    auto values=r["preferences"].toObject();
                    if(values["correct"].isBool())correct->setChecked(values["correct"].toBool());
                    auto index=values["theme"].toInt(-1);
                    if(index>=0 && index<3)mode->setCurrentIndex(index);
                    prefs.sync();
                    result["preferences"]=QJsonObject{{"theme",mode->currentIndex()},{"correct",correct->isChecked()}};
                }
                batches::exchange(r,result);
                if(!test && result.contains("phoneHash") && result.value("phoneHash")==r.value("phoneHash")
                    && !r.contains("words") && !result.contains("words") && !result.contains("projection"))
                    qInfo("mykb dictionaries and shared model match");
                if(!pending.isEmpty()) result["set"]=pending;
                socket->write(QJsonDocument(result).toJson(QJsonDocument::Compact));
                socket->disconnectFromHost();
            };
            QObject::connect(socket,&QTcpSocket::readyRead,socket,read);
            read();
        }
    });
    QObject::connect(&launcher,&QLocalServer::newConnection,&window,[&]{
        while(auto client=launcher.nextPendingConnection()){
            auto show=[&,client]{
                if(client->bytesAvailable()<4)return;
                auto event=client->read(4);
                if(event!="wake" && event!="show"){client->abort();return;}
                publish();
                if(event=="show"){
                    window.showNormal();window.raise();window.activateWindow();draft->setFocus();
                }
                client->write(QByteArray(1,'\1'));
                client->disconnectFromServer();
            };
            QObject::connect(client,&QLocalSocket::readyRead,&window,show);
            QObject::connect(client,&QLocalSocket::disconnected,client,&QObject::deleteLater);
            show();
        }
    });
    if(!test){
        if(!launcher.listen(launcherPath))return 9;
        startupLock->unlock();
        if(!background){
            window.show();
            draft->setFocus();
        }
    }
#ifdef MYKB_QA
    if(app.arguments().contains("--snapshot")) {
        window.show();draft->setFocus();app.processEvents();
        for(auto c:QString("ki hoya ")) kb->tap(c==' '?QString("Space"):QString(c));
        if(draft->toPlainText()!="ki hoya ") return 8;
        draft->moveCursor(QTextCursor::End);app.processEvents();
        return window.grab().save(app.arguments().last())?0:6;
    }
#endif
    int result=app.exec();
    notify.stop();
    if(!test && bridge.state()!=QProcess::NotRunning) {
        bridge.closeWriteChannel();
        if(!bridge.waitForFinished(5000))bridge.terminate();
    }
    return result;
}
