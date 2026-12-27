#pragma once
#include <QCheckBox>
#include <QCoreApplication>
#include <QHBoxLayout>
#include <QIcon>
#include <QLabel>
#include <QProcess>
#include <QPushButton>
#include <QTimer>
#include <QVBoxLayout>
#include <functional>
#include <optional>
#include <utility>

// One asynchronous child per owner. A timed out action may have reached
// systemd, so callers must query the actual state rather than undo it blindly.
class ControlSystemctl : public QObject {
public:
    enum class Outcome { Exited, FailedToStart, AbnormalExit, TimedOut, OutputLimit };
    struct Result {
        Outcome outcome;
        int code;
        QByteArray output;
        bool success() const { return outcome == Outcome::Exited && code == 0; }
    };
    using Completion = std::function<void(Result)>;

    explicit ControlSystemctl(QString program = QStringLiteral("systemctl"), QObject *parent = nullptr)
        : QObject(parent), executable(std::move(program)) {
        deadline.setSingleShot(true);
        connect(&deadline, &QTimer::timeout, this, [this] {
            if (!child) return;
            timedOut = true;
            child->kill();
        });
    }
    ~ControlSystemctl() override { cancel(); }
    bool busy() const { return child != nullptr; }
    bool retired() const { return closed; }

    bool start(const QStringList &arguments, int timeoutMs, Completion completion) {
        if (closed || child || !completion || timeoutMs <= 0) return false;
        // The application owns a retiring process; closing a dashboard widget
        // drops its callback immediately and does not wait in the GUI thread.
        auto *p = new QProcess(QCoreApplication::instance());
        child = p;
        finished = std::move(completion);
        output.clear();
        timedOut = overflow = false;
        p->setStandardInputFile(QProcess::nullDevice());
        p->setStandardErrorFile(QProcess::nullDevice());
        connect(p, &QProcess::readyReadStandardOutput, this, [this,p] { collect(p); });
        connect(p, &QProcess::started, this, [this,p] {
            if (child == p && (timedOut || overflow)) p->kill();
        });
        connect(p, &QProcess::finished, this, [this,p](int code, QProcess::ExitStatus exit) {
            complete(p, exit == QProcess::NormalExit ? Outcome::Exited : Outcome::AbnormalExit, code);
        });
        connect(p, &QProcess::errorOccurred, this, [this,p](QProcess::ProcessError error) {
            if (error == QProcess::FailedToStart) complete(p, Outcome::FailedToStart, -1);
        });
        deadline.start(timeoutMs);
        p->start(executable, arguments);
        return true;
    }

    void cancel() {
        closed = true;
        deadline.stop();
        finished = {};
        auto *p = std::exchange(child, nullptr);
        output.clear();
        if (!p) return;
        disconnect(p, nullptr, this, nullptr);
        connect(p, &QProcess::finished, p, [p](int, QProcess::ExitStatus) { p->deleteLater(); });
        connect(p, &QProcess::errorOccurred, p, [p](QProcess::ProcessError error) {
            if (error == QProcess::FailedToStart) p->deleteLater();
        });
        connect(p, &QProcess::started, p, [p] { p->kill(); });
        if (p->state() == QProcess::NotRunning) p->deleteLater();
        else p->kill();
    }

private:
    QString executable;
    QProcess *child = nullptr;
    QTimer deadline;
    Completion finished;
    QByteArray output;
    bool timedOut = false, overflow = false, closed = false;
    static constexpr qsizetype outputLimit = 4096;

    void collect(QProcess *p) {
        if (p != child) return;
        const auto bytes = p->readAllStandardOutput();
        if (overflow) return;
        if (bytes.size() > outputLimit - output.size()) {
            overflow = true;
            output.clear();
            if (p->state() != QProcess::NotRunning) p->kill();
        } else output += bytes;
    }
    void complete(QProcess *p, Outcome outcome, int code) {
        if (p != child) return;
        collect(p);
        if (timedOut) outcome = Outcome::TimedOut;
        else if (overflow) outcome = Outcome::OutputLimit;
        deadline.stop();
        child = nullptr;
        disconnect(p, nullptr, this, nullptr);
        p->deleteLater();
        auto callback = std::exchange(finished, {});
        auto result = Result{outcome, code, std::exchange(output, {})};
        // Clear ownership before the callback, which may start the next
        // query synchronously. Do not touch this after the callback.
        if (callback) callback(std::move(result));
    }
};

// `is-enabled` has a nonzero exit status for an explicitly disabled unit.
// Runtime-only enabling is not persistent login setup. Unknown/masked/static
// must not be presented as a known unchecked preference.
inline std::optional<bool> controlLoginEnabled(const ControlSystemctl::Result &result) {
    if (result.outcome != ControlSystemctl::Outcome::Exited) return std::nullopt;
    const auto state = result.output.trimmed();
    if (result.code == 0 && state == "enabled") return true;
    if ((result.code == 0 && state == "enabled-runtime") || (result.code == 1 && state == "disabled")) return false;
    return std::nullopt;
}

class LoginServiceToggle final : public QWidget {
    ControlSystemctl command;
    QCheckBox *boot = new QCheckBox("Start at login", this);
    QPushButton *retry = new QPushButton("Retry", this);
    QLabel *notice = new QLabel(this);
    std::optional<bool> known;
    QString warning;
    const int queryTimeout, actionTimeout;

    void pending(const QString &message) {
        boot->setEnabled(false);
        retry->hide();
        notice->setText(message);
        notice->show();
    }
    void unknown(const QString &message, bool retryable) {
        known.reset();
        boot->setTristate(true);
        boot->setCheckState(Qt::PartiallyChecked);
        pending(message);
        retry->setVisible(retryable);
    }
    void query() {
        if (command.retired() || command.busy()) return;
        unknown(warning.isEmpty() ? "Checking login setting…" : warning + " Checking actual setting…", false);
        command.start({"--user", "is-enabled", "control.service"}, queryTimeout,
            [this](ControlSystemctl::Result result) {
                const auto state = controlLoginEnabled(result);
                if (!state) {
                    unknown(result.outcome == ControlSystemctl::Outcome::TimedOut ? "Login setting check timed out."
                        : "Login setting unavailable. Check control.service.", true);
                    return;
                }
                known = *state;
                boot->setTristate(false);
                boot->setChecked(*known);
                boot->setEnabled(true);
                retry->hide();
                if (result.output.trimmed() == "enabled-runtime")
                    notice->setText(warning.isEmpty() ? "Enabled for this session only." : warning + " Enabled for this session only.");
                else notice->setText(warning);
                notice->setVisible(!notice->text().isEmpty());
                warning.clear();
            });
    }
public:
    explicit LoginServiceToggle(QString program = QStringLiteral("systemctl"), int queryMs = 5000, int actionMs = 15000,
        QWidget *parent = nullptr) : QWidget(parent), command(std::move(program)), queryTimeout(queryMs), actionTimeout(actionMs) {
        auto *layout = new QVBoxLayout(this);
        layout->setContentsMargins(0,0,0,0);
        layout->setSpacing(4);
        auto *row = new QHBoxLayout;
        row->setContentsMargins(0,0,0,0);
        row->addWidget(boot);
        retry->setIcon(QIcon::fromTheme("view-refresh"));
        retry->setAccessibleName("Retry login setting check");
        row->addWidget(retry);
        row->addStretch();
        layout->addLayout(row);
        notice->setTextFormat(Qt::PlainText);
        notice->setWordWrap(true);
        layout->addWidget(notice);
        unknown("Checking login setting…", false);
        connect(retry, &QPushButton::clicked, this, &LoginServiceToggle::query);
        connect(boot, &QCheckBox::clicked, this, [this](bool requested) {
            if (command.retired() || command.busy() || !known || requested == *known) return;
            // Keep the last verified setting visible until a fresh query
            // returns. Only this setting is disabled, never the dashboard.
            boot->setChecked(*known);
            pending("Updating login setting…");
            warning.clear();
            command.start({"--user", requested ? "enable" : "disable", "control.service", "--quiet"}, actionTimeout,
                [this](ControlSystemctl::Result result) {
                    if (!result.success()) warning = result.outcome == ControlSystemctl::Outcome::TimedOut
                        ? "Login update timed out." : "Could not confirm login update.";
                    query();
                });
        });
        QTimer::singleShot(0, this, &LoginServiceToggle::query);
    }
    void retire() { command.cancel(); }
};
