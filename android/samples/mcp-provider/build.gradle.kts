plugins { id("com.android.application") }

android {
    namespace = "app.smallthingz.mcp.sample"
    compileSdk = 37
    defaultConfig {
        applicationId = "app.smallthingz.mcp.sample"
        minSdk = 28
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }
    testOptions.unitTests.isIncludeAndroidResources = true
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":android-mcp-provider"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
}
