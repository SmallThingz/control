plugins {
    kotlin("jvm")
}

// Compile on Gradle's existing JDK, using the same bytecode target as the application.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin.compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)

// Android Gradle Plugin 9.5 uses the Android lint 32.5 API.
val lintVersion = "32.5.0"
dependencies {
    compileOnly("com.android.tools.lint:lint-api:$lintVersion")
    testImplementation("com.android.tools.lint:lint-api:$lintVersion")
    testImplementation("com.android.tools.lint:lint-tests:$lintVersion")
    testImplementation("junit:junit:4.13.2")
}

tasks.jar {
    manifest.attributes("Lint-Registry-v2" to "dev.aicore.lint.UiOwnershipRegistry")
}
