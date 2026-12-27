# Common SmallThingz Qt implementation, required by the product and smoke test.
isEmpty(SMALLTHINGZ_UI): error("Set SMALLTHINGZ_UI to the pinned SmallThingz/ui checkout or archive root")
!exists($$SMALLTHINGZ_UI/qt/include/smallthingz/desktop_ui.hpp): error("The pinned SmallThingz desktop UI header is missing")
!exists($$SMALLTHINGZ_UI/qt/surfaces.cpp): error("The pinned SmallThingz Qt surfaces implementation is missing")
!exists($$SMALLTHINGZ_UI/qt/controls.cpp): error("The pinned SmallThingz Qt controls implementation is missing")
!exists($$SMALLTHINGZ_UI/qt/applications/control/include/smallthingz/control/dashboard_theme.hpp): error("The pinned SmallThingz Control dashboard theme is missing")
INCLUDEPATH += $$quote($$SMALLTHINGZ_UI/qt/include) $$quote($$SMALLTHINGZ_UI/qt/applications/control/include)
SOURCES += $$quote($$SMALLTHINGZ_UI/qt/surfaces.cpp) $$quote($$SMALLTHINGZ_UI/qt/controls.cpp)
