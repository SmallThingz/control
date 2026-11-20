import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.OutputDirectory
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins { id("com.android.application") }

abstract class PackageAndroidClients : Exec() {
    @get:OutputDirectory abstract val jniDirectory: DirectoryProperty
    @get:OutputDirectory abstract val licenseDirectory: DirectoryProperty
}

abstract class BuildPhoneBridgeTask : Exec() {
    @get:OutputDirectory abstract val jniDirectory: DirectoryProperty
}

for (legacyProperty in listOf("rcReleaseBootstrapFile", "rcChatGptTunnelFile")) {
    check(!providers.gradleProperty(legacyProperty).isPresent) {
        "$legacyProperty is no longer supported. Enter credentials in control Settings after installing."
    }
}

val rcVersionCode = 35
val openAiBundle = providers.gradleProperty("rcOpenAiRuntimeBundle").orNull?.let(::file)
val cloudflareBundle = providers.gradleProperty("rcCloudflareRuntimeBundle").orNull?.let(::file)
android {
    namespace = "dev.aicore.app"
    compileSdk = 37
    buildToolsVersion = "37.0.0"
    ndkVersion = "29.0.14206865"
    defaultConfig {
        applicationId = "app.smallthingz.control"
        minSdk = 28
        targetSdk = 37
        versionCode = rcVersionCode
        versionName = "0.1.0"
        ndk { abiFilters += "arm64-v8a" }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    if (openAiBundle != null || cloudflareBundle != null) {
        // Executables are extracted into Android's immutable native library directory.
        packaging.jniLibs.useLegacyPackaging = true
        packaging.jniLibs.keepDebugSymbols += setOf("**/librc_openai_tunnel.so", "**/librc_cloudflared.so", "**/librc_tunnel_launcher.so")
    }
    packaging.resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1")
}
kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }

val buildPhoneBridge = tasks.register<BuildPhoneBridgeTask>("buildPhoneBridge") {
    group = "build"
    description = "Build RC's independent ARM64 native bridge."
    val crate = rootProject.layout.projectDirectory.dir("native/bridge")
    val destination = layout.buildDirectory.dir("generated/phone-bridge/jniLibs")
    jniDirectory.set(destination)
    inputs.files(crate.asFileTree.matching {
        include("Cargo.toml", "Cargo.lock", "src/**/*.rs", "build-android.sh")
    }).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("ndkVersion", android.ndkVersion.orEmpty())
    val ndk = androidComponents.sdkComponents.ndkDirectory
    commandLine("sh", crate.file("build-android.sh").asFile.absolutePath,
        destination.get().asFile.absolutePath, ndk.get().asFile.absolutePath)
}
androidComponents.onVariants(androidComponents.selector().all()) { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(buildPhoneBridge) { it.jniDirectory }
}

if (openAiBundle != null || cloudflareBundle != null) {
    val packageClients = tasks.register<PackageAndroidClients>("packageAndroidTunnelClients") {
        val tunnel = rootProject.layout.projectDirectory.dir("tunnel")
        jniDirectory.set(layout.buildDirectory.dir("generated/tunnel-clients/jni"))
        licenseDirectory.set(layout.buildDirectory.dir("generated/tunnel-clients/licenses"))
        inputs.files(tunnel.file("package-android-clients.sh"), tunnel.file("launch-on-android.c"))
        inputs.property("ndkVersion", android.ndkVersion.orEmpty())
        openAiBundle?.let { inputs.dir(it) }
        cloudflareBundle?.let { inputs.dir(it) }
        val ndk = androidComponents.sdkComponents.ndkDirectory
        commandLine("sh", tunnel.file("package-android-clients.sh").asFile.absolutePath,
            jniDirectory.get().asFile.absolutePath, licenseDirectory.get().asFile.absolutePath,
            ndk.get().asFile.absolutePath, openAiBundle?.absolutePath.orEmpty(), cloudflareBundle?.absolutePath.orEmpty())
    }
    androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(packageClients) { it.jniDirectory }
        variant.sources.assets?.addGeneratedSourceDirectory(packageClients) { it.licenseDirectory }
    }
}

dependencies {
    implementation(project(":native-ui"))
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    testImplementation("junit:junit:4.13.2")
}
