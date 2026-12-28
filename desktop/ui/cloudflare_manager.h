#include <functional>
#include <QPointer>
#include "review_epoch.h"
// Managed account credentials are confined to the Rust child. Only the
// canonical ephemeral browser address and redacted catalogue cross the pipe.
class CloudflareManager : public QWidget {
    friend struct ControlCloudflareTransportFixture;
    QLabel *state = new QLabel;
    QLabel *account = new QLabel;
    QLabel *zone = new QLabel;
    QPushButton *signIn = new QPushButton("Sign in");
    QPushButton *browser = new QPushButton("Open sign-in page");
    QPushButton *cancel = new QPushButton("Cancel");
    QPushButton *previous = new QPushButton("Previous");
    QPushButton *next = new QPushButton("Next");
    QPushButton *reload = new QPushButton("Reload page");
    QListWidget *tunnels = new QListWidget;
    QPushButton *inspect = new QPushButton("Review selected connection");
    QWidget *reviewPanel = new QWidget;
    QLabel *reviewOrigin = new QLabel;
    QLineEdit *accessRoot = new QLineEdit;
    QCheckBox *multi = new QCheckBox("Allow several projects within this access root");
    QCheckBox *replaceLegacy = new QCheckBox("Remove the incompatible legacy API key");
    QPushButton *adopt = new QPushButton("Use this connection");
    std::unique_ptr<QLockFile> adoptionLock;
    QString reviewReceipt, origin;
    DashboardReviewEpoch connectionReview;
    bool legacy = false, adopting = false;
    QProcess session;
    std::function<void()> configuredChanged;
    QTimer stopTimer;
    QByteArray buffer;
    QString address;
    bool catalogue = false, more = false, stopping = false, terminal = false, outstanding = false;
    bool transportFailed = false;
    int page = 1;

    static bool validAddress(const QString &url) {
        const QString prefix = "https://dash.cloudflare.com/argotunnel?aud=&callback=https%3A%2F%2Flogin.cloudflareaccess.org%2F";
        if (!url.startsWith(prefix) || !url.endsWith("%3D")) return false;
        const auto key = url.mid(prefix.size(), url.size() - prefix.size() - 3);
        if (key.size() != 43) return false;
        for (const auto c : key) {
            const auto n = c.unicode();
            if (!((n >= 'a' && n <= 'z') || (n >= 'A' && n <= 'Z')
                || (n >= '0' && n <= '9') || n == '-' || n == '_')) return false;
        }
        const auto encoded = key.toLatin1() + "=";
        const auto bytes = QByteArray::fromBase64(encoded, QByteArray::Base64UrlEncoding);
        return bytes.size() == 32 && bytes.toBase64(QByteArray::Base64UrlEncoding) == encoded;
    }
    bool available() const {
        const QFileInfo file("/usr/bin/cloudflared");
        return file.isFile() && !file.isSymLink() && file.isExecutable();
    }
    void showState(const QString &text) {
        state->setText(text);
        const bool running = session.state() != QProcess::NotRunning;
        signIn->setEnabled(!running && available());
        browser->setEnabled(running && !stopping && !address.isEmpty() && !catalogue);
        cancel->setEnabled(running && !stopping);
        previous->setEnabled(running && catalogue && !stopping && !outstanding && page > 1);
        next->setEnabled(running && catalogue && !stopping && !outstanding && more);
        reload->setEnabled(running && catalogue && !stopping && !outstanding);
        tunnels->setEnabled(running && catalogue && !stopping && !outstanding);
        auto selected = tunnels->currentItem();
        inspect->setEnabled(running && catalogue && !stopping && !outstanding && selected
            && selected->data(Qt::UserRole+1).toBool());
        adopt->setEnabled(running && catalogue && !stopping && !outstanding && !reviewReceipt.isEmpty()
            && !accessRoot->text().isEmpty() && (!legacy || replaceLegacy->isChecked()));
        // Once the final local save has been explicitly requested, it may be
        // committing. Do not offer a falsely guaranteed cancellation.
        cancel->setEnabled(running && !stopping && !adopting);
    }
    void failTransport() {
        if (terminal || transportFailed) return;
        transportFailed = true;
        // A queued/partially written adoption may have reached the child.
        // Never replay it or release its lock until the actual child retires.
        fail(adopting
            ? "The connection save could not be confirmed. Reload before making another change."
            : "Could not communicate with the managed account helper.");
    }
    bool send(const QJsonObject &message) {
        if (terminal || transportFailed) return false;
        const QByteArray bytes = QJsonDocument(message).toJson(QJsonDocument::Compact) + "\n";
        if (session.write(bytes) != bytes.size()) {
            failTransport();
            return false;
        }
        // QProcess may report a write failure synchronously via its signal.
        return !terminal && !transportFailed;
    }
    void wipeAddress() {
        address.fill(QChar(0));
        address.clear();
    }
    void clearReview() {
        connectionReview.invalidate();
        reviewReceipt.clear();
        origin.clear();
        reviewPanel->hide();
        legacy = false;
        replaceLegacy->setChecked(false);
    }
    void clearCatalogue() {
        clearReview();
        catalogue = false;
        more = false;
        outstanding = false;
        account->clear();
        zone->clear();
        tunnels->clear();
        page = 1;
    }
    void begin() {
        if (!available() || session.state() != QProcess::NotRunning) return;
        terminal = stopping = adopting = transportFailed = false;
        adoptionLock.reset();
        wipeAddress();
        clearCatalogue();
        buffer.fill('\0');
        buffer.clear();
        session.setStandardErrorFile(QProcess::nullDevice());
        session.start(QCoreApplication::applicationFilePath(), {"dashboard-cloudflare"});
        showState("Starting private managed sign-in…");
    }
    void closeSession() {
        if (session.state() == QProcess::NotRunning || stopping) return;
        stopping = true;
        wipeAddress();
        clearCatalogue();
        const bool sent = send({{"action","cancel"}});
        session.closeWriteChannel();
        if (!stopTimer.isActive()) stopTimer.start(6000);
        if (sent && !terminal) showState("Closing the managed account session…");
    }
    void fail(const QString &reason) {
        if (transportFailed && terminal) return;
        terminal = true;
        wipeAddress();
        clearCatalogue();
        if (session.state() != QProcess::NotRunning && !stopping) {
            stopping = true;
            session.closeWriteChannel();
            stopTimer.start(6000);
        }
        showState(reason);
    }
    void requestPage(int requested) {
        if (!catalogue || outstanding || stopping || session.state() == QProcess::NotRunning) return;
        clearReview();
        outstanding = true;
        tunnels->clear();
        if (send({{"action","page"},{"page",requested}}))
            showState("Loading account tunnel page…");
    }
    void inspectSelected() {
        auto item = tunnels->currentItem();
        if (!inspect->isEnabled() || !item) return;
        clearReview();
        outstanding = true;
        if (send({{"action","inspect"},{"id",item->data(Qt::UserRole).toString()}}))
            showState("Checking the selected tunnel route and DNS. No remote changes…");
    }
    void useConnection() {
        const auto selected = tunnels->currentItem();
        if (!adopt->isEnabled() || !selected) return;
        const auto reviewedReceipt = reviewReceipt, reviewedOrigin = origin, reviewedRoot = accessRoot->text();
        const auto reviewedId = selected->data(Qt::UserRole).toString();
        const bool reviewedMulti = multi->isChecked(), reviewedReplace = legacy && replaceLegacy->isChecked();
        const auto review = connectionReview.capture();
        QPointer<CloudflareManager> owner(this);
        if (QMessageBox::question(this,"Use Cloudflare connection",
            "Use " + reviewedOrigin + " with access to the chosen project directory? "
            "Control will retain its own local tunnel credentials and will not change Cloudflare resources or start the service.",
            QMessageBox::Yes | QMessageBox::Cancel,QMessageBox::Cancel) != QMessageBox::Yes || !owner) return;
        const auto current = tunnels->currentItem();
        if (!connectionReview.admits(review, adopt->isEnabled() && catalogue && !stopping && !terminal
                && !outstanding && !adopting && session.state() == QProcess::Running
                && current && current->data(Qt::UserRole).toString() == reviewedId
                && current->data(Qt::UserRole+1).toBool()
                && reviewReceipt == reviewedReceipt && origin == reviewedOrigin
                && accessRoot->text() == reviewedRoot && multi->isChecked() == reviewedMulti
                && (legacy && replaceLegacy->isChecked()) == reviewedReplace)) {
            showState("Connection changed. Review again."); return;
        }
        for (const auto &path : {QDir::homePath(), QDir::homePath() + "/.config", QDir(root).absolutePath()}) {
            const QFileInfo info(path);
            if (info.isSymLink() || (info.exists() && !info.isDir())) {
                showState("Configuration directory is not a regular directory."); return;
            }
        }
        if (!QDir().mkpath(root)) { showState("Could not create the local configuration directory."); return; }
        auto lock = std::make_unique<QLockFile>(root + "control.config.json.lock");
        if (!lock->tryLock(100)) { showState("Settings are busy. Review again."); return; }
        adoptionLock = std::move(lock);
        outstanding = adopting = true;
        if (!send({{"action","adopt"},{"receipt",reviewedReceipt},{"work_dir",reviewedRoot},
            {"multi_project",reviewedMulti},{"replace_legacy",reviewedReplace}})) return;
        clearReview();
        showState("Rechecking the selected connection and saving local configuration…");
    }
    void event(const QJsonObject &row) {
        if (transportFailed) return;
        const auto kind = row["event"].toString();
        if (stopping && kind != "cancelled" && kind != "error") return;
        if (kind == "waiting" && !catalogue && address.isEmpty()) {
            showState("Waiting for the provider sign-in address…");
        } else if (kind == "browser" && !catalogue && address.isEmpty()) {
            const auto url = row["url"].toString();
            if (!validAddress(url)) return fail("The provider returned an unsupported sign-in address.");
            address = url;
            showState("Continue in your browser, then return here. No account password is entered in Control.");
        } else if (kind == "catalogue") {
            const auto entries = row["tunnels"].toArray();
            const int received = row["page"].toInt(0);
            if (!row["account"].isString() || !row["zone"].isString() || !row["tunnels"].isArray()
                || !row["next"].isBool() || received < 1 || received > 100 || entries.size() > 50)
                return fail("The provider returned an invalid account catalogue.");
            wipeAddress();
            clearReview();
            tunnels->clear();
            for (const auto &item : entries) {
                const auto entry = item.toObject();
                if (!entry["name"].isString() || !entry["id"].isString() || !entry["remote"].isBool())
                    return fail("The provider returned an invalid tunnel.");
                auto list = new QListWidgetItem(entry["name"].toString()
                    + (entry["remote"].toBool() ? " — managed" : " — locally configured"), tunnels);
                list->setData(Qt::UserRole, entry["id"].toString());
                list->setData(Qt::UserRole+1, entry["remote"].toBool());
                list->setToolTip(entry["id"].toString());
            }
            account->setText("Account: " + row["account"].toString());
            zone->setText("Zone: " + row["zone"].toString());
            page = received;
            more = row["next"].toBool();
            catalogue = true;
            outstanding = false;
            showState(QString("Signed in — tunnel page %1. No connection has been changed.").arg(page));
        } else if (kind == "review" && catalogue && outstanding && !adopting) {
            const auto selected = tunnels->currentItem();
            const auto id = row["id"].toString();
            const auto url = QUrl(row["origin"].toString(), QUrl::StrictMode);
            if (!selected || selected->data(Qt::UserRole).toString() != id
                || !selected->data(Qt::UserRole+1).toBool()
                || url.scheme() != "https" || url.host().isEmpty() || url.port(-1) != -1 || !url.path().isEmpty()
                || !url.userInfo().isEmpty() || url.hasQuery() || url.hasFragment()
                || row["receipt"].toString().size() != 32 || !row["work_dir"].isString()
                || !row["multi_project"].isBool() || !row["legacy_api_key"].isBool()
                || row["port"].toInt() < 1 || row["port"].toInt() > 65535)
                return fail("Received an invalid connection review.");
            reviewReceipt = row["receipt"].toString();
            origin = row["origin"].toString();
            reviewOrigin->setText(origin + QString(" — loopback port %1").arg(row["port"].toInt()));
            accessRoot->setText(row["work_dir"].toString());
            multi->setChecked(row["multi_project"].toBool());
            legacy = row["legacy_api_key"].toBool();
            replaceLegacy->setVisible(legacy);
            replaceLegacy->setChecked(false);
            reviewPanel->show();
            outstanding = false;
            showState("The selected route and DNS match. Review the access root before saving.");
        } else if (kind == "rejected") {
            adopting = false;
            adoptionLock.reset();
            outstanding = false;
            clearReview();
            showState("Connection not changed. The review was rejected, stale, or incompatible; select and review again.");
        } else if (kind == "adopted" && adopting) {
            adoptionLock.reset();
            adopting = false;
            terminal = true;
            wipeAddress();
            clearCatalogue();
            showState("Named connection saved locally. Start or restart the service explicitly.");
            if (configuredChanged) configuredChanged();
        } else if (kind == "cancelled") {
            terminal = true;
            wipeAddress();
            clearCatalogue();
            showState("Signed out of the managed account session.");
        } else if (kind == "error") {
            const auto reason = row["reason"].toString();
            adoptionLock.reset();
            adopting = false;
            fail(reason == "catalogue_failed" ? "Cloudflare did not authorize or return the account catalogue."
                : reason == "token_failed" ? "Cloudflare did not return credentials for the reviewed tunnel."
                : reason == "save_uncertain" ? "Local connection save could not be confirmed. Reload before making another change."
                : "Managed sign-in failed. Check the qualified cloudflared version and provider access.");
        } else {
            fail("Unexpected managed account response.");
        }
    }
    void readEvents() {
        if (transportFailed) {
            session.readAllStandardOutput();
            buffer.clear();
            return;
        }
        buffer += session.readAllStandardOutput();
        if (buffer.size() > 256 * 1024) return fail("Managed account output exceeded the supported size.");
        for (;;) {
            const auto end = buffer.indexOf('\n');
            if (end < 0) break;
            const auto line = buffer.left(end);
            buffer.remove(0, end + 1);
            QJsonParseError error;
            const auto doc = QJsonDocument::fromJson(line, &error);
            if (!doc.isObject() || error.error != QJsonParseError::NoError) {
                fail("Invalid managed account response."); return;
            }
            event(doc.object());
        }
    }
public:
    explicit CloudflareManager(std::function<void()> changed, QWidget *parent = nullptr)
        : QWidget(parent), configuredChanged(std::move(changed)) {
        auto box = new QVBoxLayout(this);
        box->setContentsMargins(0,0,0,0);
        for (auto label : {state,account,zone}) {
            label->setTextFormat(Qt::PlainText);
            label->setWordWrap(true);
            box->addWidget(label);
        }
        auto actions = new QHBoxLayout;
        for (auto button : {signIn,browser,cancel}) actions->addWidget(button);
        actions->addStretch();
        box->addLayout(actions);
        smallthingz::useSlimBars(*tunnels, QStringLiteral("controlTunnelsScroll"));
        tunnels->setSelectionMode(QAbstractItemView::SingleSelection);
        tunnels->setMinimumHeight(100);
        box->addWidget(tunnels);
        auto pages = new QHBoxLayout;
        for (auto button : {previous,next,reload}) pages->addWidget(button);
        pages->addStretch();
        box->addLayout(pages);
        box->addWidget(inspect);
        auto form = new QFormLayout(reviewPanel);
        reviewOrigin->setWordWrap(true);
        reviewOrigin->setTextFormat(Qt::PlainText);
        form->addRow("Reviewed address",reviewOrigin);
        auto folder = new QHBoxLayout;
        accessRoot->setReadOnly(true);
        folder->addWidget(accessRoot,1);
        auto choose = new QPushButton("Choose…");
        folder->addWidget(choose);
        form->addRow("Access root",folder);
        form->addRow(multi);
        form->addRow(replaceLegacy);
        form->addRow(adopt);
        box->addWidget(reviewPanel);
        reviewPanel->hide();
        connect(choose,&QPushButton::clicked,this,[this] {
            const auto directory=QFileDialog::getExistingDirectory(this,"Choose the Control access root",accessRoot->text());
            if (!directory.isEmpty()) {accessRoot->setText(directory);showState(state->text());}
        });
        connect(accessRoot,&QLineEdit::textChanged,this,[this]{connectionReview.invalidate();});
        connect(multi,&QCheckBox::toggled,this,[this]{connectionReview.invalidate();});
        connect(replaceLegacy,&QCheckBox::toggled,this,[this]{connectionReview.invalidate();showState(state->text());});
        connect(tunnels,&QListWidget::currentItemChanged,this,[this]{
            if (!outstanding) clearReview();
            showState(state->text());
        });
        connect(inspect,&QPushButton::clicked,this,&CloudflareManager::inspectSelected);
        connect(adopt,&QPushButton::clicked,this,&CloudflareManager::useConnection);
        connect(signIn,&QPushButton::clicked,this,&CloudflareManager::begin);
        connect(browser,&QPushButton::clicked,this,[this] {
            if (browser->isEnabled() && validAddress(address)
                && !QDesktopServices::openUrl(QUrl::fromEncoded(address.toLatin1(), QUrl::StrictMode)))
                showState("Could not open the sign-in page; you can retry the same current attempt.");
        });
        connect(cancel,&QPushButton::clicked,this,&CloudflareManager::closeSession);
        connect(previous,&QPushButton::clicked,this,[this] { requestPage(page-1); });
        connect(next,&QPushButton::clicked,this,[this] { requestPage(page+1); });
        connect(reload,&QPushButton::clicked,this,[this] { requestPage(page); });
        connect(&session,&QProcess::readyReadStandardOutput,this,&CloudflareManager::readEvents);
        connect(&session,&QProcess::finished,this,[this](int code,QProcess::ExitStatus exit) {
            readEvents();
            stopTimer.stop();
            adoptionLock.reset();
            adopting = false;
            wipeAddress();
            clearCatalogue();
            buffer.fill('\0');
            buffer.clear();
            if (!terminal) showState(stopping ? "Managed session closed; sign in again to manage connections."
                : (code || exit != QProcess::NormalExit) ? "Managed sign-in failed or expired."
                : "Managed account session ended.");
            else showState(state->text());
            stopping = false;
        });
        connect(&session,&QProcess::errorOccurred,this,[this](QProcess::ProcessError error) {
            if (error == QProcess::FailedToStart) fail("The managed account helper is not available.");
            else if (error == QProcess::WriteError) failTransport();
        });
        stopTimer.setSingleShot(true);
        connect(&stopTimer,&QTimer::timeout,this,[this] { session.kill(); });
        showState(available() ? "Not signed in to Cloudflare."
            : "Managed sign-in requires the qualified cloudflared 2026.10.7 package. It is not installed.");
    }
    void clearConfiguredChanged() { configuredChanged = {}; }
    ~CloudflareManager() override {
        clearConfiguredChanged();
        if (session.state() != QProcess::NotRunning) {
            if (!adopting) closeSession();
            else session.closeWriteChannel();
            if (!session.waitForFinished(6000)) { session.kill(); session.waitForFinished(); }
        }
        wipeAddress();
        buffer.fill('\0');
    }
};
