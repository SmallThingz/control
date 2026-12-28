#include <QPointer>
#include <utility>
#include "review_epoch.h"
// Included after dashboard helpers. The child inherits a private pipe, never
// a secret-bearing argument or an output/log file.
// One coalesced refresh survives an in-flight status/save. A queued callback
// rechecks idleness because another request may start before the next event.
struct ConnectionRefreshGate {
    bool pending = false, queued = false, closed = false;
    constexpr void request() { if (!closed) pending = true; }
    constexpr bool schedule(bool idle) {
        if (closed || !pending || queued || !idle) return false;
        queued = true;
        return true;
    }
    constexpr bool consume(bool idle) {
        if (!queued) return false;
        queued = false;
        if (closed || !pending || !idle) return false;
        pending = false;
        return true;
    }
    constexpr void retire() { pending = queued = false; }
    constexpr void close() { closed = true; retire(); }
};
// Deterministic source regression: busy adoption, coalesced duplicates,
// another operation occupying the queued turn, no repeat, destruction.
static_assert([] {
    ConnectionRefreshGate gate;
    gate.request();
    gate.request();
    if (gate.schedule(false) || !gate.schedule(true) || gate.schedule(true)) return false;
    if (gate.consume(false) || !gate.schedule(true)) return false;
    if (!gate.consume(true) || gate.schedule(true) || gate.consume(true)) return false;
    gate.request();
    if (!gate.schedule(true)) return false;
    gate.retire();
    if (gate.consume(true) || gate.schedule(true)) return false;
    gate.request();
    if (!gate.schedule(true)) return false;
    gate.close();
    gate.request();
    return !gate.consume(true) && !gate.schedule(true);
}());
class Connection : public QWidget {
    friend struct ControlConnectionTransportFixture;
    QLabel *state = new QLabel("Checking configuration…");
    QLabel *message = new QLabel;
    QWidget *codex = new QWidget;
    QWidget *cloudflare = new QWidget;
#ifdef Q_OS_LINUX
    OwnerApprovalPanel *ownerApproval = new OwnerApprovalPanel;
    CloudflareManager *managedCloudflare = nullptr;
#endif
    QLineEdit *tunnel = new QLineEdit;
    QLineEdit *directory = new QLineEdit;
    QLineEdit *key = new QLineEdit;
    QCheckBox *multi = new QCheckBox("Allow several projects within this access root");
    QCheckBox *replaceLegacy = new QCheckBox("Remove the incompatible legacy API key");
    QPushButton *save = new QPushButton("Save connection");
    QPushButton *reload = new QPushButton("Reload");
#ifdef Q_OS_LINUX
    QPushButton *savedNamed = new QPushButton("Use saved Cloudflare connection");
    QLabel *savedNamedAddress = new QLabel;
#endif
    QProcess child;
    QTimer deadline;
    ConnectionRefreshGate providerRefresh;
    DashboardReviewEpoch connectionReview;
    QByteArray pending;
    std::unique_ptr<QLockFile> lock;
    QString revision, oldId, activeProvider, savedNamedId, savedNamedOrigin;
    bool keeping = false, legacy = false, saving = false, timedOut = false, valid = false, codexEditable = false;
    bool writeFailed = false, reloadRequired = false;
    quint64 requestSerial = 0, activeRequest = 0;

    static QLabel *plain(const QString &text = {}) {
        auto label = new QLabel(text);
        label->setTextFormat(Qt::PlainText);
        label->setWordWrap(true);
        return label;
    }
    QPushButton *portal(const QString &title, const QUrl &url) {
        auto button = new QPushButton(QIcon::fromTheme("internet-web-browser"), title);
        connect(button, &QPushButton::clicked, this, [this, url] {
            if (!QDesktopServices::openUrl(url))
                message->setText("Could not open the browser.");
        });
        return button;
    }
    bool childIdle() const { return !activeRequest && child.state() == QProcess::NotRunning && pending.isEmpty(); }
    void drainProviderRefresh() {
        if (reloadRequired || !providerRefresh.schedule(childIdle())) return;
        QTimer::singleShot(0, this, [this] {
            if (!reloadRequired && providerRefresh.consume(childIdle())) refresh();
        });
    }
    void controls() {
        const bool busy = !childIdle();
        reload->setEnabled(!busy);
#ifdef Q_OS_LINUX
        const bool namedAvailable = valid && activeProvider == "codex" && !savedNamedId.isEmpty() && !savedNamedOrigin.isEmpty();
        savedNamed->setVisible(namedAvailable);
        savedNamedAddress->setVisible(namedAvailable);
        savedNamed->setEnabled(namedAvailable && !busy && !legacy);
#endif
        codex->setEnabled(valid && !busy && codexEditable);
        save->setEnabled(valid && !busy && codexEditable && !tunnel->text().trimmed().isEmpty()
            && !directory->text().trimmed().isEmpty()
            && (!key->text().isEmpty() || (keeping && tunnel->text().trimmed() == oldId))
            && (!legacy || replaceLegacy->isChecked()));
        drainProviderRefresh();
    }
    void clearPending() {
        pending.fill('\0');
        pending.clear();
    }
    void request(QJsonObject data, bool mutation) {
        beginRequest(std::move(data), mutation, QCoreApplication::applicationFilePath());
    }
    void beginRequest(QJsonObject data, bool mutation, const QString &program) {
        if (!childIdle()) return;
        connectionReview.invalidate();
        activeRequest = ++requestSerial;
        if (!activeRequest) activeRequest = ++requestSerial;
        saving = mutation;
        timedOut = writeFailed = false;
        pending = QJsonDocument(data).toJson(QJsonDocument::Compact);
        child.setStandardErrorFile(QProcess::nullDevice());
        // A failed start can synchronously retire this exact request. Arm
        // the deadline before start so it cannot be resurrected afterwards.
        deadline.start(15000);
        child.start(program, {"dashboard-connection"});
        controls();
    }
    void transportFailure() {
        if (!activeRequest || writeFailed) return;
        writeFailed = true;
        // A queued/partially written save may have reached the child. Kill
        // the exact child but retain its lock and busy state until terminal.
        if (child.state() != QProcess::NotRunning) child.kill();
    }
    void failure() {
        activeRequest = 0;
        reloadRequired = true;
        providerRefresh.retire();
        connectionReview.invalidate();
        deadline.stop();
        clearPending();
        lock.reset();
        key->clear();
        valid = false;
        revision.clear();
#ifdef Q_OS_LINUX
        ownerApproval->configure({},0);
#endif
        state->setText("Configuration unavailable");
        message->setText(saving
            ? "Save could not be confirmed. Reload before making another change."
            : "Could not read the local connection configuration. Reload after checking permissions.");
        controls();
    }
    void result(int code, QProcess::ExitStatus exit) {
        if (!activeRequest) return;
        activeRequest = 0;
        connectionReview.invalidate();
        deadline.stop();
        clearPending();
        lock.reset();
        if (timedOut || writeFailed || code || exit != QProcess::NormalExit) { failure(); return; }
        const auto bytes = child.readAllStandardOutput();
        if (bytes.size() > 65536) { failure(); return; }
        QJsonParseError parse;
        const auto doc = QJsonDocument::fromJson(bytes, &parse);
        if (parse.error != QJsonParseError::NoError || !doc.isObject()) { failure(); return; }
        const auto row = doc.object();
        revision = row["revision"].toString();
        const auto provider = row["provider"].toString();
        if (revision.isEmpty() || (provider != "codex" && provider != "cloudflare")
            || !row["configured"].isBool() || !row["keep_key"].isBool()
            || !row["codex_tunnel_id"].isString() || !row["codex_keep_key"].isBool()
            || !row["codex_editable"].isBool() || !row["saved_named_id"].isString()
            || !row["saved_named_origin"].isString()
            || !row["legacy_api_key"].isBool() || !row["multi_project"].isBool()
            || !row["tunnel_id"].isString() || !row["work_dir"].isString()) { failure(); return; }
        valid = true;
        activeProvider = provider;
        savedNamedId = row["saved_named_id"].toString();
        savedNamedOrigin = row["saved_named_origin"].toString();
#ifdef Q_OS_LINUX
        savedNamedAddress->setText(savedNamedOrigin);
#endif
        keeping = row["codex_keep_key"].toBool();
        codexEditable = row["codex_editable"].toBool();
        oldId = row["codex_tunnel_id"].toString();
        const bool isCodex = provider == "codex";
        codex->setVisible(true);
        save->setText(isCodex ? "Save connection" : "Switch to ChatGPT");
        cloudflare->setVisible(true);
        state->setText((isCodex ? QString("ChatGPT secure tunnel") : QString("Cloudflare named tunnel"))
            + (row["configured"].toBool() ? " — local configuration present" : " — setup required"));
        tunnel->setText(oldId);
        directory->setText(row["work_dir"].toString());
        multi->setChecked(row["multi_project"].toBool());
        legacy = row["legacy_api_key"].toBool();
        replaceLegacy->setVisible(legacy);
        replaceLegacy->setChecked(false);
        key->clear();
#ifdef Q_OS_LINUX
        ownerApproval->configure(isCodex ? QString() : row["origin"].toString(),
            quint16(qBound(0,row["port"].toInt(),65535)));
#endif
        key->setPlaceholderText(keeping ? "Leave empty to keep the current reference" : "Runtime API key");
        if (!isCodex) {
            const auto activeId = row["tunnel_id"].toString();
            cloudflare->setToolTip(activeId.isEmpty() ? "Named tunnel identifier unavailable" : activeId);
        } else cloudflare->setToolTip({});
        message->setText(saving
            ? "Saved locally. Start or restart the service explicitly to connect. Credentials are not verified by this page."
            : !codexEditable ? "The inactive ChatGPT configuration is invalid. Correct it before switching."
            : !isCodex ? "Cloudflare is selected. You can explicitly switch back to ChatGPT without deleting the named connection."
            : "Local configuration only. The service status is shown separately.");
        controls();
    }
    void refresh() {
        if (!childIdle()) return;
        reloadRequired = false;
        providerRefresh.retire();
        valid = false;
        revision.clear();
        key->clear();
        message->setText("Reading local configuration…");
        request({{"action", "status"}}, false);
    }
    bool lockConfig() {
        for (const auto &path : {QDir::homePath(), QDir::homePath() + "/.config", QDir(root).absolutePath()}) {
            const QFileInfo info(path);
            if (info.isSymLink() || (info.exists() && !info.isDir())) {
                message->setText("Configuration directory is not a regular directory."); return false;
            }
        }
        if (!QDir().mkpath(root)) { message->setText("Could not create the configuration directory."); return false; }
        auto held = std::make_unique<QLockFile>(root + "control.config.json.lock");
        if (!held->tryLock(100)) { message->setText("Settings are busy. Reload and try again."); return false; }
        lock = std::move(held);
        return true;
    }
#ifdef Q_OS_LINUX
    void activateSavedNamed() {
        if (!valid || !savedNamed->isEnabled()) return;
        const auto id=savedNamedId, origin=savedNamedOrigin, reviewed=revision;
        const auto review = connectionReview.capture();
        QPointer<Connection> owner(this);
        const QString confirmation = "Switch to the saved named Cloudflare connection " + origin
            + "? The current access root and both saved provider profiles will be retained. "
              "No remote resources will be changed and no service will be started or restarted.";
        if (QMessageBox::question(this,"Use saved connection",confirmation,
            QMessageBox::Yes|QMessageBox::Cancel,QMessageBox::Cancel)!=QMessageBox::Yes || !owner) return;
        if (!connectionReview.admits(review, valid && savedNamed->isEnabled() && childIdle()
                && revision == reviewed && activeProvider == "codex"
                && savedNamedId == id && savedNamedOrigin == origin)) {
            message->setText("Connection changed. Review again."); return;
        }
        if (!lockConfig()) return;
        key->clear();
        request({{"action","activate_named"},{"revision",reviewed},{"switch_from","codex"},
            {"tunnel_id",id},{"origin",origin}},true);
    }
#endif
    void apply() {
        if (!valid || !save->isEnabled()) return;
        const auto id = tunnel->text().trimmed();
        const auto path = directory->text();
        const auto reviewed = revision;
        const auto review = connectionReview.capture();
        const bool switching = activeProvider == "cloudflare";
        QPointer<Connection> owner(this);
        const QString confirmation = switching
            ? "Switch the local connection from Cloudflare to ChatGPT and use the selected access root? "
              "The named Cloudflare configuration and credentials will be retained. "
              "No service will be started or restarted."
            : "Use the selected directory as Control's access root and save these connection settings? "
              "No service will be started or restarted.";
        if (QMessageBox::question(this, "Save Control connection", confirmation,
            QMessageBox::Yes | QMessageBox::Cancel, QMessageBox::Cancel) != QMessageBox::Yes || !owner) return;
        // A provider completion or draft edit may have run inside the modal
        // loop. Never combine the reviewed path with a replacement revision,
        // key, or toggle state. The key is not copied for this review.
        if (!connectionReview.admits(review, valid && save->isEnabled() && childIdle()
                && revision == reviewed && (activeProvider == "cloudflare") == switching
                && tunnel->text().trimmed() == id && directory->text() == path)) {
            message->setText("Connection changed. Review again."); return;
        }
        if (!lockConfig()) return;
        QJsonObject data{
            {"action", "save_codex"}, {"revision", reviewed}, {"tunnel_id", id},
            {"work_dir", path}, {"multi_project", multi->isChecked()},
            {"key", key->text().isEmpty() ? QJsonValue(QJsonValue::Null) : QJsonValue(key->text())},
            {"replace_legacy_api_key", legacy && replaceLegacy->isChecked()},
            {"switch_from", switching ? QJsonValue(QString("cloudflare")) : QJsonValue(QJsonValue::Null)}
        };
        key->clear();
        request(data, true);
    }

protected:
    void hideEvent(QHideEvent *event) override {
        QWidget::hideEvent(event);
        if (!saving || child.state() == QProcess::NotRunning) key->clear();
    }
public:
    explicit Connection(QWidget *parent = nullptr) : QWidget(parent) {
        auto outer = new QVBoxLayout(this);
        outer->setContentsMargins(0, 0, 0, 0);
        auto statusRow = new QHBoxLayout;
        state->setTextFormat(Qt::PlainText);
        state->setWordWrap(true);
        statusRow->addWidget(state, 1);
        statusRow->addWidget(reload);
        outer->addLayout(statusRow);
        outer->addWidget(plain("Manage the service connection from the desktop. Sign in to the provider in your normal browser; Control does not capture the account password."));
        auto scroll = new QScrollArea;
        smallthingz::useSlimBars(*scroll, QStringLiteral("controlConnectionScroll"));
        auto content = new QWidget;
        auto body = new QVBoxLayout(content);
        body->setContentsMargins(0, 0, 0, 0);
        auto form = new QFormLayout(codex);
        form->setContentsMargins(0, 8, 0, 0);
        form->setFieldGrowthPolicy(QFormLayout::AllNonFixedFieldsGrow);
        form->addRow(plain("1. Create or select a secure tunnel in your OpenAI organization and use a separate runtime key with Tunnels Read + Use."));
        auto links = new QHBoxLayout;
        links->addWidget(portal("Tunnels", QUrl("https://platform.openai.com/settings/organization/tunnels")));
        links->addWidget(portal("API keys", QUrl("https://platform.openai.com/settings/organization/api-keys")));
        links->addStretch();
        form->addRow(links);
        tunnel->setMaxLength(128);
        form->addRow("Tunnel identifier", tunnel);
        key->setEchoMode(QLineEdit::Password);
        key->setMaxLength(65536);
        key->setInputMethodHints(Qt::ImhHiddenText | Qt::ImhNoPredictiveText | Qt::ImhSensitiveData);
        form->addRow("Runtime key", key);
        auto folder = new QHBoxLayout;
        directory->setReadOnly(true);
        folder->addWidget(directory, 1);
        auto choose = new QPushButton(QIcon::fromTheme("folder-open"), "Choose…");
        folder->addWidget(choose);
        form->addRow("Access root", folder);
        form->addRow(multi);
        form->addRow(replaceLegacy);
        auto actions = new QHBoxLayout;
        save->setObjectName("primary");
        actions->addWidget(save);
        actions->addStretch();
        actions->addWidget(portal("ChatGPT connectors", QUrl("https://chatgpt.com/plugins")));
        form->addRow(actions);
        form->addRow(plain("2. After saving, start the service. Complete connector selection in ChatGPT. This page does not claim your tunnel or account is connected."));
        body->addWidget(codex);
        auto cf = new QVBoxLayout(cloudflare);
        cf->setContentsMargins(0, 8, 0, 0);
        cf->addWidget(plain("Cloudflare managed account"));
#ifdef Q_OS_LINUX
        savedNamedAddress->setTextFormat(Qt::PlainText);
        savedNamedAddress->setWordWrap(true);
        savedNamedAddress->hide();
        savedNamed->hide();
        cf->addWidget(savedNamedAddress);
        cf->addWidget(savedNamed);
        connect(savedNamed,&QPushButton::clicked,this,&Connection::activateSavedNamed);
        managedCloudflare = new CloudflareManager([this] {
            providerRefresh.request();
            drainProviderRefresh();
        });
        cf->addWidget(managedCloudflare);
        cf->addWidget(ownerApproval);
        ownerApproval->hide();
#else
        cf->addWidget(plain("Managed account setup is not available on this platform."));
#endif
        cf->addWidget(plain("The native service supports a named tunnel. Quick tunnels are not supported by the desktop runtime."));
        auto cfActions = new QHBoxLayout;
        cfActions->addWidget(portal("Cloudflare dashboard", QUrl("https://dash.cloudflare.com/")));
        cfActions->addStretch();
        cf->addLayout(cfActions);
        body->addWidget(cloudflare);
        body->addStretch();
        smallthingz::scrollContent(*scroll, content);
        outer->addWidget(scroll, 1);
        message->setTextFormat(Qt::PlainText);
        message->setWordWrap(true);
        outer->addWidget(message);
        cloudflare->show();
        replaceLegacy->hide();
        connect(choose, &QPushButton::clicked, this, [this] {
            const auto chosen = QFileDialog::getExistingDirectory(this, "Choose the Control access root", directory->text());
            if (!chosen.isEmpty()) { directory->setText(chosen); controls(); }
        });
        connect(tunnel, &QLineEdit::textChanged, this, [this] { connectionReview.invalidate(); controls(); });
        connect(directory, &QLineEdit::textChanged, this, [this] { connectionReview.invalidate(); });
        connect(key, &QLineEdit::textChanged, this, [this] { connectionReview.invalidate(); controls(); });
        connect(multi, &QCheckBox::toggled, this, [this] { connectionReview.invalidate(); });
        connect(replaceLegacy, &QCheckBox::toggled, this, [this] { connectionReview.invalidate(); controls(); });
        connect(save, &QPushButton::clicked, this, &Connection::apply);
        connect(reload, &QPushButton::clicked, this, &Connection::refresh);
        connect(&child, &QProcess::started, this, [this] {
            const auto owner = activeRequest;
            if (!owner) return;
            const auto size = pending.size();
            const auto n = child.write(pending);
            if (activeRequest != owner) return;
            clearPending();
            child.closeWriteChannel();
            if (activeRequest != owner) return;
            if (n != size) transportFailure();
            controls();
        });
        connect(&child, &QProcess::finished, this, &Connection::result);
        connect(&child, &QProcess::stateChanged, this, [this](QProcess::ProcessState state) {
            if (state == QProcess::NotRunning) drainProviderRefresh();
        });
        connect(&child, &QProcess::errorOccurred, this, [this](QProcess::ProcessError e) {
            if (!activeRequest) return;
            if (e == QProcess::FailedToStart && child.state() == QProcess::NotRunning) failure();
            else if (e == QProcess::WriteError || e == QProcess::FailedToStart) transportFailure();
        });
        deadline.setSingleShot(true);
        connect(&deadline, &QTimer::timeout, this, [this] {
            if (!activeRequest) return;
            timedOut = true;
            if (child.state() != QProcess::NotRunning) child.kill();
        });
        refresh();
    }
    ~Connection() override {
        providerRefresh.close();
#ifdef Q_OS_LINUX
        if (managedCloudflare) managedCloudflare->clearConfiguredChanged();
#endif
        // Release the lock only after the child has stopped. A terminated save
        // may have committed; the next page always reloads from disk.
        if (child.state() != QProcess::NotRunning) {
            child.kill();
            child.waitForFinished();
        }
        clearPending();
    }
};
