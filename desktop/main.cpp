#include <QtWidgets>
#include <QtNetwork>
#include "editor.h"
#include "history.h"

int main(int argc, char **argv) {
    QApplication app(argc, argv);
    const bool test = app.arguments().contains("--test");
    QTemporaryDir fixture(".tmp/fixture-XXXXXX");
    if(test) {
        if(!fixture.isValid()) return 4;
        qputenv("XDG_DATA_HOME",fixture.path().toUtf8());
    }
    app.setApplicationVersion("0.1.0");
    app.setDesktopFileName("dev.mykb");
    app.setWindowIcon(QIcon("desktop/mykb.svg"));
    QWidget window;
    window.setWindowTitle("mykb  /  Centeral");
    window.resize(580,700);
    auto layout = new QVBoxLayout(&window);
    auto status = new QLabel("Waiting for phone");
    auto clipboard = app.clipboard();
    QSslServer server;
    QFile certFile(".tmp/dc.pem"), keyFile(".tmp/dc.key");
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
    for(int i=0;i<12;i++) code += QString::number(QRandomGenerator::system()->bounded(10));
    QString pin = cert.digest(QCryptographicHash::Sha256).toHex().left(16) + code.toLatin1();
    if (test) QTextStream(stdout) << server.serverPort() << " " << pin << Qt::endl;
    auto heading = new QLabel("mykb    /    0.1.0 alpha");
    heading->setStyleSheet("font-size:24px;font-weight:bold");
    layout->addWidget(heading);
    auto draft=new QPlainTextEdit;
    draft->setPlaceholderText("Type here  •  Alt+1 / 2 / 3 to accept  •  Esc to hide");
    draft->setMaximumHeight(100);
    layout->addWidget(draft);
    Suggestions suggestions("app/src/main/assets",&app);
    auto tools=new QHBoxLayout;
    layout->addLayout(tools);
    auto copy=new QPushButton("Set DC");
    auto send=new QPushButton("Set phone");
    auto reset=new QPushButton("Forget DC learning");
    tools->addWidget(copy);tools->addWidget(send);tools->addWidget(reset);
    QObject::connect(copy,&QPushButton::clicked,[&] {
        if(!draft->toPlainText().isEmpty()) clipboard->setText(draft->toPlainText());
    });
    QObject::connect(reset,&QPushButton::clicked,[&] {
        if(QMessageBox::question(&window,"mykb","Forget all DC examples and imported weights?")==QMessageBox::Yes) {
            save(eventsFile(),{});save(peerFile(),{});
        }
    });
    QProcess bridge;
    auto network=new QLabel("Connecting to Centeral…");
    layout->addWidget(network);
    QObject::connect(&bridge,&QProcess::readyReadStandardOutput,[&] {
        if(bridge.readAllStandardOutput().trimmed()=="Ready")
            network->setText("Centeral ready   •   Pair with this code");
    });
    auto failed=[&]{network->setText("Centeral offline   •   Restart mykb after connecting");};
    QObject::connect(&bridge,&QProcess::errorOccurred,failed);
    QObject::connect(&bridge,&QProcess::finished,failed);
    if(!test) bridge.start(".tmp/target/release/mykb-centeral",QStringList{"open"});
    auto pairing = new QLabel(pin);
    pairing->setStyleSheet("font: 18px monospace");
    layout->addWidget(pairing);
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
            auto item = new QListWidgetItem((s==current?"●  ":"    ")+s.simplified().left(160),view);
            item->setData(Qt::UserRole,s);
        }
        view->setCurrentRow(qBound(0,selected,view->count()-1));
    };
    bool connected=false;
    auto putPhone = [&](QString text) {
        if(!connected || !pending.isEmpty() || text.size()>2048) {
            status->setText("Connect phone • Wait for transfer • Limit 2048 characters");return;
        }
        pending={{"id",QUuid::createUuid().toString()},{"text",text}};
    };
    QObject::connect(send,&QPushButton::clicked,[&]{
        if(!draft->toPlainText().isEmpty()) putPhone(draft->toPlainText());
    });
    auto home=qEnvironmentVariable("XDG_STATE_HOME",QDir::homePath()+"/.local/state");
    History history{test?fixture.path():home+"/mywm/clipboard-blobs"};
    History shared{history.dir};
    auto nav=new QHBoxLayout;
    layout->addLayout(nav);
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
        layout->addWidget(new QLabel(view==dc?"DC history":"Phone history"));
        layout->addWidget(view);
        auto buttons = new QHBoxLayout;
        layout->addLayout(buttons);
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
        connected=false;
        local.clear(); remote.clear(); now.clear(); other.clear(); pending={};
        phone->clear(); shared=History{history.dir};
        status->setText("Disconnected   •   Phone history cleared");
    });
    QObject::connect(&server,&QSslServer::pendingConnectionAvailable,[&]{
        while(auto socket=server.nextPendingConnection()) {
            socket->setReadBufferSize(600000);
            QObject::connect(socket,&QTcpSocket::disconnected,socket,&QObject::deleteLater);
            QTimer::singleShot(5000,socket,&QTcpSocket::abort);
            auto read = [&,socket] {
                if(!socket->canReadLine() || socket->property("done").toBool()) return;
                socket->setProperty("done",true);
                auto r=QJsonDocument::fromJson(socket->readLine()).object();
                auto items=r["items"].toArray();
                if(r["code"].toString()!=code || items.size()>12) { socket->disconnectFromHost(); return; }
                connected=true;
                expiry.start(15000);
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
                    blocked=!test && !window.isActiveWindow();
                    if(!blocked) last=id;
                    if(test) { now=value; local.prepend(value); }
                    else if(!blocked) {
                        if(value.isEmpty()) clipboard->clear(); else clipboard->setText(value);
                    }
                }
                if(test && r["test"].toBool()) putPhone("desktop fixture");
                QJsonObject result{{"ok",true},{"items",QJsonArray::fromStringList(local)},{"now",now}};
                if(!test) {
                    shared.refresh(r["page"].toInt());
                    result["items"]=QJsonArray::fromStringList(shared.items);
                    result["now"]=shared.current;
                    result["missing"]=!shared.available;
                    result["more"]=shared.more();
                    result["blocked"]=blocked;
                }
                auto weights=r.value("weights");
                if(weights.isString() && validWeights(r.value("model").toString(),weights.toString())) {
                    if(weights.toString()==readFile(peerFile()) || save(peerFile(),weights.toString())) {
                        result["model"]=versionKey;
                        result["weights"]=snapshot(readFile(eventsFile()));
                    }
                }
                if(!pending.isEmpty()) result["set"]=pending;
                socket->write(QJsonDocument(result).toJson(QJsonDocument::Compact));
                socket->disconnectFromHost();
            };
            QObject::connect(socket,&QTcpSocket::readyRead,socket,read);
            read();
        }
    });
    if(!test) {
        window.show();
        draft->setFocus();
    }
    int result=app.exec();
    if(!test && bridge.state()!=QProcess::NotRunning) {
        bridge.closeWriteChannel();
        bridge.waitForFinished(-1);
    }
    return result;
}
