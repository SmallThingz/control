TEMPLATE = app
CONFIG += console c++17
CONFIG -= app_bundle
QT += widgets svg
TARGET = control-theme-smoke
include(../shared-ui.pri)
SOURCES += theme_smoke.cpp
