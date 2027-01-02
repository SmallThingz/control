#include <QtWidgets>
#include <smallthingz/control/dashboard_theme.hpp>
#include <smallthingz/desktop_ui.hpp>
#include <smallthingz/widgets.hpp>
#include <memory>

static const QString root = QDir::homePath() + "/.config/control/";
static const QString prefs = root + "integrations.json";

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
        setVerticalScrollMode(ScrollPerPixel);
        setFrameShape(QFrame::NoFrame);
        smallthingz::useSlimBars(*this, QStringLiteral("controlTableScroll"));
        header()->setHighlightSections(false);
        header()->setMinimumSectionSize(fontMetrics().horizontalAdvance("Status") + 24);
    }
    void setEmptyText(const QString &text) { empty = text; viewport()->update(); }
protected:
    void resizeEvent(QResizeEvent *event) override {
        QTreeWidget::resizeEvent(event);
        if (columnCount() != 3) return;
        const int remaining = viewport()->width() - columnWidth(1) - fontMetrics().horizontalAdvance("Websites") - 38;
        if (columnWidth(0) > remaining) setColumnWidth(0, remaining);
    }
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

#include "systemctl_ui.h"
#include "settings.h"
#include "service.h"
#include "cloudflare_manager.h"
#include "owner_approval.h"
#include "connection.h"

class Control : public QWidget {
    QLabel *mark = new QLabel;
    Settings *settingsPage = nullptr;

    void updateIcon() {
        auto icon = smallthingz::control::desktopIcon(
            QStringLiteral("/usr/share/icons/hicolor/scalable/apps/smallthingz.control.svg"),
            QStringLiteral("smallthingz.control"));
        QApplication::setWindowIcon(icon);
        mark->setPixmap(icon.pixmap(QSize(30, 30), devicePixelRatioF()));
    }

    void syncRefreshTimer() {
        if (refreshRetired || !isVisible() || isMinimized()) {
            timer.stop();
            return;
        }
        if (timer.isActive()) return;
        // Refresh immediately on each visible epoch, then maintain the status.
        // Start first so back-to-back show/state notifications cannot duplicate it.
        timer.start();
        refresh();
    }

    void showEvent(QShowEvent *event) override {
        QWidget::showEvent(event);
        syncRefreshTimer();
    }

    void hideEvent(QHideEvent *event) override {
        timer.stop();
        QWidget::hideEvent(event);
    }

    void changeEvent(QEvent *event) override {
        QWidget::changeEvent(event);
        if (event->type() == QEvent::ApplicationPaletteChange) updateIcon();
        if (event->type() == QEvent::WindowStateChange) syncRefreshTimer();
    }

    void closeEvent(QCloseEvent *event) override {
        refreshRetired = true;
        timer.stop();
        power->retire();
        if (settingsPage) settingsPage->retireSystemctl();
        QWidget::closeEvent(event);
    }

    QLabel *status = new QLabel;
    ServiceButton *power = new ServiceButton(status);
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
    bool refreshRetired = false;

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
        power->refresh(active && service["invalid"].toBool());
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
        setMinimumSize(610, 390);
        resize(910, 530);
        auto layout = new QHBoxLayout(this);
        layout->setContentsMargins(0,0,0,0);
        layout->setSpacing(0);
        auto side = new smallthingz::Panel(smallthingz::Surface::Side);
        auto rail = side->box();
        auto heading = [](const QString &name) {
            auto label = new QLabel(name);
            auto font = label->font();
            font.setWeight(QFont::DemiBold);
            font.setPointSizeF(font.pointSizeF() + 3);
            label->setFont(font);
            return label;
        };
        auto brand = new QHBoxLayout;
        brand->setContentsMargins(16,0,16,4);
        updateIcon();
        brand->addWidget(mark);
        brand->addWidget(heading("Control"), 1);
        rail->addLayout(brand);
        auto menu = new QListWidget;
        menu->setObjectName(QStringLiteral("controlNavigation"));
        menu->setFrameShape(QFrame::NoFrame);
        menu->setAutoFillBackground(false);
        menu->viewport()->setAutoFillBackground(false);
        menu->setVerticalScrollMode(QAbstractItemView::ScrollPerPixel);
        smallthingz::useSlimBars(*menu, QStringLiteral("controlNavigationScroll"));
        menu->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
        menu->setUniformItemSizes(true);
        menu->setIconSize({20,20});
        rail->addWidget(menu, 1);
        auto footer = new QVBoxLayout;
        footer->setContentsMargins(14,0,14,0);
        status->setWordWrap(true);
        status->setAlignment(Qt::AlignCenter);
        footer->addWidget(status);
        footer->addWidget(power);
        rail->addLayout(footer);
        layout->addWidget(side);
        auto body = new QVBoxLayout;
        body->setContentsMargins(20,20,20,16);
        body->setSpacing(18);
        auto title = heading("");
        body->addWidget(title);
        auto views = new QStackedWidget;
        body->addWidget(views,1);
        layout->addLayout(body,1);
        auto page = [menu,views](QString label, QString icon) {
            new QListWidgetItem(QIcon::fromTheme(icon), label, menu);
            auto widget = new QWidget;
            auto box = new QVBoxLayout(widget);
            box->setContentsMargins(0,0,0,0);
            box->setSpacing(12);
            views->addWidget(widget);
            return box;
        };
        auto connection = page("Connection", "network-connect");
        connection->addWidget(new Connection, 1);
        const int commandsIndex = menu->count();
        auto log = page("Commands", "document-open-recent");
        search->setPlaceholderText("Search recent commands");
        search->setClearButtonEnabled(true);
        search->addAction(QIcon::fromTheme("edit-find"), QLineEdit::LeadingPosition);
        auto find = new QShortcut(QKeySequence::Find, this);
        connect(find, &QShortcut::activated, this, [this, menu, commandsIndex] {
            menu->setCurrentRow(commandsIndex);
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
        auto integrations = page("Integrations", "network-connect");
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
        install->setObjectName("primary");
        const int settingsIndex = views->count();
        settingsPage = new Settings(menu);
        views->addWidget(settingsPage);
        int width = 166;
        for (int i = 0; i < menu->count(); ++i)
            width = qMax(width, fontMetrics().horizontalAdvance(menu->item(i)->text()) + 76);
        side->setFixedWidth(width);
        connect(menu, &QListWidget::currentRowChanged, this, [=](int row) {
            if (row < 0) return;
            title->setText(menu->item(row)->text());
            views->setCurrentIndex(qMin(row, settingsIndex));
        });
        menu->setCurrentRow(0);
        connect(search,&QLineEdit::textChanged,this,&Control::filter);
        connect(servers,&QTreeWidget::itemSelectionChanged,this,&Control::selection);
        connect(install,&QPushButton::clicked,this,[this]{change(true);});
        connect(remove,&QPushButton::clicked,this,[this]{change(false);});
        timer.setInterval(1000);
        connect(&timer,&QTimer::timeout,this,[this] {
            // A queued tick cannot start a query after this window becomes hidden.
            if (!refreshRetired && isVisible() && !isMinimized()) refresh();
        });
        selection();
    }
};

extern "C" Q_DECL_EXPORT int control_dashboard_v1() noexcept try {
    int argc = 1;
    char executable[] = "control";
    char *argv[] = {executable, nullptr};
    QApplication app(argc,argv);
    app.setApplicationName("Control");
    app.setDesktopFileName("smallthingz.control");
    smallthingz::DesktopUi ui(app);
    app.setStyleSheet(smallthingz::control::dashboardStyle);
    Control window;
    window.show();
    return app.exec();
} catch (...) {
    return 1;
}
