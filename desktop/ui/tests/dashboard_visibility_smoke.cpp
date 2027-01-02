// Actual product dashboard, event loop and QProcess. Only a private fixture's
// executables/state are used. No real service, browser, credentials or network.
#include "../main.cpp"
#include <functional>
#include <cstdio>

static bool check(bool ok, const char *message) {
    if (!ok) std::fprintf(stderr, "%s\n", message);
    return ok;
}
static bool waitFor(const std::function<bool()> &predicate, int timeout = 3000) {
    if (predicate()) return true;
    QEventLoop loop;
    QTimer probe, limit;
    probe.setInterval(5);
    limit.setSingleShot(true);
    QObject::connect(&probe, &QTimer::timeout, &loop, [&] { if (predicate()) loop.quit(); });
    QObject::connect(&limit, &QTimer::timeout, &loop, &QEventLoop::quit);
    probe.start(); limit.start(timeout); loop.exec();
    return predicate();
}
static void waitMs(int ms) {
    QEventLoop loop; QTimer::singleShot(ms, &loop, &QEventLoop::quit); loop.exec();
}
static bool put(const QString &path, const QByteArray &bytes, bool executable = false) {
    QFile f(path);
    return f.open(QFile::WriteOnly | QFile::Truncate) && f.write(bytes) == bytes.size() && f.flush()
        && (!executable || f.setPermissions(QFileDevice::ReadOwner | QFileDevice::WriteOwner | QFileDevice::ExeOwner));
}
static int count(const QString &log, const QByteArray &line) {
    QFile f(log);
    if (!f.open(QFile::ReadOnly)) return 0;
    return f.readAll().split('\n').count(line);
}
int main(int argc, char **argv) {
    // The dashboard's unrelated Connection page launches the same binary.
    // Fail that private synthetic query closed, without reentering the test or
    // substituting a successful connection/provider response.
    if (argc == 2 && QByteArray(argv[1]) == "dashboard-connection") return 2;
    if (argc != 1) return 2;
    const auto home = qEnvironmentVariable("CONTROL_DASHBOARD_FIXTURE_HOME");
    if (!check(!home.isEmpty() && home == qEnvironmentVariable("HOME")
        && QDir(home).canonicalPath() == home
        && root == home + "/.config/control/"
        && QFileInfo::exists(home + "/.control-dashboard-fixture")
        && !QFileInfo::exists(root), "not a clean private fixture HOME")) return 2;
    const auto bin = home + "/bin", log = home + "/systemctl.log";
    if (!check(QDir().mkpath(bin) && QDir().mkpath(root)
        && put(root + "control.config.json", "{}")
        && put(bin + "/systemctl", R"SH(#!/bin/sh
printf '%s\n' "$*" >> "$HOME/systemctl.log"
case "$*" in
  "--user show -p LoadState,ActiveState,SubState control.service")
    if [ -e "$HOME/started" ]; then
      printf 'LoadState=loaded\nActiveState=active\nSubState=running\n'
    else
      printf 'LoadState=loaded\nActiveState=inactive\nSubState=dead\n'
    fi ;;
  "--user start control.service")
    /usr/bin/sleep 0.15
    : > "$HOME/started" ;;
  *) exit 1 ;;
esac
)SH", true), "fixture setup failed")) return 2;
    qputenv("PATH", bin.toUtf8()); // Never fall back to the real systemctl.
    qputenv("QT_QPA_PLATFORM", "offscreen");
    QApplication app(argc, argv);
    app.setQuitOnLastWindowClosed(false); // keep the post-close observation loop alive
    constexpr auto query = "--user show -p LoadState,ActiveState,SubState control.service";
    constexpr auto start = "--user start control.service";
    auto queries = [&] { return count(log, query); };
    Control window;
    ServiceButton *service = nullptr;
    for (auto button : window.findChildren<QPushButton *>())
        if (auto candidate = dynamic_cast<ServiceButton *>(button)) service = candidate;
    if (!check(service != nullptr, "actual service owner missing")) return 1;
    waitMs(1250);
    if (!check(queries() == 0, "hidden construction polled service")) return 1;
    window.show();
    if (!check(waitFor([&] { return queries() == 1 && service->isEnabled(); }, 700),
            "first visible epoch did not refresh promptly")
        || !check(waitFor([&] { return queries() >= 2; }, 1800), "visible timer did not poll")) return 1;
    window.hide();
    int n = queries();
    waitMs(1350);
    if (!check(queries() == n, "hidden window still polled")) return 1;
    window.show();
    if (!check(waitFor([&] { return queries() == n+1 && service->isEnabled(); }, 700),
            "show did not immediately refresh once")) return 1;
    window.showMinimized();
    if (!check(window.isMinimized(), "offscreen did not model minimization")) return 1;
    n = queries(); waitMs(1350);
    if (!check(queries() == n, "minimized window still polled")) return 1;
    window.showNormal();
    if (!check(waitFor([&] { return queries() == n+1 && service->isEnabled(); }, 700),
            "restore did not immediately refresh once")) return 1;
    n = queries();
    service->click();
    window.hide(); // independently admitted action may finish and reconcile once
    if (!check(waitFor([&] { return count(log, start) == 1 && queries() == n+1 && service->text() == "Stop"; }, 900),
            "admitted action did not settle exactly once while hidden")) return 1;
    waitMs(1350);
    if (!check(queries() == n+1 && count(log, start) == 1, "hidden action left periodic work")) return 1;
    n = queries();
    window.show();
    if (!check(waitFor([&] { return queries() == n+1 && service->text() == "Stop"; }, 700),
            "last show did not refresh")) return 1;
    window.close(); n = queries(); waitMs(1350);
    if (!check(queries() == n && count(log, start) == 1, "closed owner polled")) return 1;
    std::printf("DASHBOARD_VISIBLE_REFRESH actual synthetic systemctl launches=%d start=%d\n",
        queries(), count(log, start));
    return 0;
}
