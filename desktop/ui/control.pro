TEMPLATE = lib
CONFIG += shared unversioned_libname
QT += widgets svg network
CONFIG += c++17
TARGET = control-dashboard
# Keep the system hardening flags; optimize the Linux release dashboard for speed.
linux:CONFIG(release, debug|release) {
    QMAKE_CXXFLAGS_RELEASE += -O3
}
include(shared-ui.pri)
SOURCES += main.cpp

HEADERS += settings.h service.h connection.h cloudflare_manager.h owner_approval.h review_epoch.h
