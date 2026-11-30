plugins { id("com.android.library") }

android {
    namespace = "app.smallthingz.mcp.provider"
    compileSdk = 37
    defaultConfig { minSdk = 28 }
    buildFeatures { aidl = true }
    testOptions.unitTests.isIncludeAndroidResources = true
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
}
