#include <QtWidgets>

static const QString root = QDir::homePath() + "/.config/remote-control/";
static const QString prefs = root + "integrations.json";
static const QString startup = QStandardPaths::writableLocation(QStandardPaths::ConfigLocation)
    + "/autostart/smallthingz-control.desktop";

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

static bool setStartup(bool enabled, QString cli) {
    if (!enabled) return !QFile::exists(startup) || QFile::remove(startup);
    if (!QFileInfo(cli).isExecutable() || cli.contains(QRegularExpression("[\x00-\x1f]"))) return false;
    cli.replace("\\", "\\\\\\\\").replace("%", "%%");
    for (auto c : QString("\"$`")) cli.replace(QString(c), QString("\\\\") + c);
    return save(startup, ("[Desktop Entry]\nType=Application\nName=Control\nExec=\"" + cli
                          + "\"\nTerminal=false\n").toUtf8());
}

class Control : public QWidget {
    QLabel *status = new QLabel;
    QLineEdit *search = new QLineEdit;
    QTreeWidget *history = new QTreeWidget;
    QTreeWidget *servers = new QTreeWidget;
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
        remove->setText(row && row->text(1) == "Disabled" ? "Enable" : "Uninstall");
    }
    void refresh() {
        auto service = readJson(root + "service.json").object();
        auto age = QDateTime::currentSecsSinceEpoch() - service["time"].toInteger();
        bool active = age >= 0 && age < 5;
        status->setText(active ? (service["invalid"].toBool() ? "Invalid MCP settings" : "●  Running") : "○  Offline");
        status->setStyleSheet(active ? "color:#7ae1c4" : "color:#acb6be");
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
        notice->setText("Saved. The service applies changes automatically.");
        refresh();
    }
public:
    Control() {
        setWindowTitle("Control");
        resize(820, 550);
        setStyleSheet(R"(
            QWidget {background:#11171c;color:#e3e9ed;font-size:14px}
            QLabel#title {font-size:28px;font-weight:600}
            QTabWidget::pane {border:0}
            QTabBar::tab {padding:12px 18px;color:#a6b2ba}
            QTabBar::tab:selected {color:#80e3c7;border-bottom:2px solid #80e3c7}
            QLineEdit,QTreeWidget {background:#1c252b;border:1px solid #303d46;border-radius:10px;padding:10px}
            QTreeWidget::item {padding:8px}
            QTreeWidget::item:selected {background:#31504e}
            QHeaderView::section {background:#1c252b;color:#afc0ca;padding:8px;border:none}
            QPushButton {background:#88e5ca;color:#092e26;border-radius:16px;padding:9px 16px}
            QPushButton:disabled {background:#364046;color:#a9b3bb}
            QPushButton:hover:enabled {background:#abf5dd}
            QCheckBox {spacing:10px;padding:8px}
        )");
        auto layout = new QVBoxLayout(this);
        layout->setContentsMargins(24,20,24,20);
        auto header = new QHBoxLayout;
        auto title = new QLabel("Control");
        title->setObjectName("title");
        header->addWidget(title,1);
        header->addWidget(status);
        layout->addLayout(header);
        auto tabs = new QTabWidget;
        layout->addWidget(tabs);
        auto page = [tabs](QString label) {
            auto widget = new QWidget;
            auto box = new QVBoxLayout(widget);
            box->setContentsMargins(0,16,0,0);
            box->setSpacing(12);
            tabs->addTab(widget,label);
            return box;
        };
        auto log = page("Commands");
        search->setPlaceholderText("Search recent commands");
        log->addWidget(search);
        log->addWidget(history);
        history->setHeaderLabels({"Time","Request","Command"});
        servers->setHeaderLabels({"MCP server","Status","Host"});
        for (auto tree : {history,servers}) {
            tree->setRootIsDecorated(false);
            tree->setColumnWidth(0,165);
            tree->setColumnWidth(1,125);
            tree->setSelectionMode(QAbstractItemView::SingleSelection);
        }
        auto integrations = page("Integrations");
        auto form = new QHBoxLayout;
        name->setPlaceholderText("Name");
        endpoint->setPlaceholderText("https://server.example/mcp");
        auto install = new QPushButton("Install");
        form->addWidget(name,1);
        form->addWidget(endpoint,3);
        form->addWidget(install);
        integrations->addLayout(form);
        integrations->addWidget(servers);
        integrations->addWidget(notice);
        integrations->addWidget(remove,0,Qt::AlignRight);
        auto settings = page("Settings");
        auto boot = new QCheckBox("Start the Control service at login");
        boot->setChecked(QFile::exists(startup));
        settings->addWidget(boot);
        settings->addStretch();
        connect(boot,&QCheckBox::clicked,this,[this,boot](bool enabled){
            auto cli = QStandardPaths::findExecutable("remote-control",{QCoreApplication::applicationDirPath()});
            if (cli.isEmpty()) cli = QStandardPaths::findExecutable("remote-control");
            if (enabled && cli.isEmpty()) cli = QFileDialog::getOpenFileName(this,"Select remote-control",{},"Service (remote-control)");
            if (!setStartup(enabled,cli)) {
                boot->setChecked(!enabled);
                if (!enabled || !cli.isEmpty()) QMessageBox::warning(this,"Control","Could not update login settings.");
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

int main(int argc,char **argv) {
    QApplication app(argc,argv);
    Control window;
    window.show();
    return app.exec();
}
