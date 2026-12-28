// Actual QProcess child and native Qt widget in an isolated MyWM fixture.
// The same executable's synthetic child never reads a real account/config.
#include <QtWidgets>
#include <QElapsedTimer>
#include <QThread>
#include <smallthingz/control/dashboard_theme.hpp>
#include <smallthingz/desktop_ui.hpp>
#include <smallthingz/widgets.hpp>
#include <memory>
#include <cstdio>
#include <cstdlib>
#include <unistd.h>
static QString root;
#include "../cloudflare_manager.h"
#include "../owner_approval.h"
#include "../connection.h"

static QByteArray statusReply() {
    return QJsonDocument(QJsonObject{
        {"revision","synthetic-revision"},{"provider","codex"},{"configured",true},
        {"keep_key",true},{"codex_tunnel_id","synthetic-tunnel"},{"codex_keep_key",true},
        {"codex_editable",true},{"saved_named_id",""},{"saved_named_origin",""},
        {"legacy_api_key",false},{"multi_project",false},{"tunnel_id","synthetic-tunnel"},
        {"work_dir","/synthetic-fixture"},{"origin",""},{"port",0}
    }).toJson(QJsonDocument::Compact);
}
static int childMode() {
    if (qEnvironmentVariable("CONTROL_CONNECTION_PRIVATE_FIXTURE")!="1") return 2;
    const auto mode=qEnvironmentVariable("CONTROL_CONNECTION_CHILD_MODE");
    const auto bytes=statusReply();
    if (mode=="broken") {
        // A valid-looking status can already be buffered while the input
        // pipe fails. Never treat it as confirmation of the reviewed save.
        std::fwrite(bytes.constData(),1,size_t(bytes.size()),stdout);
        std::fflush(stdout);
        ::close(STDIN_FILENO);
        ::sleep(5);
        return 0;
    }
    if (mode!="healthy") return 2;
    QFile input;
    if (!input.open(stdin,QIODevice::ReadOnly)) return 3;
    QJsonParseError error;
    const auto request=QJsonDocument::fromJson(input.readAll(),&error);
    if (error.error!=QJsonParseError::NoError || !request.isObject() ||
        request.object()["action"].toString()!="status") return 4;
    if (std::fwrite(bytes.constData(),1,size_t(bytes.size()),stdout)!=size_t(bytes.size())) return 5;
    std::fflush(stdout);
    return 0;
}

struct ControlConnectionTransportFixture {
    static bool check(bool value,const char *why) {
        if(!value)std::fprintf(stderr,"%s\n",why);
        return value;
    }
    static bool waitFor(const std::function<bool()> &done,int milliseconds=3000) {
        QElapsedTimer elapsed;elapsed.start();
        while(!done()&&elapsed.elapsed()<milliseconds) {
            QCoreApplication::processEvents(QEventLoop::AllEvents,10);
            QThread::msleep(5);
        }
        return done();
    }
    static bool healthy(Connection &p) {
        return waitFor([&]{return p.childIdle()&&p.valid&&!p.reloadRequired;}) &&
            p.revision=="synthetic-revision" && !p.deadline.isActive();
    }
    static bool run() {
        qputenv("CONTROL_CONNECTION_CHILD_MODE","healthy");
        Connection p;
        p.resize(600,500);p.show();
        if (!check(waitFor([&]{return p.windowHandle()&&p.windowHandle()->isExposed();}),
                   "native private Connection window did not expose") ||
            !check(healthy(p),"initial exact status request did not complete")) return false;
        int startErrors=0,writeErrors=0;
        bool heldDuringWriteError=false,notIdleDuringWriteError=false;
        QLockFile contender(root+"control.config.json.lock");
        QObject::connect(&p.child,&QProcess::errorOccurred,&p,[&](QProcess::ProcessError error) {
            if(error==QProcess::FailedToStart)++startErrors;
            if(error==QProcess::WriteError) {
                ++writeErrors;
                heldDuringWriteError=p.activeRequest&&p.lock&&!contender.tryLock(0);
                notIdleDuringWriteError=!p.childIdle();
            }
        });
        p.beginRequest({{"action","status"}},false,"/inputs/nonexistent-control-connection-fixture");
        if (!check(waitFor([&]{return p.childIdle();}),"failed start did not retire exact request") ||
            !check(startErrors==1&&!p.deadline.isActive()&&!p.activeRequest&&!p.valid&&p.reloadRequired,
                   "failed start resurrected deadline or left current request") ||
            !check(p.message->text()=="Could not read the local connection configuration. Reload after checking permissions.",
                   "failed start lost reload guidance")) return false;
        std::puts("CONTROL_CONNECTION_CASE failed-start terminal=1 deadline=0");
        p.refresh();
        if (!check(healthy(p),"explicit reload after failed start did not recover")) return false;
        if (!check(p.lockConfig(),"synthetic configuration lock unavailable")) return false;
        qputenv("CONTROL_CONNECTION_CHILD_MODE","broken");
        p.beginRequest({{"action","save_codex"},{"synthetic_padding",QString(65536,'x')}},true,
            QCoreApplication::applicationFilePath());
        // A provider update cannot cause an idle refresh while the exact
        // failed save still owns its child, nor silently clear uncertainty.
        p.providerRefresh.request();p.drainProviderRefresh();
        if (!check(waitFor([&]{return writeErrors>0;}),"actual asynchronous QProcess WriteError not observed") ||
            !check(heldDuringWriteError&&notIdleDuringWriteError,"write error released lock/idle before child terminal") ||
            !check(waitFor([&]{return p.childIdle();}),"write error did not promptly retire child") ||
            !check(!p.lock&&!p.deadline.isActive()&&!p.valid&&p.reloadRequired&&p.writeFailed,
                   "failed save did not settle as terminal uncertain") ||
            !check(p.message->text()=="Save could not be confirmed. Reload before making another change.",
                   "uncertain save was replaced by apparent success") ||
            !check(contender.tryLock(0),"synthetic lock not released after child terminal")) return false;
        contender.unlock();
        waitFor([]{return false;},100);
        if (!check(p.childIdle()&&p.reloadRequired&&!p.providerRefresh.pending&&!p.providerRefresh.queued,
                   "failed save automatically retried or refreshed")) return false;
        std::puts("CONTROL_CONNECTION_CASE async-write-error terminal=1 uncertain=1 lock-retained=1 no-retry=1");
        qputenv("CONTROL_CONNECTION_CHILD_MODE","healthy");
        p.refresh();
        if (!check(healthy(p),"explicit reload after uncertain save did not recover") ||
            !check(writeErrors==1&&startErrors==1,"unexpected repeated child error")) return false;
        std::puts("CONTROL_CONNECTION_CASE explicit-reload valid=1");
        return true;
    }
};

int main(int argc,char **argv) {
    if(argc==2&&QByteArray(argv[1])=="dashboard-connection")return childMode();
    QApplication app(argc,argv);
    const auto home=QDir::homePath();
    if(QGuiApplication::platformName()!="wayland" ||
       qEnvironmentVariable("CONTROL_CONNECTION_PRIVATE_FIXTURE")!="1" ||
       home!="/work/run/home" || QDir(home).canonicalPath()!=home) return 2;
    root=home+"/.config/control/";
    if (!ControlConnectionTransportFixture::run()) return 1;
    std::puts("CONTROL_CONNECTION_TRANSPORT_NATIVE_WAYLAND_PASS");
    return 0;
}
