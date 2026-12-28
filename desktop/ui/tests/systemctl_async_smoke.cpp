// Synthetic processes only. No real systemctl, service or user configuration.
#include <QtWidgets>
#include <QElapsedTimer>
#include <QTemporaryDir>
#include <QPointer>
#include <memory>
#include <cstdio>
#include "../systemctl_ui.h"
#include "../review_epoch.h"
static QString root; // service.h reads only the synthetic fixture directory.
#include "../service.h"

static bool check(bool value, const char *message) {
    if (!value) std::fprintf(stderr, "%s\n", message);
    return value;
}
static bool waitFor(const std::function<bool()> &predicate, int milliseconds = 3000) {
    if (predicate()) return true;
    QEventLoop loop;
    QTimer probe, limit;
    probe.setInterval(5);
    limit.setSingleShot(true);
    QObject::connect(&probe, &QTimer::timeout, &loop, [&] { if (predicate()) loop.quit(); });
    QObject::connect(&limit, &QTimer::timeout, &loop, &QEventLoop::quit);
    probe.start(); limit.start(milliseconds); loop.exec();
    return predicate();
}
static void waitMs(int milliseconds) {
    QEventLoop loop; QTimer::singleShot(milliseconds, &loop, &QEventLoop::quit); loop.exec();
}
static bool put(const QString &path, const QByteArray &data, bool executable = false) {
    QFile f(path);
    return f.open(QFile::WriteOnly | QFile::Truncate) && f.write(data) == data.size() && f.flush()
        && (!executable || f.setPermissions(QFileDevice::ReadOwner | QFileDevice::WriteOwner | QFileDevice::ExeOwner));
}
static QByteArray read(const QString &path) {
    QFile f(path); return f.open(QFile::ReadOnly) ? f.readAll() : QByteArray();
}

static bool commandFixture() {
    using Outcome=ControlSystemctl::Outcome;
    ControlSystemctl command("/bin/sh");
    int callbacks=0, ticks=0;
    std::optional<ControlSystemctl::Result> result;
    QTimer ticker; ticker.setInterval(5);
    QObject::connect(&ticker,&QTimer::timeout,&ticker,[&]{++ticks;}); ticker.start();
    auto done=[&](ControlSystemctl::Result r){++callbacks;result=std::move(r);};
    if (!check(command.start({"-c","sleep 0.12; printf enabled"},1000,done),"initial child did not start") ||
        !check(!command.start({"-c","printf duplicate"},1000,done),"accepted duplicate child") ||
        !check(waitFor([&]{return result.has_value();}),"first child did not finish") ||
        !check(result->success() && result->output=="enabled" && callbacks==1 && ticks>0,"unresponsive or incorrect query")) return false;
    result.reset();
    if (!check(command.start({"-c","exec /usr/bin/sleep 5"},70,done),"timeout child did not start") ||
        !check(waitFor([&]{return result.has_value();}),"timeout did not retire child") ||
        !check(result->outcome==Outcome::TimedOut && callbacks==2 && !command.busy(),"timeout result/retirement incorrect")) return false;
    result.reset();
    if (!check(command.start({"-c","printf next"},1000,done),"subsequent child blocked") ||
        !check(waitFor([&]{return result.has_value();}),"subsequent child incomplete") ||
        !check(result->output=="next" && callbacks==3,"old result replayed")) return false;
    result.reset();
    if (!check(command.start({"-c","printf '%05000d' 0"},1000,done),"output-cap child did not start") ||
        !check(waitFor([&]{return result.has_value();}),"oversized output did not retire child") ||
        !check(result->outcome==Outcome::OutputLimit && result->output.isEmpty() && callbacks==4 && !command.busy(),"output limit not enforced")) return false;
    waitMs(20);
    if (!check(callbacks==4,"oversized output callback replayed")) return false;
    result.reset();
    if (!check(command.start({"-c","exec /usr/bin/sleep 5"},1000,done),"retirement child did not start")) return false;
    command.cancel();
    if (!check(!command.start({"-c","printf stale"},1000,done),"retired owner accepted work")) return false;
    waitMs(150);
    if (!check(callbacks==4 && !result,"callback delivered after retirement")) return false;
    ControlSystemctl absent("/synthetic-control-systemctl-does-not-exist");
    if (!check(absent.start({},1000,done),"failed-start fixture not admitted") ||
        !check(waitFor([&]{return result.has_value();}),"failed start lost result") ||
        !check(result->outcome==Outcome::FailedToStart && callbacks==5,"failed start not exact one-shot")) return false;
    waitMs(20);
    return check(callbacks==5,"late failed-start duplicate");
}
static bool loginFixture(const QString &dir, const QString &program) {
    using Outcome=ControlSystemctl::Outcome;
    if (!check(controlLoginEnabled({Outcome::Exited,0,"enabled\n"})==std::optional<bool>(true),"enabled parse") ||
        !check(controlLoginEnabled({Outcome::Exited,1,"disabled\n"})==std::optional<bool>(false),"disabled parse") ||
        !check(controlLoginEnabled({Outcome::Exited,0,"enabled-runtime\n"})==std::optional<bool>(false),"runtime-only parse") ||
        !check(!controlLoginEnabled({Outcome::Exited,1,"masked\n"}),"masked treated as unchecked") ||
        !check(!controlLoginEnabled({Outcome::TimedOut,0,"enabled\n"}),"timeout treated as known")) return false;
    if (!put(dir+"/login-state","disabled") || !put(dir+"/login-query-timeout","1")) return false;
    LoginServiceToggle widget(program,100,100);widget.show();
    auto *boot=widget.findChild<QCheckBox*>();auto *retry=widget.findChild<QPushButton*>();
    if (!check(boot && retry,"missing login controls") ||
        !check(waitFor([&]{return retry->isVisible();}),"unknown query offered no retry") ||
        !check(!boot->isEnabled() && boot->checkState()==Qt::PartiallyChecked,"unknown shown as disabled preference"))return false;
    retry->click();
    if (!check(waitFor([&]{return boot->isEnabled();}),"retry did not restore known state") ||
        !check(!boot->isChecked()&&!retry->isVisible(),"retry state incorrect"))return false;
    boot->click();
    if (!check(!boot->isEnabled()&&!boot->isChecked(),"optimistic state or duplicate input accepted") ||
        !check(waitFor([&]{return boot->isEnabled()&&boot->isChecked();}),"enable not verified"))return false;
    if (!put(dir+"/login-action-timeout","1")) return false;
    boot->click();
    if (!check(!boot->isEnabled()&&boot->isChecked(),"unverified disable shown") ||
        !check(waitFor([&]{return boot->isEnabled()&&!boot->isChecked();}),"timed-out action did not re-query committed state"))return false;
    widget.retire();return true;
}
static bool serviceFixture(const QString &dir,const QString &program) {
    root=dir+"/";
    if (!put(root+"control.config.json","{}") || !put(dir+"/service-state","inactive"))return false;
    QLabel notice;ServiceButton button(&notice,program,220,100);button.show();button.refresh(false);
    if (!check(waitFor([&]{return button.isEnabled()&&button.text()=="Start";}),"initial service state") ||
        !put(dir+"/slow-query","1"))return false;
    button.refresh(false);button.refresh(false);button.click();
    if (!check(!button.isEnabled()&&button.text()=="Starting…","click during query not queued") ||
        !check(waitFor([&]{return button.isEnabled()&&button.text()=="Stop";}),"queued start not verified") ||
        !check(!QFile::exists(dir+"/overlap"),"query and action overlapped") ||
        !check(read(dir+"/service-actions")=="start\n","duplicate start"))return false;
    if (!put(dir+"/service-action-timeout","1"))return false;
    button.click();
    if (!check(waitFor([&]{return button.isEnabled()&&button.text()=="Start";}),"timed-out stop not verified") ||
        !check(read(dir+"/service-actions")=="start\nstop\n","duplicate stop"))return false;
    // An independently changed state can satisfy a queued target during
    // the status query; do not issue a redundant start in that case.
    if (!put(dir+"/slow-query","1"))return false;
    button.refresh(false);button.click();
    if (!put(dir+"/service-state","active") ||
        !check(waitFor([&]{return button.isEnabled()&&button.text()=="Stop";}),"already-satisfied target not recognized") ||
        !check(read(dir+"/service-actions")=="start\nstop\n","redundant already-satisfied start"))return false;
    if (!put(dir+"/service-state","inactive"))return false;
    button.refresh(false);
    if (!check(waitFor([&]{return button.isEnabled()&&button.text()=="Start";}),"external service state not refreshed"))return false;
    if (!put(dir+"/service-query-timeout","1"))return false;
    button.refresh(false);
    if (!check(waitFor([&]{return !button.isEnabled()&&button.text()=="Unavailable";}),"status timeout not visible"))return false;
    button.refresh(false);
    if (!check(waitFor([&]{return button.isEnabled()&&button.text()=="Start";}),"status retry did not recover"))return false;
    button.retire();return true;
}
static bool modalReviewFixture(bool requireWaylandExposure = false) {
    enum Scenario { Same, Replacement, Ended, ClearedThenRestored, OwnerDestroyed };
    struct Outcome { bool exposed; bool answered; bool admitted; };
    if (requireWaylandExposure && !check(QGuiApplication::platformName() == "wayland",
            "modal fixture did not use the native Qt Wayland platform")) return false;
    const auto run = [requireWaylandExposure](Scenario scenario) {
        DashboardReviewEpoch review;
        const auto ticket = review.capture();
        bool current = true, exposed = !requireWaylandExposure;
        auto owner = std::make_unique<QWidget>();
        QPointer<QWidget> liveOwner(owner.get());
        QMessageBox box(QMessageBox::Question, "Synthetic review", "Review owned fixture",
                        QMessageBox::Yes | QMessageBox::Cancel);
        const auto answer = [&] {
            // The actual nested Qt modal event loop processes a replacement
            // or retirement before delivering the same Yes response.
            if (scenario == Replacement) review.invalidate();
            else if (scenario == Ended) { review.invalidate(); current = false; }
            else if (scenario == ClearedThenRestored) {
                review.invalidate(); current = false;
                review.invalidate(); current = true;
            } else if (scenario == OwnerDestroyed) {
                owner.reset();
            }
            box.done(QMessageBox::Yes);
        };
        QTimer expose, deadline;
        if (requireWaylandExposure) {
            expose.setInterval(10);
            deadline.setSingleShot(true);
            QObject::connect(&expose, &QTimer::timeout, &box, [&] {
                if (!box.windowHandle() || !box.windowHandle()->isExposed()) return;
                exposed = true;
                expose.stop();
                deadline.stop();
                answer();
            });
            QObject::connect(&deadline, &QTimer::timeout, &box, [&] {
                expose.stop();
                box.done(QMessageBox::Cancel);
            });
            expose.start();
            deadline.start(3000);
        } else QTimer::singleShot(0, &box, answer);
        const bool answered = box.exec() == QMessageBox::Yes;
        return Outcome{exposed, answered, answered && liveOwner && review.admits(ticket, current)};
    };
    const Scenario scenarios[] = {Same, Replacement, Ended, ClearedThenRestored, OwnerDestroyed};
    const char *names[] = {"same", "replacement", "ended", "cleared-then-restored", "owner-destroyed"};
    for (int i = 0; i < 5; ++i) {
        const auto outcome = run(scenarios[i]);
        if (!check(outcome.exposed && outcome.answered, "modal was not actually exposed and answered")
            || !check(outcome.admitted == (scenarios[i] == Same), names[i])) return false;
        if (requireWaylandExposure)
            std::printf("CONTROL_MODAL_CASE %s exposed=1 answered=1 admitted=%d\n",
                        names[i], int(outcome.admitted));
    }
    return true;
}

int main(int argc,char **argv) {
    QApplication app(argc,argv);
    if (app.arguments().contains("--modal-only")) {
        if (!modalReviewFixture(true)) return 1;
        std::puts("CONTROL_MODAL_REVIEW_NATIVE_WAYLAND_PASS");
        return 0;
    }
    QTemporaryDir temp;
    if (!temp.isValid())return 1;
    auto dir=temp.path(), program=dir+"/synthetic-systemctl";
    const QByteArray script=R"SH(#!/bin/sh
set -eu
d=${0%/*}
case "$2" in
is-enabled)
  if [ -f "$d/login-query-timeout" ];then rm "$d/login-query-timeout";exec /usr/bin/sleep 5;fi
  v=$(cat "$d/login-state");printf '%s\n' "$v";[ "$v" = enabled ];;
enable|disable)
  if [ "$2" = enable ];then printf enabled > "$d/login-state";else printf disabled > "$d/login-state";fi
  if [ -f "$d/login-action-timeout" ];then rm "$d/login-action-timeout";exec /usr/bin/sleep 5;fi;;
show)
  if [ -f "$d/service-query-timeout" ];then rm "$d/service-query-timeout";exec /usr/bin/sleep 5;fi
  if [ -f "$d/slow-query" ];then rm "$d/slow-query";: > "$d/inquery";/usr/bin/sleep 0.12;rm "$d/inquery";fi
  printf 'LoadState=loaded\nActiveState=%s\nSubState=running\n' "$(cat "$d/service-state")";;
start|stop)
  if [ -f "$d/inquery" ];then : > "$d/overlap";exit 1;fi
  printf '%s\n' "$2" >> "$d/service-actions"
  if [ "$2" = start ];then printf active > "$d/service-state";else printf inactive > "$d/service-state";fi
  if [ -f "$d/service-action-timeout" ];then rm "$d/service-action-timeout";exec /usr/bin/sleep 5;fi;;
*)exit 2;;
esac
)SH";
    if (!put(program,script,true) || !commandFixture() || !loginFixture(dir,program)
        || !serviceFixture(dir,program) || !modalReviewFixture())return 1;
    std::puts("CONTROL_BOUNDED_SYSTEMCTL_SYNTHETIC_PASS");return 0;
}
