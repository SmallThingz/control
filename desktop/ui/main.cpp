#include <QtWidgets>

static const QString root = QDir::homePath() + "/.config/control/";
static const QString prefs = root + "integrations.json";
static bool service(const QString &action) {
    return QProcess::execute("systemctl", {"--user", action, "control.service", "--quiet"}) == 0;
}

static QJsonDocument readJson(const QString &path) {
    QFile file(path);
    return file.open(QFile::ReadOnly) ? QJsonDocument::fromJson(file.readAll()) : QJsonDocument();
}

static bool save(const QString &path, const QByteArray &bytes) {
    QSaveFile file(path);
    return QDir().mkpath(QFileInfo(path).absolutePath()) && file.open(QFile::WriteOnly)
        && file.setPermissions(QFileDevice::ReadOwner | QFileDevice::WriteOwner)
        && file.write(bytes) == bytes.size() && file.commit();
}

class Table : public QTreeWidget {
    QString empty;
public:
    explicit Table(QString message) : empty(std::move(message)) {
        setRootIsDecorated(false);
        setAlternatingRowColors(true);
        setUniformRowHeights(true);
        setSelectionMode(SingleSelection);
        setTextElideMode(Qt::ElideMiddle);
        setHorizontalScrollMode(ScrollPerPixel);
        header()->setHighlightSections(false);
        header()->setMinimumSectionSize(fontMetrics().horizontalAdvance("Status") + 24);
    }
protected:
    void paintEvent(QPaintEvent *event) override {
        QTreeWidget::paintEvent(event);
        if (!topLevelItemCount() || topLevelItem(0)->isHidden()) {
            for (int i = 0; i < topLevelItemCount(); ++i)
                if (!topLevelItem(i)->isHidden()) return;
            QPainter painter(viewport());
            painter.setPen(palette().color(QPalette::PlaceholderText));
            painter.drawText(viewport()->rect(), Qt::AlignCenter,
                             topLevelItemCount() ? "No matching commands" : empty);
        }
    }
};

class Control : public QWidget {
    QLabel *status = new QLabel;
    QLineEdit *search = new QLineEdit;
    QTreeWidget *history = new Table("No recent commands");
    QTreeWidget *servers = new Table("No MCP servers configured");
    QPushButton *remove = new QPushButton("Uninstall");
    QLineEdit *name = new QLineEdit;
    QLineEdit *endpoint = new QLineEdit;
    QLabel *notice = new QLabel;
    QJsonArray commands;
    QJsonObject lastServers;
    QJsonDocument previous;
    QTimer timer;

    void filter() {
        for (int i = 0; i < history->topLevelItemCount(); ++i) {
            auto item = history->topLevelItem(i);
            item->setHidden(!item->text(2).contains(search->text(), Qt::CaseInsensitive));
        }
    }
    void selection() {
        auto row = servers->currentItem();
        remove->setEnabled(row && !row->data(0, Qt::UserRole).toBool());
        const bool configured = row && lastServers[row->text(0)].toObject()["configured"].toBool();
        remove->setText(configured ? (row->text(1) == "Disabled" ? "Enable" : "Disable") : "Uninstall");
    }
    void refresh() {
        auto service = readJson(root + "service.json").object();
        auto age = QDateTime::currentSecsSinceEpoch() - service["time"].toInteger();
        bool active = age >= 0 && age < 5;
        status->setText(active ? (service["invalid"].toBool() ? "Invalid MCP settings" : "Service running") : "Service offline");
        auto rows = readJson(root + "commands.json").array();
        if (rows != commands) {
            commands = rows;
            history->clear();
            for (auto v : rows) {
                auto o = v.toObject();
                auto time = QDateTime::fromSecsSinceEpoch(o["time"].toInteger()).toString("dd MMM  HH:mm:ss");
                auto text = o["command"].toString();
                auto item = new QTreeWidgetItem(history, {time, o["failed"].toBool() ? "Failed" : "Sent", text.simplified()});
                item->setToolTip(2, text.toHtmlEscaped());
                item->setFont(2, QFontDatabase::systemFont(QFontDatabase::FixedFont));
            }
            filter();
        }
        auto settings = readJson(prefs);
        auto current = service["servers"].toObject();
        auto installed = settings.object()["installed"].toObject();
        for (auto key : installed.keys()) if (!current.contains(key)) current[key] = QJsonObject{};
        if (!active) for (auto key : current.keys()) {
            auto info = current[key].toObject();
            if (info["state"] != "Disabled") info["state"] = "Offline";
            current[key] = info;
        }
        if (current == lastServers && settings == previous) return;
        lastServers = current;
        previous = settings;
        QString selected = servers->currentItem() ? servers->currentItem()->text(0) : QString();
        servers->clear();
        for (auto key : current.keys()) {
            auto info = current[key].toObject();
            auto row = new QTreeWidgetItem(servers, {key, info["state"].toString("Connecting"),
                info["configured"].toBool() ? "Service configuration" : QUrl(installed[key].toString()).host()});
            row->setData(0, Qt::UserRole, info["locked"].toBool());
            if (key == selected) servers->setCurrentItem(row);
        }
        selection();
    }
    void change(bool adding) {
        QLockFile lock(prefs + ".lock");
        if (!QDir().mkpath(root) || !lock.tryLock(100)) return notice->setText("Settings are busy. Try again.");
        auto doc = readJson(prefs);
        if (doc != previous || (QFile::exists(prefs) && !doc.isObject()))
            return notice->setText("Check integrations.json before editing.");
        auto data = doc.object();
        auto installed = data["installed"].toObject();
        auto disabled = data["disabled"].toArray();
        if (adding) {
            auto id = name->text().trimmed();
            QUrl url(endpoint->text().trimmed(), QUrl::StrictMode);
            bool local = QStringList{"127.0.0.1","localhost","::1"}.contains(url.host());
            if (!QRegularExpression("^[a-zA-Z0-9_-]{1,64}$").match(id).hasMatch() || id == "rd" || lastServers.contains(id))
                return notice->setText("Use a unique name with letters, digits, hyphens or underscores.");
            if (!url.isValid() || url.host().isEmpty() || !url.userInfo().isEmpty() || url.hasFragment()
                || !(url.scheme() == "https" || (local && url.scheme() == "http")))
                return notice->setText("Use HTTPS or local HTTP without embedded credentials or fragments.");
            installed[id] = url.toString(QUrl::FullyEncoded);
        } else {
            auto row = servers->currentItem();
            if (!row) return;
            auto key = row->text(0);
            if (lastServers[key].toObject()["configured"].toBool()) {
                if (disabled.contains(key)) disabled.removeAt(disabled.toVariantList().indexOf(key));
                else disabled.append(key);
            } else installed.remove(key);
        }
        data["installed"] = installed;
        data["disabled"] = disabled;
        if (!save(prefs, QJsonDocument(data).toJson())) return notice->setText("Could not save MCP settings.");
        if (adding) { name->clear(); endpoint->clear(); }
        notice->clear();
        refresh();
    }
public:
    Control() {
        setWindowTitle("Control");
        resize(800, 490);
        auto layout = new QVBoxLayout(this);
        auto tabs = new QTabWidget;
        tabs->setDocumentMode(true);
        tabs->setCornerWidget(status);
        layout->addWidget(tabs);
        auto page = [tabs](QString label, QString icon) {
            auto widget = new QWidget;
            auto box = new QVBoxLayout(widget);
            box->setContentsMargins(0, box->contentsMargins().top(), 0, 0);
            tabs->addTab(widget, QIcon::fromTheme(icon), label);
            return box;
        };
        auto log = page("Commands", "utilities-terminal");
        search->setPlaceholderText("Search recent commands");
        search->setClearButtonEnabled(true);
        search->addAction(QIcon::fromTheme("edit-find"), QLineEdit::LeadingPosition);
        auto find = new QShortcut(QKeySequence::Find, this);
        connect(find, &QShortcut::activated, this, [this, tabs] {
            tabs->setCurrentIndex(0);
            search->setFocus();
            search->selectAll();
        });
        log->addWidget(search);
        log->addWidget(history);
        history->setHeaderLabels({"Time","Request","Command"});
        servers->setHeaderLabels({"MCP server","Status","Host"});
        for (auto tree : {history,servers}) {
            tree->setColumnWidth(0, fontMetrics().horizontalAdvance("00 MMM  00:00:00") + 32);
            tree->setColumnWidth(1, fontMetrics().horizontalAdvance("Connecting") + 32);
        }
        auto integrations = page("Integrations", "network-server");
        auto form = new QHBoxLayout;
        name->setPlaceholderText("Name");
        endpoint->setPlaceholderText("https://server.example/mcp");
        auto install = new QPushButton("Install");
        form->addWidget(name,1);
        form->addWidget(endpoint,3);
        form->addWidget(install);
        integrations->addLayout(form);
        integrations->addWidget(servers);
        auto actions = new QHBoxLayout;
        notice->setWordWrap(true);
        actions->addWidget(notice, 1);
        actions->addWidget(remove);
        integrations->addLayout(actions);
        connect(endpoint, &QLineEdit::returnPressed, install, &QPushButton::click);
        auto settings = page("Settings", "preferences-system");
        auto boot = new QCheckBox("Start at login");
        boot->setChecked(service("is-enabled"));
        auto options = new QFormLayout;
        options->setFormAlignment(Qt::AlignTop | Qt::AlignHCenter);
        options->setFieldGrowthPolicy(QFormLayout::FieldsStayAtSizeHint);
        options->addRow("Service", boot);
        auto folders = new QHBoxLayout;
        auto folder = [this, folders](QString label, QString path) {
            auto button = new QPushButton(QIcon::fromTheme("folder-open"), label);
            folders->addWidget(button);
            connect(button, &QPushButton::clicked, this, [this, path] {
                if (!QDesktopServices::openUrl(QUrl::fromLocalFile(path)))
                    QMessageBox::warning(this, "Control", "Could not open " + path);
            });
        };
        folder("Configuration", root);
        folder("Logs", root + "logs");
        options->addRow("Folders", folders);
        settings->addLayout(options);
        settings->addStretch();
        connect(boot,&QCheckBox::clicked,this,[this,boot](bool enabled){
            if (!service(enabled ? "enable" : "disable")) {
                boot->setChecked(!enabled);
                QMessageBox::warning(this,"Control","Could not update login settings.");
            }
        });
        connect(search,&QLineEdit::textChanged,this,&Control::filter);
        connect(servers,&QTreeWidget::itemSelectionChanged,this,&Control::selection);
        connect(install,&QPushButton::clicked,this,[this]{change(true);});
        connect(remove,&QPushButton::clicked,this,[this]{change(false);});
        connect(&timer,&QTimer::timeout,this,&Control::refresh);
        selection();
        refresh();
        timer.start(1000);
    }
};

extern "C" Q_DECL_EXPORT int control_dashboard_v1() noexcept try {
    int argc = 1;
    char executable[] = "control";
    char *argv[] = {executable, nullptr};
    QApplication app(argc,argv);
    app.setApplicationName("Control");
    app.setDesktopFileName("smallthingz.control");
    app.setWindowIcon(QIcon::fromTheme("smallthingz.control",
        QIcon("/usr/share/icons/hicolor/scalable/apps/smallthingz.control.svg")));
    Control window;
    window.show();
    return app.exec();
} catch (...) {
    return 1;
}
