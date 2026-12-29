// Real Qt INI persistence and independent file-lock contention. Run only
// against a new owned directory: provider-preferences-test --fixture PATH.
#include "provider_preferences.h"
#include <cassert>
#include <sys/stat.h>

static QByteArray content(const QString &path){
    QFile file(path);assert(file.open(QIODevice::ReadOnly));return file.readAll();
}
template<class Predicate> static void waitFor(Predicate ready){
    QElapsedTimer clock;clock.start();
    while(!ready() && clock.elapsed()<10000)QThread::msleep(10);
    assert(ready());
}
static void lockStart(QProcess &child,const QString &path){
    child.start(QCoreApplication::applicationFilePath(),{"--lock",path+".lock"});
    assert(child.waitForStarted(1000));
    assert(child.waitForReadyRead(1000));
    assert(child.readAllStandardOutput().trimmed()=="LOCKED");
}
static void lockEnd(QProcess &child){
    assert(child.waitForFinished(4000));
    assert(child.exitCode()==0);
}
static void externalWrite(const QString &path){
    assert(QProcess::execute(QCoreApplication::applicationFilePath(),
                            {"--write",path})==0);
}
int main(int argc,char **argv){
    QCoreApplication app(argc,argv);
    auto args=app.arguments();
    if(args.size()==3 && args[1]=="--lock"){
        QLockFile lock(args[2]);
        if(!lock.tryLock(1000))return 3;
        puts("LOCKED");fflush(stdout);
        QThread::msleep(2000);
        return 0;
    }
    if(args.size()==3 && args[1]=="--write"){
        QSettings settings(args[2],QSettings::IniFormat);
        settings.setValue("external","fresh");settings.sync();
        return settings.status()==QSettings::NoError?0:4;
    }
    if(args.size()!=3 || args[1]!="--fixture")return 2;
    QDir root(args[2]);
    if(!root.exists() && !QDir().mkpath(root.absolutePath()))return 2;
    if(!root.entryList(QDir::AllEntries|QDir::NoDotAndDotDot).isEmpty())return 2;
    auto path=root.filePath("settings.ini");
    {
        QSettings seed(path,QSettings::IniFormat);
        seed.setValue("trained","old");seed.setValue("unrelated","keep");seed.sync();
        assert(seed.status()==QSettings::NoError);
    }
    {
        ProviderPreferences prefs(path);
        assert(prefs.value("trained").toString()=="old");
        QProcess child;lockStart(child,path);
        prefs.setValue("trained","first");
        QThread::msleep(100);
        prefs.setValue("trained","second");
        prefs.setValue("trained","latest");
        prefs.setValue("floating",true);
        assert(prefs.value("trained").toString()=="latest" && prefs.value("floating").toBool());
        assert(content(path).contains("trained=old"));
        lockEnd(child);
        waitFor([&]{auto text=content(path);return text.contains("trained=latest") && text.contains("floating=true");});
        assert(content(path).contains("unrelated=keep"));
        externalWrite(path);prefs.refresh();
        waitFor([&]{return prefs.value("external").toString()=="fresh";});
        struct stat before{},after{};
        assert(stat(QFile::encodeName(path).constData(),&before)==0);
        auto bytes=content(path);
        prefs.setValue("trained","latest");prefs.refresh();QThread::msleep(300);
        assert(prefs.finish()==ProviderPreferences::Shutdown::Complete);
        assert(stat(QFile::encodeName(path).constData(),&after)==0);
        assert(before.st_ino==after.st_ino && before.st_mtim.tv_sec==after.st_mtim.tv_sec &&
               before.st_mtim.tv_nsec==after.st_mtim.tv_nsec && content(path)==bytes);
        puts("PREFERENCES_LATEST_EXTERNAL_NOOP_PASS");
    }
    {
        auto overflow=root.filePath("overflow.ini");
        {QSettings seed(overflow,QSettings::IniFormat);seed.setValue("seed",true);seed.sync();}
        ProviderPreferences prefs(overflow);
        QProcess child;lockStart(child,overflow);
        prefs.setValue("skip/0",true);
        QThread::msleep(100);
        for(int i=1;i<4096;i++)prefs.setValue("skip/"+QString::number(i),true);
        // A repeated update to an already admitted key remains allowed.
        prefs.setValue("skip/0",false);prefs.setValue("skip/0",true);
        prefs.setValue("skip/overflow",true);
        assert(prefs.value("skip/4095").toBool());
        assert(!prefs.value("skip/overflow",false).toBool());
        lockEnd(child);
        waitFor([&]{return content(overflow).contains("4095=true");});
        assert(!content(overflow).contains("overflow=true"));
        assert(prefs.finish()==ProviderPreferences::Shutdown::Pending);
        puts("PREFERENCES_BOUNDED_EXPLICIT_OVERFLOW_PASS");
    }
}
