TEMPLATE = app
CONFIG += console c++17
QT += widgets svg network
TARGET = control-owner-review-smoke
include(../shared-ui.pri)
SOURCES += owner-review-smoke.cpp
HEADERS += ../owner_approval.h ../review_epoch.h
