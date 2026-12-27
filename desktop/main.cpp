#include <QtWidgets>
#include <QtNetwork>

int main(int argc, char **argv) {
    QApplication app(argc, argv);
    const bool test = app.arguments().contains("--test");
    QWidget window;
    window.setWindowTitle("mykb  /  Centeral");
    window.resize(550,540);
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
    auto heading = new QLabel("mykb    /    Clipboard");
    heading->setStyleSheet("font-size:24px;font-weight:bold");
    layout->addWidget(heading);
    layout->addWidget(new QLabel("Centeral TCP   127.0.0.1:41657     •     Pair on phone"));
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
    auto putPhone = [&](QString text) {
        pending={{"id",QUuid::createUuid().toString()},{"text",text}};
    };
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
    bool connected=false;
    auto refresh = [&] {
        if(!connected || test) return;
        now=clipboard->text();
        if(now.size()>2048) now.clear();
        if(!now.isEmpty()) {
            local.removeAll(now);
            local.prepend(now);
            if(local.size()>12) local.removeLast();
        }
        draw(dc,local,now);
    };
    QObject::connect(clipboard,&QClipboard::dataChanged,refresh);
    QObject::connect(&app,&QGuiApplication::applicationStateChanged,[&](auto state){
        if(state==Qt::ApplicationActive) refresh();
    });
    QTimer expiry;
    expiry.setSingleShot(true);
    QObject::connect(&expiry,&QTimer::timeout,[&]{
        connected=false;
        local.clear(); remote.clear(); now.clear(); other.clear(); pending={};
        dc->clear(); phone->clear();
        status->setText("Disconnected   •   History cleared");
    });
    QObject::connect(&server,&QSslServer::pendingConnectionAvailable,[&]{
        while(auto socket=server.nextPendingConnection()) {
            socket->setReadBufferSize(400000);
            QObject::connect(socket,&QTcpSocket::disconnected,socket,&QObject::deleteLater);
            QTimer::singleShot(5000,socket,&QTcpSocket::abort);
            auto read = [&,socket] {
                if(!socket->canReadLine() || socket->property("done").toBool()) return;
                socket->setProperty("done",true);
                auto r=QJsonDocument::fromJson(socket->readLine()).object();
                auto items=r["items"].toArray();
                if(r["code"].toString()!=code || items.size()>12) { socket->disconnectFromHost(); return; }
                if(!connected) { connected=true; refresh(); }
                expiry.start(6000);
                status->setText("Connected   •   Sharing recent text");
                QStringList values;
                for(auto item:items) if(item.toString().size()<=2048) values.append(item.toString());
                if(remote!=values || other!=r["now"].toString()) {
                    remote=values; other=r["now"].toString();
                    draw(phone,remote,other);
                }
                if(r["ack"]==pending["id"]) pending={};
                auto cmd=QJsonDocument::fromJson(r["set"].toString().toUtf8()).object();
                auto value=cmd["text"].toString();
                auto id=cmd["id"].toString();
                if(!id.isEmpty() && id!=last && value.size()<=2048) {
                    last=id;
                    if(test) { now=value; local.prepend(value); }
                    else if(value.isEmpty()) clipboard->clear(); else clipboard->setText(value);
                }
                if(test && r["test"].toBool()) putPhone("desktop fixture");
                QJsonObject result{{"ok",true},{"items",QJsonArray::fromStringList(local)},{"now",now}};
                if(!pending.isEmpty()) result["set"]=pending;
                socket->write(QJsonDocument(result).toJson(QJsonDocument::Compact));
                socket->disconnectFromHost();
            };
            QObject::connect(socket,&QTcpSocket::readyRead,socket,read);
            read();
        }
    });
    if(!test) window.show();
    return app.exec();
}
