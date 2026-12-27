// A synthetic usage of the actual dashboard appearance. Never constructs a
// Control dashboard, service, account connection, or private preferences.
#include <QtWidgets>
#include <QSvgRenderer>
#include <smallthingz/desktop_ui.hpp>
#include <smallthingz/widgets.hpp>
#include "../theme.h"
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

int main(int argc,char **argv){
    QApplication app(argc,argv);
    smallthingz::DesktopUi ui(app);
    app.setStyleSheet(dashboardStyle);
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
        if (!check(centre(side).name()==expected.name(),"side did not paint its shared surface"))return false;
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
