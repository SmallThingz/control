// Synthetic local child pipes only. Never invoke cloudflared or a real account.
#include <QtWidgets>
#include <smallthingz/control/dashboard_theme.hpp>
#include <smallthingz/desktop_ui.hpp>
#include <smallthingz/widgets.hpp>
#include <QTemporaryDir>
#include <QElapsedTimer>
#include <QThread>
#include <memory>
#include <cstdio>
static QString root;
#include "../cloudflare_manager.h"

struct ControlCloudflareTransportFixture {
    static bool check(bool value,const char *why) {
        if (!value) std::fprintf(stderr,"%s\n",why);
        return value;
    }
    static bool waitFor(const std::function<bool()> &done,int timeout=3000) {
        QElapsedTimer time;
        time.start();
        while (!done() && time.elapsed()<timeout) {
            QCoreApplication::processEvents(QEventLoop::AllEvents,10);
            QThread::msleep(5);
        }
        return done();
    }
    static bool start(CloudflareManager &m,const QString &script,const QString &path) {
        m.session.start("/usr/bin/sh",{"-c",script,"fixture",path});
        return m.session.waitForStarted(1000);
    }
    static bool rejected(const QString &path) {
        CloudflareManager m([]{});
        if (!check(start(m,"exec /usr/bin/sleep 1",path),"closed channel child did not start")) return false;
        m.session.closeWriteChannel();
        m.catalogue=true;
        m.requestPage(1);
        const QString error="Could not communicate with the managed account helper.";
        if (!check(m.transportFailed && m.terminal && m.state->text()==error,
                   "rejected write did not preserve terminal error over page status")
            || !check(!m.outstanding && !m.catalogue && m.stopping,
                      "rejected write did not retire request and catalogue")
            || !check(!m.send({{"action","inspect"}}),"terminal transport accepted a new write")
            || !check(waitFor([&]{return m.session.state()==QProcess::NotRunning;}),"rejected child did not retire")
            || !check(m.state->text()==error,"child terminal overwrote rejected-write error")) return false;
        return true;
    }
    static bool asynchronous(const QString &dir) {
        int callbacks=0, actualWriteErrors=0;
        CloudflareManager m([&]{++callbacks;});
        QObject::connect(&m.session,&QProcess::errorOccurred,[&](QProcess::ProcessError e) {
            if (e==QProcess::WriteError) ++actualWriteErrors;
        });
        const auto marker=dir+"/closed-stdin";
        if (!check(start(m,"exec 0<&-; : > \"$1\"; exec /usr/bin/sleep 1",marker),
                   "async closed pipe child did not start")
            || !check(waitFor([&]{return QFileInfo::exists(marker);}),"child did not prove closed stdin")) return false;
        auto lock=std::make_unique<QLockFile>(dir+"/synthetic-adoption.lock");
        if (!check(lock->tryLock(0),"synthetic adoption lock unavailable")) return false;
        m.adoptionLock=std::move(lock);
        m.adopting=m.outstanding=true;
        const bool queued=m.send({{"action","adopt"},{"receipt","synthetic-receipt"}});
        const QString error="The connection save could not be confirmed. Reload before making another change.";
        if (!check(queued,"async test did not exercise a write accepted by Qt")
            || !check(waitFor([&]{return actualWriteErrors>0;}),"actual asynchronous QProcess WriteError did not occur")
            || !check(m.transportFailed && m.terminal && m.state->text()==error,
                      "async adoption write did not report uncertainty")
            || !check(m.session.state()!=QProcess::NotRunning && m.adoptionLock && m.adopting,
                      "adoption owner retired before exact child terminal")) return false;
        QLockFile contender(dir+"/synthetic-adoption.lock");
        if (!check(!contender.tryLock(0),"adoption lock released before child retired")) return false;
        m.event({{"event","adopted"}});
        m.event({{"event","error"},{"reason","token_failed"}});
        if (!check(callbacks==0 && m.state->text()==error && m.adoptionLock,
                   "late response replaced uncertain status or released owner")
            || !check(!m.send({{"action","adopt"},{"receipt","repeat"}}),
                      "uncertain adoption was replayed")
            || !check(waitFor([&]{return m.session.state()==QProcess::NotRunning;}),
                      "async child did not retire")
            || !check(!m.adoptionLock && !m.adopting && callbacks==0 && m.state->text()==error,
                      "retirement lost uncertainty or left owner")
            || !check(contender.tryLock(0),"lock not released after exact terminal")) return false;
        return true;
    }
    static bool ordinary(const QString &dir) {
        CloudflareManager m([]{});
        const auto capture=dir+"/received-line";
        if (!check(start(m,"IFS= read -r line; printf '%s\\n' \"$line\" > \"$1\"",capture),
                   "ordinary child did not start")
            || !check(m.send({{"action","page"},{"page",2}}),"ordinary write rejected")
            || !check(waitFor([&]{return m.session.state()==QProcess::NotRunning;}),
                      "ordinary child not retired")) return false;
        QFile received(capture);
        return check(received.open(QIODevice::ReadOnly) &&
                     received.readAll()=="{\"action\":\"page\",\"page\":2}\n" &&
                     !m.transportFailed,"ordinary exact framed write changed");
    }
};

int main(int argc,char **argv) {
    QApplication app(argc,argv);
    QTemporaryDir owned;
    if (!owned.isValid()) return 2;
    root=owned.path()+"/";
    if (!ControlCloudflareTransportFixture::rejected(root+"unused") ||
        !ControlCloudflareTransportFixture::asynchronous(root) ||
        !ControlCloudflareTransportFixture::ordinary(root)) return 1;
    std::puts("CONTROL_CLOUDFLARE_TRANSPORT_PASS");
    return 0;
}
