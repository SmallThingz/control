import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.OutputDirectory
import org.gradle.work.DisableCachingByDefault
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins { id("com.android.application") }

abstract class BuildPhoneBridgeTask : Exec() {
    @get:OutputDirectory abstract val jniDirectory: DirectoryProperty
}

@DisableCachingByDefault(because = "Consumes a private release credential")
abstract class BundleReleaseController : DefaultTask() {
    @get:Internal abstract val bearerFile: RegularFileProperty
    @get:OutputDirectory abstract val assetDirectory: DirectoryProperty

    @TaskAction fun bundle() {
        val bearer = bearerFile.get().asFile.readBytes()
        try {
            require(bearer.size == 64 && bearer.all { it.toInt() in 48..57 || it.toInt() in 97..102 }) {
                "Expected a 64-character lowercase hexadecimal RC bearer file."
            }
            assetDirectory.file("rc32-controller").get().asFile.apply {
                parentFile.mkdirs()
                writeBytes(bearer)
            }
        } finally {
            bearer.fill(0)
        }
    }
}

val rcVersionCode = 33
android {
    namespace = "dev.aicore.app"
    compileSdk = 37
    buildToolsVersion = "37.0.0"
    ndkVersion = "29.0.14206865"
    defaultConfig {
        applicationId = "app.smallthingz.rc"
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

providers.gradleProperty("rcReleaseBootstrapFile").orNull?.let { path ->
    check(!gradle.startParameter.isBuildCacheEnabled && !gradle.startParameter.isConfigurationCacheRequested) {
        "Use --no-build-cache and --no-configuration-cache when bundling a private release credential."
    }
    val bundleController = tasks.register<BundleReleaseController>("bundleReleaseController") {
        bearerFile.set(layout.projectDirectory.file(path))
        assetDirectory.set(layout.buildDirectory.dir("generated/release-controller/assets"))
        doNotTrackState("Keep the release credential out of build caches.")
    }
    androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(bundleController) { it.assetDirectory }
    }
}

dependencies {
    implementation(project(":native-ui"))
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    testImplementation("junit:junit:4.13.2")
}
