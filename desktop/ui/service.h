// The heartbeat describes MCP health. Only systemd knows whether this
// user unit can be started or stopped (including while it is restarting).
class ServiceButton : public QPushButton {
    QProcess query, action;
    QLabel *notice;
    bool running = false;
    bool invalid = false;
    QString failure;

    void display(QString text, bool available, QString warning = {}) {
        if (text == this->text() && notice->text() == warning && isEnabled() == available) return;
        setText(text);
        setEnabled(available);
        setAccessibleName(text + " Control service");
        setIcon(available ? QIcon::fromTheme(running ? "media-playback-stop" : "media-playback-start",
            style()->standardIcon(running ? QStyle::SP_MediaStop : QStyle::SP_MediaPlay)) : QIcon());
        notice->setText(warning);
        notice->setVisible(!warning.isEmpty());
    }

public:
    explicit ServiceButton(QLabel *message) : notice(message) {
        display("Checking…", false);
        setObjectName("primary");
        connect(&query, &QProcess::finished, this, [this](int code, QProcess::ExitStatus exit) {
            const auto fields = query.readAllStandardOutput().split('\n');
            if (action.state() != QProcess::NotRunning) return;
            if (code || exit != QProcess::NormalExit || !fields.contains("LoadState=loaded"))
                return display("Unavailable", false, "Check control.service");
            if (fields.contains("ActiveState=deactivating")) return display("Stopping…", false);
            const bool wasRunning = running;
            running = fields.contains("ActiveState=active") || fields.contains("ActiveState=reloading")
                || fields.contains("ActiveState=activating");
            if (running != wasRunning) failure.clear();
            if (!running && !fields.contains("ActiveState=inactive") && !fields.contains("ActiveState=failed"))
                return display("Checking…", false);
            if (!running && !QFileInfo::exists(root + "control.config.json"))
                return display("Start", false, "Set up the connection first");
            QString warning = failure;
            if (fields.contains("SubState=auto-restart")) warning = "Restarting…";
            else if (fields.contains("ActiveState=failed")) warning = "Service failed";
            else if (running && invalid) warning = "Invalid MCP settings";
            display(running ? "Stop" : "Start", true, warning);
        });
        connect(&query, &QProcess::errorOccurred, this, [this](QProcess::ProcessError error) {
            if (error == QProcess::FailedToStart) display("Unavailable", false, "Missing systemctl");
        });
        connect(this, &QPushButton::clicked, this, [this] {
            display(running ? "Stopping…" : "Starting…", false);
            failure.clear();
            action.start("systemctl", {"--user", running ? "stop" : "start", "control.service"});
        });
        connect(&action, &QProcess::finished, this, [this](int code, QProcess::ExitStatus exit) {
            if (code || exit != QProcess::NormalExit) failure = running ? "Stop failed" : "Start failed";
            poll();
        });
        connect(&action, &QProcess::errorOccurred, this, [this](QProcess::ProcessError error) {
            if (error == QProcess::FailedToStart) display("Unavailable", false, "Missing systemctl");
        });
    }
    void refresh(bool invalidSettings) {
        invalid = invalidSettings;
        poll();
    }
private:
    void poll() {
        if (query.state() == QProcess::NotRunning && action.state() == QProcess::NotRunning)
            query.start("systemctl", {"--user", "show", "-p", "LoadState,ActiveState,SubState", "control.service"});
    }
};
