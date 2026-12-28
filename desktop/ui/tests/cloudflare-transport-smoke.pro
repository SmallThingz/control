TEMPLATE = app
CONFIG += console c++17
QT += widgets svg network
TARGET = control-cloudflare-transport-smoke
include(../shared-ui.pri)
SOURCES += cloudflare_transport_smoke.cpp
HEADERS += ../cloudflare_manager.h ../review_epoch.h
