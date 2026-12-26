TEMPLATE = lib
CONFIG += shared unversioned_libname
QT += widgets svg
CONFIG += c++17
TARGET = control-dashboard
SOURCES += main.cpp

HEADERS += settings.h service.h theme.h connection.h cloudflare_manager.h
