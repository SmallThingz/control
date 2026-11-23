plugins {
    kotlin("jvm")
}

kotlin { jvmToolchain(17) }

// Android Gradle Plugin 9.5 uses the Android lint 32.5 API.
val lintVersion = "32.5.0"
dependencies {
    compileOnly("com.android.tools.lint:lint-api:$lintVersion")
    testImplementation("com.android.tools.lint:lint-tests:$lintVersion")
    testImplementation("junit:junit:4.13.2")
}

tasks.jar {
    manifest.attributes("Lint-Registry-v2" to "dev.aicore.lint.UiOwnershipRegistry")
}
