#include "editor.h"
#include <QGenericPlugin>
class MykbPlugin:public QGenericPlugin {
    Q_OBJECT
    Q_PLUGIN_METADATA(IID QGenericPluginFactoryInterface_iid FILE "plugin.json")
public:
    QObject *create(const QString &key,const QString &) override {
        if(key.toLower()!="mykb") return nullptr;
        auto plugin=new QObject;
        QTimer::singleShot(0,plugin,[]{
            if(auto app=qobject_cast<QApplication*>(QCoreApplication::instance()))
                new Suggestions(qEnvironmentVariable("MYKB_ASSETS"),app);
        });
        return plugin;
    }
};
#include "plugin.moc"
