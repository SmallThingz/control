// The heartbeat describes MCP health. Only systemd knows whether this
// user unit can be started or stopped (including while it is restarting).
class ServiceButton : public QPushButton {
    ControlSystemctl command;
    QLabel *notice;
    std::optional<bool> running;
    std::optional<bool> requested;
    bool invalid = false;
    QString failure;
    const int queryTimeout, actionTimeout;

    void display(QString text, bool available, QString warning = {}) {
        if (text == this->text() && notice->text() == warning && isEnabled() == available) return;
        setText(text);
        setEnabled(available);
        setAccessibleName(text + " Control service");
        const bool active = running.value_or(false);
        setIcon(available ? QIcon::fromTheme(active ? "media-playback-stop" : "media-playback-start",
            style()->standardIcon(active ? QStyle::SP_MediaStop : QStyle::SP_MediaPlay)) : QIcon());
        notice->setText(warning);
        notice->setVisible(!warning.isEmpty());
    }
    void showQuery(ControlSystemctl::Result result) {
        const auto fields = result.output.split('\n');
        // A click during a status check has an explicit desired state. If
        // the current query proves that state has already been reached (or
        // its transition is underway), do not submit a redundant action.
        // Otherwise retire the query and perform the single queued action.
        if (requested) {
            const bool active = fields.contains("ActiveState=active") || fields.contains("ActiveState=reloading")
                || fields.contains("ActiveState=activating");
            const bool stopped = fields.contains("ActiveState=inactive") || fields.contains("ActiveState=failed")
                || fields.contains("ActiveState=deactivating");
            if (!result.success() || !fields.contains("LoadState=loaded") || (*requested ? !active : !stopped)) {
                runRequested();
                return;
            }
            requested.reset();
            failure.clear();
        }
        if (!result.success() || !fields.contains("LoadState=loaded")) {
            running.reset();
            display("Unavailable", false, result.outcome == ControlSystemctl::Outcome::TimedOut
                ? "Service status check timed out" : "Check control.service");
            return;
        }
        if (fields.contains("ActiveState=deactivating")) {
            running.reset();
            display("Stopping…", false);
            return;
        }
        const bool active = fields.contains("ActiveState=active") || fields.contains("ActiveState=reloading")
            || fields.contains("ActiveState=activating");
        if (!active && !fields.contains("ActiveState=inactive") && !fields.contains("ActiveState=failed")) {
            running.reset();
            display("Checking…", false);
            return;
        }
        if (running && *running != active) failure.clear();
        running = active;
        if (!active && !QFileInfo::exists(root + "control.config.json")) {
            display("Start", false, "Set up the connection first");
            return;
        }
        QString warning = failure;
        if (fields.contains("SubState=auto-restart")) warning = "Restarting…";
        else if (fields.contains("ActiveState=failed")) warning = "Service failed";
        else if (active && invalid) warning = "Invalid MCP settings";
        display(active ? "Stop" : "Start", true, warning);
    }
    void runRequested() {
        if (command.retired() || command.busy() || !requested) return;
        const bool target = *requested;
        requested.reset();
        failure.clear();
        display(target ? "Starting…" : "Stopping…", false);
        command.start({"--user", target ? "start" : "stop", "control.service"}, actionTimeout,
            [this,target](ControlSystemctl::Result result) {
                if (!result.success()) failure = result.outcome == ControlSystemctl::Outcome::TimedOut
                    ? (target ? "Start request timed out" : "Stop request timed out")
                    : (target ? "Start request failed" : "Stop request failed");
                // systemd may have committed an action even if its client
                // timed out. Query actual state instead of assuming failure.
                poll();
            });
    }
public:
    explicit ServiceButton(QLabel *message, QString program = QStringLiteral("systemctl"), int queryMs = 5000, int actionMs = 15000)
        : command(std::move(program)), notice(message), queryTimeout(queryMs), actionTimeout(actionMs) {
        display("Checking…", false);
        setObjectName("primary");
        connect(this, &QPushButton::clicked, this, [this] {
            if (command.retired() || !running || requested) return;
            requested = !*running;
            display(*requested ? "Starting…" : "Stopping…", false);
            runRequested();
        });
    }
    void refresh(bool invalidSettings) {
        invalid = invalidSettings;
        poll();
    }
    void retire() { requested.reset(); command.cancel(); }
private:
    void poll() {
        if (command.retired() || command.busy()) return;
        if (requested) { runRequested(); return; }
        command.start({"--user", "show", "-p", "LoadState,ActiveState,SubState", "control.service"}, queryTimeout,
            [this](ControlSystemctl::Result result) { showQuery(std::move(result)); });
    }
};
