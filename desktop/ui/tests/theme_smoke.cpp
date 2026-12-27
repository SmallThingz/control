// A synthetic usage of the actual dashboard appearance. Never constructs a
// Control dashboard, service, account connection, or private preferences.
#include <QtWidgets>
#include <smallthingz/control/dashboard_theme.hpp>
#include <QTemporaryDir>
#include <smallthingz/desktop_ui.hpp>
#include <smallthingz/widgets.hpp>
#include <cstdio>

static void pump(){
    QCoreApplication::processEvents();
    QCoreApplication::processEvents();
}

static bool check(bool condition, const char *failure){
    if (!condition) std::fprintf(stderr, "%s\n", failure);
    return condition;
}

static QPalette scheme(QColor window, QColor base, QColor text){
    auto p = QApplication::palette();
    for (auto group : {QPalette::Active, QPalette::Inactive, QPalette::Disabled}) {
        p.setColor(group,QPalette::Window,window);
        p.setColor(group,QPalette::WindowText,text);
        p.setColor(group,QPalette::Base,base);
        p.setColor(group,QPalette::Text,text);
        p.setColor(group,QPalette::Button,window);
        p.setColor(group,QPalette::ButtonText,text);
    }
    return p;
}

static QColor centre(QWidget &widget){
    const auto image=widget.grab().toImage();
    return image.pixelColor(image.width()/2,image.height()/2);
}

// Fixed independent sample vectors from the documented shared grain seed and
// Side phase. Positions are physical pixels: the shared texture retains this
// phase across device scale. Compose one reference pixel using Qt's exact
// premultiplied alpha rules, without using Panel's painter or grain texture.
static bool checkSideGrain(QWidget &widget, QColor fill, bool dark){
    static constexpr int xs[] = {4,7,13,21,31,47,63,79};
    static constexpr int ys[] = {4,7,13,21};
    static constexpr int samples[4][8] = {
        {4,10,8,8,18,1,15,8},
        {9,17,22,24,7,11,3,0},
        {4,5,20,9,24,0,0,17},
        {15,21,20,8,24,0,8,6},
    };
    const auto image=widget.grab().toImage();
    if (!check(image.width()>79 && image.height()>21,"side grain sample viewport too small"))return false;
    QSet<QRgb> observed;
    for (int y=0;y<4;++y) for(int x=0;x<8;++x){
        const int sample=samples[y][x];
        const int ink=sample<13 ? 0 : 255;
        QImage source(1,1,QImage::Format_ARGB32_Premultiplied);
        source.setPixel(0,0,qPremultiply(qRgba(ink,ink,ink,5+sample%13)));
        QImage reference(1,1,QImage::Format_ARGB32_Premultiplied);
        reference.fill(fill);
        QPainter painter(&reference);
        painter.setOpacity(dark ? .50 : .20);
        painter.fillRect(reference.rect(),QBrush(source));
        painter.end();
        const QColor actual=image.pixelColor(xs[x],ys[y]);
        const QColor expected=reference.pixelColor(0,0);
        if(actual!=expected){
            std::fprintf(stderr,"side grain pixel (%d,%d) expected #%06x actual #%06x\n",xs[x],ys[y],expected.rgb()&0xffffff,actual.rgb()&0xffffff);
            return false;
        }
        observed.insert(actual.rgb());
    }
    return check(observed.size()>1,"side grain must remain nonuniform");
}

int main(int argc,char **argv){
    QApplication app(argc,argv);
    smallthingz::DesktopUi ui(app);
    app.setStyleSheet(smallthingz::control::dashboardStyle);
    // Only a synthetic SVG is read. Verify the existing renderer's exact size
    // set, transparent corners, opaque known centre and native fallback.
    QTemporaryDir artwork;
    if (!check(artwork.isValid(), "synthetic icon fixture unavailable")) return 1;
    const auto fileName = artwork.filePath(QStringLiteral("fixture.svg"));
    QFile file(fileName);
    const QByteArray svg = R"(<svg xmlns="http://www.w3.org/2000/svg" width="32" height="32" viewBox="0 0 32 32"><rect x="8" y="8" width="16" height="16" fill="#4d80a1"/></svg>)";
    if (!check(file.open(QIODevice::WriteOnly) && file.write(svg) == svg.size(), "synthetic icon write failed")) return 1;
    file.close();
    const auto fallback = QStringLiteral("control-test-no-such-icon-15fe4e");
    const auto icon = smallthingz::control::desktopIcon(fileName, fallback);
    const auto sizes = icon.availableSizes();
    if (!check(sizes.size() == 10, "portable icon size set changed")) return 1;
    for (int size : {16, 24, 30, 32, 48, 60, 64, 96, 128, 256}) {
        if (!check(sizes.contains(QSize(size, size)), "portable icon size missing")) return 1;
        const auto image = icon.pixmap(QSize(size, size), 1.0).toImage();
        if (!check(image.size() == QSize(size, size) && image.pixelColor(0, 0).alpha() == 0 &&
                   image.pixelColor(size / 2, size / 2) == QColor(0x4d, 0x80, 0xa1),
                   "portable icon output changed")) return 1;
    }
    const auto priorFallbackPaths = QIcon::fallbackSearchPaths();
    QFile fallbackFile(artwork.filePath(fallback + QStringLiteral(".svg")));
    if (!check(fallbackFile.open(QIODevice::WriteOnly) && fallbackFile.write(svg) == svg.size(),
               "synthetic fallback icon write failed")) return 1;
    fallbackFile.close();
    QIcon::setFallbackSearchPaths({artwork.path()});
    const auto expectedFallback = QIcon::fromTheme(fallback);
    if (!check(!expectedFallback.isNull(), "synthetic native fallback icon unavailable")) return 1;
    const auto fallbackPixels = expectedFallback.pixmap(QSize(32, 32), 1.0).toImage();
    const auto missing = smallthingz::control::desktopIcon(artwork.filePath(QStringLiteral("absent.svg")), fallback);
    if (!check(!missing.isNull() && missing.pixmap(QSize(32, 32), 1.0).toImage() == fallbackPixels,
               "missing artwork fallback changed")) return 1;
    if (!check(file.open(QIODevice::WriteOnly | QIODevice::Truncate) && file.write("not svg") == 7,
               "invalid icon fixture write failed")) return 1;
    file.close();
    const auto invalid = smallthingz::control::desktopIcon(fileName, fallback);
    if (!check(!invalid.isNull() && invalid.pixmap(QSize(32, 32), 1.0).toImage() == fallbackPixels,
               "invalid artwork fallback changed")) return 1;
    QIcon::setFallbackSearchPaths(priorFallbackPaths);
    smallthingz::Panel side(smallthingz::Surface::Side);
    side.resize(150,120);
    side.show();
    QListWidget nav;
    nav.setObjectName(QStringLiteral("controlNavigation"));
    nav.setFrameShape(QFrame::NoFrame);
    smallthingz::useSlimBars(nav, QStringLiteral("controlNavigationScroll"));
    nav.setVerticalScrollBarPolicy(Qt::ScrollBarAlwaysOn);
    nav.resize(200,120);
    for(int i=0;i<30;++i)nav.addItem(QString::number(i));
    nav.show();
    QLineEdit field;
    field.show();
    QPushButton primary("Start");
    primary.setObjectName("primary");
    primary.show();
    QMenu menu;
    auto action=menu.addAction("Open in another window");
    action->setShortcut(QKeySequence("Ctrl+Shift+O"));
    menu.addMenu("More actions");
    menu.ensurePolished();
    menu.resize(menu.sizeHint());
    pump();
    const auto paintAndCheck = [&](QPalette palette) {
        app.setPalette(palette);
        pump();
        const auto p=app.palette();
        const auto expected=smallthingz::surface(side.palette(),smallthingz::Surface::Side);
        if (!check(p.color(QPalette::Window)==palette.color(QPalette::Window),"system palette not honored"))return false;
        if (!check(field.palette().color(QPalette::Base)==palette.color(QPalette::Base),"native field retained stale palette"))return false;
        if (!checkSideGrain(side,expected,side.palette().base().color().lightness()<128))return false;
        auto *bar=nav.verticalScrollBar();
        if (!check(bar->style()->pixelMetric(QStyle::PM_ScrollBarExtent,nullptr,bar)==6,"shared scrollbar style lost"))return false;
        if (!check(bar->maximum()>bar->minimum(),"scrollbar synthetic range missing"))return false;
        menu.resize(menu.sizeHint());
        const auto fm=menu.fontMetrics();
        const auto textWidth=fm.horizontalAdvance(action->text())+fm.horizontalAdvance(action->shortcut().toString(QKeySequence::NativeText));
        if (!check(menu.actionGeometry(action).width()>=textWidth,"menu shortcut/label clipped"))return false;
        QPixmap sample(menu.size()); sample.fill(Qt::transparent); menu.render(&sample);
        return true;
    };
    if (!paintAndCheck(scheme(QColor(40,43,47),QColor(28,31,35),QColor(235,238,241))))return 1;
    const auto darkSide=centre(side);
    if (!paintAndCheck(scheme(QColor(235,237,239),QColor(251,252,253),QColor(24,27,30))))return 1;
    if (!check(centre(side)!=darkSide,"side did not update with palette"))return 1;
    std::puts("CONTROL_SHARED_THEME_SYNTHETIC_PASS");
    return 0;
}
