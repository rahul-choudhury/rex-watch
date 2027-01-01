import java.time.Duration
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
}

/**
 * The release key lives outside the repository, in ~/.config/rex-watch/signing.properties
 * (or wherever REX_WATCH_SIGNING points). Without it, release builds come out unsigned.
 */
val signing = (System.getenv("REX_WATCH_SIGNING") ?: "${System.getProperty("user.home")}/.config/rex-watch/signing.properties")
    .let(::file).takeIf { it.isFile }?.let { f -> Properties().apply { f.inputStream().use(::load) } }

android {
    namespace = "dev.rahul.rexwatch"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "dev.rahul.rexwatch"
        minSdk = 33
        targetSdk = 36
        versionCode = 7
        versionName = "0.1.6"
    }
    signingConfigs {
        if (signing != null) create("release") {
            storeFile = file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true; isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (signing != null) signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { compose = true }
    // Screens render on the JVM (Robolectric native graphics, which has an arm64 Linux build).
    testOptions { unitTests { isIncludeAndroidResources = true } }
}

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.compose)
    implementation(libs.lifecycle.process)
    implementation(libs.androidx.core)
    implementation(libs.coroutines.android)
    implementation(libs.compose.ui.tooling.preview)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.rule)
    testImplementation(libs.compose.ui.test)
    debugImplementation(libs.compose.ui.test.manifest)
}

// A screenshot that waits on an endless animation hangs instead of failing; make it fail.
tasks.withType<Test>().configureEach {
    timeout.set(Duration.ofMinutes(4))
    // The live tests read these; a different server or session must run them again, not reuse a result.
    for (name in listOf("REX_TEST_URL", "REX_FILM_SESSION")) inputs.property(name, providers.environmentVariable(name).orElse(""))
}
