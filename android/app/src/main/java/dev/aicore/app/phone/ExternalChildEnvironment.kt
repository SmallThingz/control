package dev.aicore.app.phone

/** Embedded Python's module lookup must not leak into an external interpreter launched by the app. */
internal fun ProcessBuilder.externalChildEnvironment(appOrigin: Boolean = true): ProcessBuilder = apply {
    if (appOrigin) {
        environment().remove("PYTHONPATH")
        environment().remove("PYTHONHOME")
    }
}
