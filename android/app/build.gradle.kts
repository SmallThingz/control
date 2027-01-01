import com.android.build.api.artifact.SingleArtifact
import java.nio.file.FileSystems
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.PosixFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.util.zip.ZipFile
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
}

abstract class PackageAndroidClients : Exec() {
    @get:OutputDirectory abstract val jniDirectory: DirectoryProperty
    @get:OutputDirectory abstract val licenseDirectory: DirectoryProperty
}

@DisableCachingByDefault(because = "Checks the assembled release APK without creating an artifact")
abstract class VerifyReleaseTunnelApk : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val apkDirectory: DirectoryProperty

    @TaskAction fun verify() {
        val apks = apkDirectory.get().asFile.walkTopDown()
            .filter { it.isFile && it.extension == "apk" }.toList()
        check(apks.isNotEmpty()) { "No release APK was produced for tunnel payload verification." }
        val required = listOf(
            "lib/arm64-v8a/librc_openai_tunnel.so",
            "lib/arm64-v8a/librc_cloudflared.so",
            "lib/arm64-v8a/librc_tunnel_launcher.so",
            "assets/openai-tunnel-LICENSE.txt",
            "assets/openai-tunnel-NOTICE.txt",
            "assets/cloudflared-LICENSE.txt",
            "assets/cloudflared-THIRD-PARTY-NOTICES.txt",
            "assets/extension-manager/manager.html",
            "assets/extension-manager/manager.js",
            "assets/extension-manager/manager-notes.js",
            "assets/extension-manager/android-manager.js",
            "assets/extension-manager/editor.js",
            "assets/extension-manager/vendor/editor/bundle.js",
        )
        for (apk in apks) {
            ZipFile(apk).use { archive ->
                val missing = required.filter { (archive.getEntry(it)?.size ?: 0) <= 0 }
                check(missing.isEmpty()) { "${apk.name} is missing required Android files: ${missing.joinToString()}." }
                check(archive.getEntry("assets/control-mcp") == null &&
                    archive.getEntry("assets/control-chatgpt-tunnel") == null) {
                    "${apk.name} contains a private credential asset."
                }
            }
        }
    }
}

abstract class BuildPhoneBridgeTask : Exec() {
    @get:OutputDirectory abstract val jniDirectory: DirectoryProperty
}

@DisableCachingByDefault(because = "Contains a private tunnel credential")
abstract class PackagePrivateChatGptTunnel : DefaultTask() {
    @get:Internal abstract val credentialFile: RegularFileProperty
    @get:OutputDirectory abstract val assetDirectory: DirectoryProperty

    @TaskAction fun bundle() {
        val input = credentialFile.get().asFile.toPath()
        val attributes = Files.readAttributes(input, PosixFileAttributes::class.java, NOFOLLOW_LINKS)
        val mode = PosixFilePermissions.fromString("rw-------")
        require(attributes.isRegularFile && attributes.owner() == Files.getOwner(input.parent) &&
            attributes.permissions() == mode) { "Expected an owned, non-symlink mode 0600 tunnel record." }
        val bytes = Files.newInputStream(input, NOFOLLOW_LINKS).use { it.readNBytes(8193) }
        try {
            require(bytes.size in 1..8192 && bytes.all { it.toInt() == 10 || it.toInt() in 33..126 }) {
                "Invalid private ChatGPT tunnel record."
            }
            val fields = bytes.toString(Charsets.US_ASCII).removeSuffix("\n").split('\n')
            require(fields.size in 2..3 && fields[0].matches(Regex("tunnel_[A-Za-z0-9_-]{1,240}")) &&
                fields[1].matches(Regex("[A-Za-z0-9_-]{1,4096}")) &&
                (fields.size == 2 || fields[2].matches(Regex("[A-Za-z0-9_-]{1,256}")))) {
                "Invalid private ChatGPT tunnel record."
            }
            val directory = Files.createDirectories(assetDirectory.get().asFile.toPath())
            val asset = directory.resolve("control-chatgpt-tunnel")
            Files.list(directory).use { entries ->
                require(entries.allMatch { it == asset && Files.isRegularFile(it, NOFOLLOW_LINKS) }) {
                    "The private tunnel asset directory contains unexpected files."
                }
            }
            val staged = Files.createTempFile(directory.parent, "tunnel-", ".tmp", PosixFilePermissions.asFileAttribute(mode))
            try {
                Files.write(staged, bytes)
                Files.move(staged, asset, ATOMIC_MOVE, REPLACE_EXISTING)
            } finally { Files.deleteIfExists(staged) }
        } finally { bytes.fill(0) }
    }
}

for (legacyProperty in listOf("rcReleaseBootstrapFile", "rcChatGptTunnelFile")) {
    check(!providers.gradleProperty(legacyProperty).isPresent) {
        "$legacyProperty is no longer supported. Enter credentials in control Settings after installing."
    }
}

val rcVersionCode = 48
val openAiBundle = providers.gradleProperty("rcOpenAiRuntimeBundle").orNull?.let(::file)
val cloudflareBundle = providers.gradleProperty("rcCloudflareRuntimeBundle").orNull?.let(::file)
val privateChatGptFile = providers.gradleProperty("rcPrivateChatGptTunnelFile").orNull?.let { path ->
    check(openAiBundle != null) { "The private ChatGPT record requires the Android OpenAI runtime bundle." }
    check(!gradle.startParameter.isBuildCacheEnabled && !gradle.startParameter.isConfigurationCacheRequested) {
        "Use --no-build-cache and --no-configuration-cache for private QA builds."
    }
    val record = rootProject.file(path).toPath().normalize()
    val directory = record.parent.toRealPath()
    val ignored = rootProject.projectDir.toPath().toRealPath().resolve(".tmp")
    val owner = FileSystems.getDefault().userPrincipalLookupService.lookupPrincipalByName(System.getProperty("user.name"))
    check(ignored.toRealPath() == ignored && directory.startsWith(ignored) && directory != ignored &&
        Files.getOwner(directory) == owner &&
        Files.getPosixFilePermissions(directory) == PosixFilePermissions.fromString("rwx------")) {
        "Keep the private ChatGPT record in an owned mode 0700 subdirectory of .tmp."
    }
    val privateBuild = directory.resolve("app-build")
    check(!Files.isSymbolicLink(privateBuild)) { "The private QA build directory must not be a symlink." }
    layout.buildDirectory.set(privateBuild.toFile())
    directory.resolve(record.fileName).toFile()
}

val rcUiQaInstrumentation = providers.gradleProperty("rcUiQaInstrumentation")
    .map { it.toBooleanStrict() }.getOrElse(false)
val rcUiQaRunner = providers.gradleProperty("rcUiQaRunner")
check(rcUiQaInstrumentation || !rcUiQaRunner.isPresent) {
    "rcUiQaRunner requires -PrcUiQaInstrumentation=true."
}
val rcUiQaRunnerClass = when (rcUiQaRunner.getOrElse("private")) {
    "private" -> "dev.aicore.app.phone.qa.ControlPrivateDisplayRunner"
    "physical" -> "dev.aicore.app.phone.qa.ControlPhysicalRunner"
    else -> error("rcUiQaRunner must be exactly private or physical.")
}

android {
    sourceSets.getByName("main").assets.srcDir("../../extension/shared")
    namespace = "dev.aicore.app"
    lint { baseline = file("lint-ui-ownership-baseline.xml") }
    compileSdk = 37
    buildToolsVersion = "37.0.0"
    ndkVersion = "29.0.14206865"
    defaultConfig {
        applicationId = "app.smallthingz.control"
        minSdk = 28
        targetSdk = 37
        versionCode = rcVersionCode
        versionName = "0.1.0"
        if (rcUiQaInstrumentation) {
            testApplicationId = "app.smallthingz.control.uiqa.cloud.test"
            testInstrumentationRunner = rcUiQaRunnerClass
        }
        buildConfigField("boolean", "PRIVATE_CHATGPT_BOOTSTRAP", "false")
        buildConfigField("int", "PHONE_PAIR_PORT", "8765")
        buildConfigField("int", "PHONE_MCP_PORT", "8766")
        ndk { abiFilters += "arm64-v8a" }
    }
    // Preserve the normal debug test model unless root explicitly selects isolated app instrumentation.
    if (rcUiQaInstrumentation) testBuildType = "uiQa"
    buildFeatures {
        buildConfig = true
        aidl = true
    }
    testOptions {
        // Robolectric Activity tests resolve the app's real manifest and resources.
        unitTests.isIncludeAndroidResources = true
    }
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
        create("diagnostic") {
            initWith(getByName("debug"))
            matchingFallbacks += listOf("debug")
            applicationIdSuffix = ".diagnostic"
            versionNameSuffix = "-diagnostic"
            buildConfigField("int", "PHONE_PAIR_PORT", "28765")
            buildConfigField("int", "PHONE_MCP_PORT", "28766")
        }
        // This variant inherits only release; privateQa's generated assets are never a source.
        create("uiQa") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
            applicationIdSuffix = ".uiqa.cloud"
            versionNameSuffix = "-uiqa.cloud"
            isDebuggable = false
            proguardFiles("qa-app-proguard-rules.pro")
            testProguardFiles("qa-test-proguard-rules.pro")
            buildConfigField("boolean", "PRIVATE_CHATGPT_BOOTSTRAP", "false")
            buildConfigField("int", "PHONE_PAIR_PORT", "18765")
            buildConfigField("int", "PHONE_MCP_PORT", "18766")
        }
        if (privateChatGptFile != null) create("privateQa") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
            buildConfigField("boolean", "PRIVATE_CHATGPT_BOOTSTRAP", "true")
        }
    }
    // Helpers and tunnel executables run from Android’s immutable native library directory.
    packaging.jniLibs.useLegacyPackaging = true
    packaging.jniLibs.keepDebugSymbols += setOf("**/librc_files.so", "**/librc_run.so")
    if (openAiBundle != null || cloudflareBundle != null) {
        packaging.jniLibs.keepDebugSymbols += setOf("**/librc_openai_tunnel.so", "**/librc_cloudflared.so", "**/librc_tunnel_launcher.so")
    }
    packaging.resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1")
}
kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }

androidComponents.beforeVariants(androidComponents.selector().all()) { variant ->
    // Never generate an instrumentation APK targeting the ordinary app package.
    variant.enableAndroidTest = rcUiQaInstrumentation && variant.buildType == "uiQa"
}

val buildPhoneBridge = tasks.register<BuildPhoneBridgeTask>("buildPhoneBridge") {
    group = "build"
    description = "Build RC's independent ARM64 native bridge."
    val crate = rootProject.layout.projectDirectory.dir("native/bridge")
    val destination = layout.buildDirectory.dir("generated/phone-bridge/jniLibs")
    jniDirectory.set(destination)
    inputs.files(rootProject.fileTree("../core") { include("Cargo.toml", "src/**/*.rs") }, rootProject.file("../extension/control-client.js"))
    inputs.files(crate.asFileTree.matching {
        include("Cargo.toml", "Cargo.lock", "build.rs", "src/**/*.rs", "src/**/*.md", "src/memory/LICENSE", "build-android.sh")
        include("src/oauth_attended_continue.js")
    }).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("ndkVersion", android.ndkVersion.orEmpty())
    val ndk = androidComponents.sdkComponents.ndkDirectory
    commandLine("sh", crate.file("build-android.sh").asFile.absolutePath,
        destination.get().asFile.absolutePath, ndk.get().asFile.absolutePath)
}
// Reuse the extension's exact manager and pinned CodeMirror bundle. Keep browser-only
// dependencies out of the APK and generated JavaScript out of the source tree.
val managerVendor = layout.buildDirectory.dir("generated/manager-vendor")
val buildManagerEditor = tasks.register<Exec>("buildManagerEditor") {
    workingDir(rootProject.file(".."))
    inputs.files(listOf("package.json", "bun.lock", "extension/editor.js",
        "extension/build-tools/build-vendor.mjs", "extension/build-tools/transpiler-entry.js")
        .map { rootProject.file("../" + it) })
    outputs.dir(managerVendor)
    environment("CONTROL_KOKORO", "0")
    commandLine("bun", "extension/build-tools/build-vendor.mjs", managerVendor.get().asFile.absolutePath)
}

abstract class PackageManagerAssets : Sync() {
    @get:OutputDirectory abstract val assetsDirectory: DirectoryProperty
}
val packageManagerAssets = tasks.register<PackageManagerAssets>("packageManagerAssets") {
    dependsOn(buildManagerEditor)
    assetsDirectory.set(layout.buildDirectory.dir("generated/manager-assets"))
    into(assetsDirectory)
    into("extension-manager") {
        from(rootProject.file("../extension")) {
            include("manager.html", "manager.js", "manager-notes.js", "manager.css", "manager-rail-motion.css", "icon.svg",
                "bridge-ui.css", "platform.js", "platform.css", "editor.css", "storage-inspector.js",
                "storage-inspector.css", "backup-zip.js", "userscript-format.js", "userscript-ui.css",
                "userscript-ui-host.js", "userscript-ui-sandbox.html", "userscript-ui-sandbox.js", "popup.css")
            filteringCharset = "UTF-8"
            filesMatching("manager.html") {
                filter { line: String -> line.replace("icon32.png", "icon.svg")
                    .replace("</head>", """<link rel="stylesheet" href="android-manager.css"><script src="android-manager.js"></script></head>""") }
            }
            // Both extension import layouts use the Android read-only editor facade.
            filesMatching("manager.js") {
                filter { line: String -> line.replace("from './vendor/editor/index.js'", "from './editor.js'")
                    .replace("'helpers.ts'", "'helpers.js'") }
            }
        }
        from(managerVendor.map { it.dir("editor") }) {
            into("vendor/editor")
            include("index.js", "LICENSES.txt")
            rename("index.js", "bundle.js")
        }
    }
}
androidComponents.onVariants(androidComponents.selector().all()) { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(packageManagerAssets) { it.assetsDirectory }
    variant.sources.jniLibs?.addGeneratedSourceDirectory(buildPhoneBridge) { it.jniDirectory }
}

fun registerAndroidClientPackaging(taskName: String, outputName: String, requireBoth: Boolean) =
    tasks.register<PackageAndroidClients>(taskName) {
        val tunnel = rootProject.layout.projectDirectory.dir("tunnel")
        jniDirectory.set(layout.buildDirectory.dir("generated/tunnel-clients/$outputName/jni"))
        licenseDirectory.set(layout.buildDirectory.dir("generated/tunnel-clients/$outputName/licenses"))
        inputs.files(tunnel.file("package-android-clients.sh"), tunnel.file("launch-on-android.c"))
        inputs.property("ndkVersion", android.ndkVersion.orEmpty())
        openAiBundle?.let { inputs.dir(it) }
        cloudflareBundle?.let { inputs.dir(it) }
        val bundlesPresent = openAiBundle != null && cloudflareBundle != null
        if (requireBoth) doFirst {
            check(bundlesPresent) {
                "Release requires both Android tunnel bundles. Pass -PrcOpenAiRuntimeBundle=<directory> " +
                    "and -PrcCloudflareRuntimeBundle=<directory>. See tunnel/README.md."
            }
        }
        val ndk = androidComponents.sdkComponents.ndkDirectory
        commandLine("sh", tunnel.file("package-android-clients.sh").asFile.absolutePath,
            jniDirectory.get().asFile.absolutePath, licenseDirectory.get().asFile.absolutePath,
            ndk.get().asFile.absolutePath, openAiBundle?.absolutePath.orEmpty(), cloudflareBundle?.absolutePath.orEmpty())
    }

val releaseClients = registerAndroidClientPackaging("packageAndroidTunnelClients", "release", requireBoth = true)
androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(releaseClients) { it.jniDirectory }
    variant.sources.assets?.addGeneratedSourceDirectory(releaseClients) { it.licenseDirectory }
    val verifyReleaseTunnelApk = tasks.register<VerifyReleaseTunnelApk>("verifyReleaseTunnelApk") {
        apkDirectory.set(variant.artifacts.get(SingleArtifact.APK))
    }
    tasks.matching { it.name == "assembleRelease" }.configureEach { dependsOn(verifyReleaseTunnelApk) }
}

if (privateChatGptFile != null) {
    val privateClients = registerAndroidClientPackaging(
        "packagePrivateQaAndroidTunnelClients", "private-qa", requireBoth = false,
    )
    androidComponents.onVariants(androidComponents.selector().withBuildType("privateQa")) { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(privateClients) { it.jniDirectory }
        variant.sources.assets?.addGeneratedSourceDirectory(privateClients) { it.licenseDirectory }
    }
}

if (privateChatGptFile != null) {
    val privateTunnel = tasks.register<PackagePrivateChatGptTunnel>("packagePrivateChatGptTunnel") {
        credentialFile.set(privateChatGptFile)
        assetDirectory.set(layout.buildDirectory.dir("generated/private-chatgpt/assets"))
        doNotTrackState("Keep private tunnel credentials out of build caches.")
    }
    androidComponents.onVariants(androidComponents.selector().withBuildType("privateQa")) { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(privateTunnel) { it.assetDirectory }
    }
}

// Both standalone variants use the credential-free release clients.
for ((type, suffix) in listOf("uiQa" to "UiQa", "diagnostic" to "Diagnostic")) {
    androidComponents.onVariants(androidComponents.selector().withBuildType(type)) { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(releaseClients) { it.jniDirectory }
        variant.sources.assets?.addGeneratedSourceDirectory(releaseClients) { it.licenseDirectory }
        val verifyTunnelApk = tasks.register<VerifyReleaseTunnelApk>("verify${suffix}TunnelApk") {
            apkDirectory.set(variant.artifacts.get(SingleArtifact.APK))
        }
        tasks.matching { it.name == "assemble$suffix" }.configureEach { dependsOn(verifyTunnelApk) }
    }
}

// One shared Java-only installed MySync client AAR. The provider remains a
// separately installed app; no per-app native copy or legacy fallback.
val mysyncClientAar=providers.gradleProperty("mysyncClientAar")
    .orElse(providers.environmentVariable("MYSYNC_CLIENT_AAR"))
    .orElse(providers.provider { error("Set -PmysyncClientAar to the shared MySync client AAR (or MYSYNC_CLIENT_AAR).") })
val mysyncClientSha=providers.gradleProperty("mysyncClientAarSha256")
    .orElse(providers.environmentVariable("MYSYNC_CLIENT_AAR_SHA256"))
    .orElse(providers.provider { error("Set -PmysyncClientAarSha256 to the expected shared client AAR SHA-256.") })
val mysyncClientFile=mysyncClientAar.zip(mysyncClientSha) { path, expected -> file(path).also { artifact ->
    require(artifact.isFile) { "MySync client AAR not found: $path" }
    require(expected.matches(Regex("[0-9a-f]{64}"))) { "Invalid shared MySync client AAR SHA-256." }
    val digest=MessageDigest.getInstance("SHA-256")
    artifact.inputStream().use { input -> val bytes=ByteArray(16384); while(true) { val count=input.read(bytes); if(count<0) break; digest.update(bytes,0,count) } }
    check(digest.digest().joinToString("") { "%02x".format(it) }==expected) { "Shared MySync client AAR SHA-256 mismatch." }
} }
dependencies {
    implementation(files(mysyncClientFile))
    lintChecks(project(":ui-ownership-lint"))
    implementation(project(":native-ui"))
    implementation(project(":android-mcp-provider"))
    implementation(project(":injector-plugins"))
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.webkit:webkit:1.18.0")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    // Android Intent and AtomicFile fixtures only; not packaged or used by production.
    testImplementation("org.robolectric:robolectric:4.16.1")
}
