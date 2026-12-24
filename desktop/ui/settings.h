// Included after the shared dashboard widgets and private-file helpers.
class Settings : public QWidget {
    const QString config = root + "control.config.json";
    QSettings choices{root + "dashboard.ini", QSettings::IniFormat};
    QStackedWidget *pages = new QStackedWidget;
    QListWidget *navigation = new QListWidget;
    QCheckBox *enabled = new QCheckBox("Allow browser control");
    QSpinBox *port = new QSpinBox;
    QComboBox *browser = new QComboBox;
    QPushButton *apply = new QPushButton("Save");
    QLabel *message = new QLabel;
    QByteArray revision;

    Table *scripts = new Table("No synced userscripts");
    Table *apps = new Table("No tracked Android apps");
    QComboBox *repository = new QComboBox;
    QLineEdit *path = new QLineEdit;
    QPushButton *pull = new QPushButton(QIcon::fromTheme("go-down"), "Pull");
    QLabel *result = new QLabel;
    QProcess git;
    QTimer timeout;

    QVBoxLayout *page(const QString &name, const QString &icon) {
        auto item = new QListWidgetItem(QIcon::fromTheme(icon), name, navigation);
        item->setSizeHint(QSize(navigation->fontMetrics().horizontalAdvance(name) + 44,
                                navigation->fontMetrics().height() + 16));
        auto widget = new QWidget;
        auto layout = new QVBoxLayout(widget);
        layout->setContentsMargins(0, 0, 0, 0);
        pages->addWidget(widget);
        return layout;
    }
    static QLabel *note(const QString &text) {
        auto label = new QLabel(text);
        label->setTextFormat(Qt::PlainText);
        label->setWordWrap(true);
        return label;
    }
    QPushButton *action(QHBoxLayout *row, const QString &title, const QString &icon, std::function<void()> run) {
        auto button = new QPushButton(QIcon::fromTheme(icon), title);
        row->addWidget(button);
        connect(button, &QPushButton::clicked, this, std::move(run));
        return button;
    }
    void openFolder(const QString &directory) {
        if (!QDir(directory).exists() || !QDesktopServices::openUrl(QUrl::fromLocalFile(directory)))
            QMessageBox::warning(this, "Control", "Could not open the selected folder.");
    }
    void openManager(bool editor) {
        // The embedded Control manifest key gives the extension a stable ID in all profiles.
        const QString url = "chrome-extension://ocoikbhocbicilcdnkkggdjbfkobancp/manager.html";
        if (browser->currentData().toString().isEmpty() ||
            !QProcess::startDetached(browser->currentData().toString(), {editor ? url + "?view=scripts" : url}))
            QMessageBox::warning(this, "Control", "Choose a browser with Control installed in Browser settings.");
    }
    void general() {
        auto layout = page("General", "preferences-system");
        auto boot = new QCheckBox("Start at login");
        boot->setChecked(service("is-enabled"));
        auto form = new QFormLayout;
        form->addRow("Service", boot);
        auto folders = new QHBoxLayout;
        action(folders, "Configuration", "folder-open", [this] { openFolder(root); });
        action(folders, "Logs", "folder-open", [this] { openFolder(root + "logs"); });
        folders->addStretch();
        form->addRow("Folders", folders);
        layout->addLayout(form);
        layout->addStretch();
        connect(boot, &QCheckBox::clicked, this, [this,boot](bool checked) {
            if (!service(checked ? "enable" : "disable")) {
                boot->setChecked(!checked);
                QMessageBox::warning(this, "Control", "Could not update login settings.");
            }
        });
    }
    void readBrowser() {
        QFile file(config);
        auto bytes = file.open(QFile::ReadOnly) ? file.readAll() : QByteArray{};
        auto doc = QJsonDocument::fromJson(bytes);
        auto value = doc.object().value("browser");
        auto settings = value.toObject();
        const bool valid = doc.isObject() && !QFileInfo(file).isSymLink()
            && (value.isUndefined() || value.isObject())
            && (!settings.contains("enabled") || settings["enabled"].isBool())
            && (!settings.contains("port") || (settings["port"].toInt(-1) >= 0 && settings["port"].toInt(-1) <= 65535));
        revision = valid ? QCryptographicHash::hash(bytes, QCryptographicHash::Sha256) : QByteArray{};
        enabled->setChecked(settings["enabled"].toBool());
        port->setValue(settings["port"].toInt(3001));
        for (QWidget *widget : QList<QWidget*>{enabled, port, apply}) widget->setEnabled(valid);
        message->setText(valid ? "" : "Check control.config.json and reload.");
    }
    void saveBrowser() {
        QLockFile lock(config + ".lock");
        if (!lock.tryLock(100)) return message->setText("Settings are busy. Try again.");
        QFile file(config);
        if (!file.open(QFile::ReadOnly) || QFileInfo(file).isSymLink())
            return message->setText("Cannot open the configuration.");
        const auto bytes = file.readAll();
        if (revision.isEmpty() || QCryptographicHash::hash(bytes, QCryptographicHash::Sha256) != revision)
            return message->setText("Configuration changed. Reload before saving.");
        auto data = QJsonDocument::fromJson(bytes).object();
        if (enabled->isChecked()) {
            if (data.value("apiKey").toString().trimmed().isEmpty() && !data.value("cloudflare").isObject()
                && !data.value("openaiTunnel").isObject()) return message->setText("Configure MCP authentication first.");
            if (port->value() < 1) return message->setText("Choose a port from 1 to 65535.");
            if (port->value() == data.value("port").toInt(3000))
                return message->setText("Choose a different port from the MCP service.");
        }
        auto settings = data["browser"].toObject();
        settings["enabled"] = enabled->isChecked();
        settings["port"] = port->value();
        data["browser"] = settings;
        if (!save(config, QJsonDocument(data).toJson()))
            return message->setText("Could not save browser settings.");
        readBrowser();
        message->setText("Saved. Restart the service to apply.");
    }
    void browserPage() {
        auto layout = page("Browser", "internet-web-browser");
        auto form = new QFormLayout;
        form->setFieldGrowthPolicy(QFormLayout::FieldsStayAtSizeHint);
        for (auto app : {"brave","brave-browser","chromium","google-chrome","google-chrome-stable","microsoft-edge","vivaldi"}) {
            auto executable = QStandardPaths::findExecutable(app);
            if (!executable.isEmpty()) browser->addItem(app, executable);
        }
        if (!browser->count()) {
            browser->addItem("No Chromium browser found");
            browser->setEnabled(false);
        }
        int selected = browser->findData(choices.value("browser"));
        if (selected >= 0) browser->setCurrentIndex(selected);
        connect(browser, &QComboBox::activated, this, [this] { choices.setValue("browser", browser->currentData()); });
        form->addRow("Open Control in", browser);
        form->addRow("Service", enabled);
        port->setRange(0, 65535);
        port->setSpecialValueText("Choose a port");
        port->setKeyboardTracking(false);
        form->addRow("Loopback port", port);
        layout->addLayout(form);
        layout->addWidget(note("Use the same port in the extension’s Connection tab. Changes apply on the next service start."));
        layout->addStretch();
        auto actions = new QHBoxLayout;
        message->setWordWrap(true);
        actions->addWidget(message, 1);
        action(actions, "Reload", "view-refresh", [this] { readBrowser(); });
        actions->addWidget(apply);
        connect(apply, &QPushButton::clicked, this, &Settings::saveBrowser);
        layout->addLayout(actions);
        readBrowser();
    }

    QString checkout(int index) const {
        const QString name = index ? "control-data" : "control-scripts";
        return choices.value(name, QDir::homePath() + "/.local/share/control/" + name).toString();
    }
    static bool isCheckout(const QString &directory) {
        return QDir::isAbsolutePath(directory) && QDir(directory).exists() && QFileInfo::exists(directory + "/.git");
    }
    void inventory(bool android) {
        auto table = android ? apps : scripts;
        const QString directory = checkout(0);
        const QString filename = android ? "apps.json" : "userscripts.json";
        const QString key = android ? "android" : "scripts";
        table->clear();
        QFile file(directory + "/" + filename);
        if (!isCheckout(directory)) return table->setEmptyText("Choose a scripts checkout in Sync");
        if (QFileInfo(file).isSymLink() || !QFileInfo(file).isFile() || file.size() > 24 * 1024 * 1024 || !file.open(QFile::ReadOnly))
            return table->setEmptyText("Cannot read " + filename);
        const auto catalog = QJsonDocument::fromJson(file.readAll()).object();
        if (catalog["version"].toInt() != 1 || !catalog[key].isArray())
            return table->setEmptyText("Unsupported " + filename);
        table->setEmptyText(android ? "No tracked Android apps" : "No synced userscripts");
        for (const auto &entry : catalog[key].toArray()) {
            auto record = entry.toObject();
            auto pkg = record["package"].toObject();
            const auto id = android ? record["id"].toString() : pkg["name"].toString();
            if (id.isEmpty()) continue;
            QStringList values{id};
            if (android) {
                values << record["version"].toString() << record["manifestSHA256"].toString();
            } else {
                QStringList scopes;
                for (const auto &origin : pkg["origins"].toArray()) scopes << origin.toString();
                if (scopes.isEmpty()) scopes << pkg["origin"].toString();
                values << (catalog["autoRun"].toBool() && record["enabled"].toBool() ? "Enabled" : "Disabled")
                       << scopes.join(", ");
            }
            auto row = new QTreeWidgetItem(table, values);
            for (int i=0; i<values.size(); ++i) row->setToolTip(i, values.at(i).toHtmlEscaped());
        }
    }
    void catalogPage(bool android) {
        auto table = android ? apps : scripts;
        auto layout = android ? page("Apps", "phone") : page("Control extension", "application-x-addon");
        table->setHeaderLabels(android ? QStringList{"Android app","Version","Manifest SHA-256"}
                                       : QStringList{"Synced userscript","Auto-run","Websites"});
        table->setColumnWidth(0, fontMetrics().horizontalAdvance("MIUI activity retention") + 30);
        table->setColumnWidth(1, fontMetrics().horizontalAdvance("Disabled") + 26);
        table->setSortingEnabled(true);
        table->sortByColumn(0, Qt::AscendingOrder);
        layout->addWidget(table);
        auto actions = new QHBoxLayout;
        action(actions, "Refresh", "view-refresh", [this,android] { inventory(android); });
        actions->addStretch();
        if (android) {
            actions->addWidget(note("Manage apps on Android."));
        } else {
            action(actions, "Extension settings", "preferences-other", [this] { openManager(false); });
            action(actions, "Userscripts", "accessories-text-editor", [this] { openManager(true); });
        }
        layout->addLayout(actions);
    }
    void showPath() {
        const auto selected = checkout(repository->currentIndex());
        const QString home = QDir::homePath() + "/";
        path->setText(selected.startsWith(home) ? "~/" + selected.mid(home.size()) : selected);
        path->setCursorPosition(path->text().size());
        path->setToolTip(selected.toHtmlEscaped());
        pull->setEnabled(isCheckout(selected) && git.state() == QProcess::NotRunning);
        result->setText(isCheckout(selected) ? "" : "Choose an existing Git checkout.");
    }
    void syncPage() {
        auto layout = page("Sync", "view-refresh");
        auto form = new QFormLayout;
        repository->addItems({"Scripts and Android apps", "Separate data repository"});
        form->addRow("Repository", repository);
        auto row = new QHBoxLayout;
        path->setReadOnly(true);
        row->addWidget(path);
        auto choose = action(row, "Choose…", "folder", [this] {
            const auto dir = QFileDialog::getExistingDirectory(this, "Select Git checkout", checkout(repository->currentIndex()));
            if (dir.isEmpty()) return;
            if (!isCheckout(dir)) return result->setText("Choose the root of a Git checkout.");
            choices.setValue(repository->currentIndex() ? "control-data" : "control-scripts", dir);
            showPath();
        });
        form->addRow("Folder", row);
        layout->addLayout(form);
        layout->addWidget(note("Pull updates the checkout only. Push userscripts and choose whether to share data in the extension’s GitHub dialog."));
        auto actions = new QHBoxLayout;
        action(actions, "Open folder", "folder-open", [this] { openFolder(checkout(repository->currentIndex())); });
        actions->addWidget(pull);
        actions->addStretch();
        layout->addLayout(actions);
        layout->addStretch();
        auto footer = new QHBoxLayout;
        result->setWordWrap(true);
        footer->addWidget(result, 1);
        action(footer, "Extension settings", "preferences-other", [this] { openManager(false); });
        layout->addLayout(footer);
        connect(repository, &QComboBox::currentIndexChanged, this, &Settings::showPath);
        timeout.setSingleShot(true);
        connect(&timeout, &QTimer::timeout, this, [this] { git.kill(); });
        connect(pull, &QPushButton::clicked, this, [this,choose] {
            const auto directory = checkout(repository->currentIndex());
            if (!isCheckout(directory)) return showPath();
            auto env = QProcessEnvironment::systemEnvironment();
            env.insert("GIT_TERMINAL_PROMPT","0");
            git.setProcessEnvironment(env);
            git.setWorkingDirectory(directory);
            git.setStandardInputFile(QProcess::nullDevice());
            git.setStandardOutputFile(QProcess::nullDevice());
            git.setStandardErrorFile(QProcess::nullDevice());
            pull->setEnabled(false);
            choose->setEnabled(false);
            repository->setEnabled(false);
            result->setText("Pulling…");
            timeout.start(60000);
            git.start("git", {"pull", "--ff-only", "--no-recurse-submodules"});
        });
        auto done = [this,choose](const QString &text) {
            timeout.stop();
            choose->setEnabled(true);
            repository->setEnabled(true);
            showPath();
            result->setText(text);
        };
        connect(&git, &QProcess::finished, this, [done](int code,QProcess::ExitStatus status) {
            done(!code && status == QProcess::NormalExit ? "Checkout up to date." :
                 "Pull failed. Check access, changes and the upstream branch.");
        });
        connect(&git, &QProcess::errorOccurred, this, [done](QProcess::ProcessError error) {
            if (error == QProcess::FailedToStart) done("Could not start Git.");
        });
        showPath();
    }
public:
    Settings() {
        auto layout = new QHBoxLayout(this);
        layout->setContentsMargins(0, 0, 0, 0);
        navigation->setFrameShape(QFrame::NoFrame);
        navigation->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
        navigation->setUniformItemSizes(true);
        layout->addWidget(navigation);
        layout->addWidget(pages, 1);
        general();
        browserPage();
        catalogPage(false);
        catalogPage(true);
        syncPage();
        navigation->setFixedWidth(fontMetrics().horizontalAdvance("Control extension") + 52);
        connect(navigation, &QListWidget::currentRowChanged, this, [this](int row) {
            pages->setCurrentIndex(row);
            if (row == 2 || row == 3) inventory(row == 3);
            if (row == 4 && git.state() == QProcess::NotRunning) showPath();
        });
        navigation->setCurrentRow(0);
    }
};
