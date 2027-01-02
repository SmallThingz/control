TEMPLATE = app
CONFIG += console c++17
CONFIG -= app_bundle
QT += widgets svg network
TARGET = control-dashboard-visibility-smoke
include(../shared-ui.pri)
SOURCES += dashboard_visibility_smoke.cpp
