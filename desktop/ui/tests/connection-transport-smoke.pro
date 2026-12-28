TEMPLATE = app
CONFIG += console c++17
QT += widgets svg network
TARGET = control-connection-transport-smoke
include(../shared-ui.pri)
SOURCES += connection-transport-smoke.cpp
HEADERS += ../connection.h ../cloudflare_manager.h ../owner_approval.h ../review_epoch.h
