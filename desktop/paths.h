#pragma once
#include <QtCore>
#include "predict.h"

#ifdef MYKB_PACKAGED
inline QString packagedAssets(){return QStringLiteral("/usr/share/mykb/assets");}
inline QString packagedSpeech(){return QStringLiteral("/usr/share/mykb/speech.py");}
inline QString speechRuntime(){return dataDir()+"/speech-runtime";}
inline void configureSpeechRuntime(){
    qputenv("MYKB_RUNTIME_ROOT",QFile::encodeName(speechRuntime()));
    qputenv("MYKB_ASSETS",QFile::encodeName(packagedAssets()));
}
#endif
#ifdef MYKB_PACKAGED
#include <QtNetwork>
// The current pointer is atomically committed only after a complete owned pair.
// A cold GUI already owns its startup lock when it calls this function.
inline QString packagedTls(){
    const auto root=dataDir()+"/tls";
    if(!QDir().mkpath(root))return {};
    QFile::setPermissions(root,QFileDevice::ReadOwner|QFileDevice::WriteOwner|QFileDevice::ExeOwner);
    auto valid=[](const QString &dir){
        QFile certFile(dir+"/dc.pem"),keyFile(dir+"/dc.key");
        if(!certFile.open(QIODevice::ReadOnly)||!keyFile.open(QIODevice::ReadOnly))return false;
        const QSslCertificate cert(&certFile);
        const QSslKey key(&keyFile,QSsl::Rsa);
        return !cert.isNull()&&!key.isNull()&&cert.expiryDate()>QDateTime::currentDateTimeUtc().addSecs(3600);
    };
    const auto last=readFile(root+"/current",128).trimmed();
    if(QRegularExpression(QStringLiteral("^generation-[A-Za-z0-9]+$")).match(last).hasMatch()){
        const auto dir=root+"/"+last;
        if(valid(dir))return dir;
    }
    QTemporaryDir next(root+"/generation-XXXXXX");if(!next.isValid())return {};
    QProcess openssl;openssl.setStandardOutputFile(QProcess::nullDevice());openssl.setStandardErrorFile(QProcess::nullDevice());
    openssl.start(QStringLiteral("/usr/bin/openssl"),{"req","-x509","-newkey","rsa:2048","-nodes","-days","365","-subj","/CN=mykb","-keyout",next.filePath("dc.key"),"-out",next.filePath("dc.pem")});
    if(!openssl.waitForStarted(3000)||!openssl.waitForFinished(30000)){openssl.kill();openssl.waitForFinished();return {};}
    if(openssl.exitStatus()!=QProcess::NormalExit||openssl.exitCode()!=0||!valid(next.path()))return {};
    if(!QFile::setPermissions(next.filePath("dc.key"),QFileDevice::ReadOwner|QFileDevice::WriteOwner))return {};
    if(!save(root+"/current",QFileInfo(next.path()).fileName()))return {};
    next.setAutoRemove(false);return next.path();
}
#endif
