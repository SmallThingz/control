// The launcher and dashboard use the same portable Android artwork.
static QIcon desktopIcon() {
    QFile file("/usr/share/icons/hicolor/scalable/apps/smallthingz.control.svg");
    if (!file.open(QIODevice::ReadOnly)) return QIcon::fromTheme("smallthingz.control");
    QSvgRenderer renderer(file.readAll());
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

// Dashboard-specific layout and primary-action emphasis only. The system
// palette, menu geometry, tooltip and scrollbar paint/input are shared by
// SmallThingz DesktopUi; avoid application-wide generic widget styling here.
static const char dashboardStyle[] = R"(
    QPushButton#primary:enabled {
        background: palette(highlight); color: palette(highlighted-text);
        border: 1px solid transparent; padding: 7px 10px;
    }
    QPushButton#primary:hover, QPushButton#primary:focus { border-color: palette(text); }
    QListWidget#controlNavigation::item { padding: 8px 16px; }
)";
