// Managed account credentials are confined to the Rust child. Only the
// canonical ephemeral browser address and redacted catalogue cross the pipe.
class CloudflareManager : public QWidget {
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
    QProcess session;
    QTimer stopTimer;
    QByteArray buffer;
    QString address;
    bool catalogue = false, more = false, stopping = false, terminal = false, outstanding = false;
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
    }
    void send(const QJsonObject &message) {
        const QByteArray bytes = QJsonDocument(message).toJson(QJsonDocument::Compact) + "\n";
        if (session.write(bytes) != bytes.size()) {
            fail("Could not communicate with the managed account helper.");
        }
    }
    void wipeAddress() {
        address.fill(QChar(0));
        address.clear();
    }
    void clearCatalogue() {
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
        terminal = stopping = false;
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
        send({{"action","cancel"}});
        session.closeWriteChannel();
        stopTimer.start(6000);
        showState("Closing the managed account session…");
    }
    void fail(const QString &reason) {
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
        outstanding = true;
        tunnels->clear();
        send({{"action","page"},{"page",requested}});
        showState("Loading account tunnel page…");
    }
    void event(const QJsonObject &row) {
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
            tunnels->clear();
            for (const auto &item : entries) {
                const auto entry = item.toObject();
                if (!entry["name"].isString() || !entry["id"].isString() || !entry["remote"].isBool())
                    return fail("The provider returned an invalid tunnel.");
                auto list = new QListWidgetItem(entry["name"].toString()
                    + (entry["remote"].toBool() ? " — managed" : " — locally configured"), tunnels);
                list->setData(Qt::UserRole, entry["id"].toString());
                list->setToolTip(entry["id"].toString());
            }
            account->setText("Account: " + row["account"].toString());
            zone->setText("Zone: " + row["zone"].toString());
            page = received;
            more = row["next"].toBool();
            catalogue = true;
            outstanding = false;
            showState(QString("Signed in — tunnel page %1. No connection has been changed.").arg(page));
        } else if (kind == "cancelled") {
            terminal = true;
            wipeAddress();
            clearCatalogue();
            showState("Signed out of the managed account session.");
        } else if (kind == "error") {
            fail(row["reason"].toString() == "catalogue_failed"
                ? "Cloudflare did not authorize or return the requested account catalogue."
                : "Managed sign-in failed. Check the qualified cloudflared version and provider access.");
        } else {
            fail("Unexpected managed account response.");
        }
    }
    void readEvents() {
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
    explicit CloudflareManager(QWidget *parent = nullptr) : QWidget(parent) {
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
        tunnels->setSelectionMode(QAbstractItemView::SingleSelection);
        tunnels->setMinimumHeight(100);
        box->addWidget(tunnels);
        auto pages = new QHBoxLayout;
        for (auto button : {previous,next,reload}) pages->addWidget(button);
        pages->addStretch();
        box->addLayout(pages);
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
        });
        stopTimer.setSingleShot(true);
        connect(&stopTimer,&QTimer::timeout,this,[this] { session.kill(); });
        showState(available() ? "Not signed in to Cloudflare."
            : "Managed sign-in requires the qualified cloudflared 2026.10.7 package. It is not installed.");
    }
    ~CloudflareManager() override {
        if (session.state() != QProcess::NotRunning) {
            closeSession();
            if (!session.waitForFinished(6000)) { session.kill(); session.waitForFinished(); }
        }
        wipeAddress();
        buffer.fill('\0');
    }
};
