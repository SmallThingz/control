// Launcher files use white. Render the same artwork with the live desktop accent in Qt.
static QIcon desktopIcon(const QPalette &palette) {
    QFile file("/usr/share/icons/hicolor/scalable/apps/smallthingz.control.svg");
    if (!file.open(QIODevice::ReadOnly)) return QIcon::fromTheme("smallthingz.control");
    auto svg = file.readAll();
    const QColor accent = palette.color(QPalette::Accent);
    if (accent.isValid() && accent.lightnessF() >= 0.32)
        svg.replace("stroke=\"#FFFFFF\"", "stroke=\"" + accent.name().toLatin1() + "\"");
    QSvgRenderer renderer(svg);
    if (!renderer.isValid()) return QIcon::fromTheme("smallthingz.control");
    QIcon icon;
    for (int size : {16, 24, 30, 32, 48, 60, 64, 96, 128, 256}) {
        QPixmap image(size, size);
        image.fill(Qt::transparent);
        QPainter painter(&image);
        renderer.render(&painter);
        painter.end();
        icon.addPixmap(image);
    }
    return icon;
}

// MyWM can run Qt without a platform theme. In that case use the desktop's
// KDE scheme instead of displaying Fusion's default light colors.
static void followDesktop() {
    const auto theme = qEnvironmentVariable("QT_QPA_PLATFORMTHEME");
    if (!qEnvironmentVariable("XDG_CURRENT_DESKTOP").split(':').contains("mywm", Qt::CaseInsensitive)
        || (!theme.isEmpty() && !(theme == "xdgdesktopportal" && theme == qEnvironmentVariable("MYWM_QT_THEME_DEFAULT"))))
        return;
    const auto path = QStandardPaths::writableLocation(QStandardPaths::GenericConfigLocation) + "/kdeglobals";
    auto watcher = new QFileSystemWatcher(qApp);
    auto update = [path, watcher, native = qApp->palette(), icons = QIcon::themeName()] {
        if (!watcher->files().contains(path) && QFile::exists(path)) watcher->addPath(path);
        QSettings settings(path, QSettings::IniFormat);
        auto palette = native;
        auto read = [&](QPalette::ColorRole role, QString key) {
            const auto rgb = settings.value("Colors:" + key).toStringList();
            if (rgb.size() != 3) return false;
            int values[3];
            for (int i = 0; i < 3; ++i) {
                bool ok;
                values[i] = rgb[i].toInt(&ok);
                if (!ok || values[i] < 0 || values[i] > 255) return false;
            }
            palette.setColor(role, QColor(values[0],values[1],values[2]));
            return true;
        };
        if (read(QPalette::Window,"Window/BackgroundNormal") && read(QPalette::WindowText,"Window/ForegroundNormal")
            && read(QPalette::Base,"View/BackgroundNormal") && read(QPalette::Text,"View/ForegroundNormal")
            && read(QPalette::Button,"Button/BackgroundNormal") && read(QPalette::ButtonText,"Button/ForegroundNormal")
            && read(QPalette::Highlight,"Selection/BackgroundNormal") && read(QPalette::HighlightedText,"Selection/ForegroundNormal")) {
            palette.setColor(QPalette::Accent, palette.highlight().color());
            palette.setColor(QPalette::AlternateBase, palette.window().color());
            read(QPalette::AlternateBase,"View/BackgroundAlternate");
            palette.setColor(QPalette::ToolTipBase, palette.button().color());
            palette.setColor(QPalette::ToolTipText, palette.buttonText().color());
            auto tint = [&](int alpha) {
                auto color = palette.text().color();
                color.setAlpha(alpha);
                return color;
            };
            palette.setColor(QPalette::PlaceholderText, tint(160));
            palette.setColor(QPalette::Mid, tint(48));
            for (auto role : {QPalette::ButtonText, QPalette::Text, QPalette::WindowText})
                palette.setColor(QPalette::Disabled, role, tint(120));
        } else palette = native;
        if (palette != qApp->palette()) qApp->setPalette(palette);
        QToolTip::setPalette(palette);
        auto name = settings.value("Icons/Theme",icons).toString();
        if (!name.contains('/') && !name.contains("..") && name != QIcon::themeName()) QIcon::setThemeName(name);
    };
    auto delay = new QTimer(watcher);
    delay->setSingleShot(true);
    QObject::connect(delay, &QTimer::timeout, watcher, update);
    QObject::connect(watcher, &QFileSystemWatcher::fileChanged, delay, [delay] { delay->start(120); });
    QObject::connect(watcher, &QFileSystemWatcher::directoryChanged, delay, [delay] { delay->start(120); });
    watcher->addPath(QFileInfo(path).absolutePath());
    update();
}

static const char dashboardStyle[] = R"(
    QPushButton, QSpinBox, QComboBox, QLineEdit {
        padding: 7px 10px; background: palette(button); border: 1px solid palette(mid);
    }
    QLineEdit { background: palette(base); }
    QPushButton:hover, QPushButton:focus, QSpinBox:focus, QComboBox:focus, QLineEdit:focus {
        border-color: palette(highlight);
    }
    QPushButton:pressed, QPushButton#primary:enabled {
        background: palette(highlight); color: palette(highlighted-text); border-color: transparent;
    }
    QPushButton#primary:hover, QPushButton#primary:focus { border-color: palette(text); }
    QCheckBox { spacing: 9px; padding: 7px 0; }
    QListWidget, QTreeWidget { border: none; outline: none; }
    QListWidget { background: transparent; }
    QListWidget::item { padding: 8px 16px; }
    QListWidget::item:hover { background: palette(button); }
    QListWidget::item:selected { background: palette(highlight); color: palette(highlighted-text); }
    QHeaderView::section { background: palette(button); border: none; padding: 8px; font-weight: 600; }
    QTreeWidget::item { padding: 6px; }
    QScrollBar:vertical { background: palette(base); width: 8px; }
    QScrollBar:horizontal { background: palette(base); height: 8px; }
    QScrollBar::handle { background: palette(mid); min-height: 24px; min-width: 24px; }
    QScrollBar::handle:hover { background: palette(highlight); }
    QScrollBar::add-line, QScrollBar::sub-line { height: 0; width: 0; }
    QScrollBar::add-page, QScrollBar::sub-page { background: transparent; }
)";
