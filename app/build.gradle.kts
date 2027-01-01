import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Version is read from version.properties (gitignored, bumped by the
// release tooling) so release bumps don't dirty the tracked
// build.gradle.kts.
val versionProps = Properties().apply {
    val f = rootProject.file("version.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}


android {
    namespace = "com.connor.notes"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.connor.notes"
        // 24 = Android 7.0 (the oldest fleet tablet). java.time usage
        // below is made API-24-safe by core library desugaring (see
        // compileOptions), NOT by rewriting call sites.
        minSdk = 24
        targetSdk = 35
        versionCode = (versionProps.getProperty("versionCode") ?: "1").toInt()
        versionName = versionProps.getProperty("versionName") ?: "1.0"
        vectorDrawables { useSupportLibrary = true }

        // All server settings (sync, attachment upload, send-to-agent) are
        // user-entered on device and Keystore-encrypted at rest; sync stays
        // off and both features stay hidden until the user fills them in.
        // Nothing is baked into the build.
        // E2E builds (-Papp.e2e=true, set by scripts/android-e2e) carry the
        // debug-only test hooks + scroll trace (BuildConfig.E2E and the
        // src/debug manifest's enabled placeholders: the insert-driver
        // service, the agenda pass and the sync gate receivers): the
        // phone-shipped build type IS the debug type, so "debug" alone
        // doesn't keep e2e machinery out of the APK.
        val e2eBuild = providers.gradleProperty("app.e2e").isPresent
        buildConfigField("boolean", "E2E", "$e2eBuild")
        manifestPlaceholders["e2eInsertDriverEnabled"] = "$e2eBuild"
        manifestPlaceholders["e2eAgendaTestEnabled"] = "$e2eBuild"
        // Content hash of the app source, passed by the release tooling as
        // -Papp.sourceHash. Baked into the APK so the release script can
        // verify the built APK matches the source it was invoked against.
        // Defaults to "dev" for normal local builds.
        buildConfigField(
            "String",
            "SOURCE_HASH",
            "\"SRCHASH:" + providers.gradleProperty("app.sourceHash").getOrElse("dev") + "\""
        )
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    sourceSets {
        getByName("main") {
            java.srcDirs("src/main/kotlin")
        }
        getByName("test") {
            java.srcDirs("src/test/kotlin")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // java.time (QuickNote/TaskNote filename stamps, DailyNote,
        // CouchClient/Telemetry Instants) on minSdk 24: desugar the JDK
        // APIs down to the minSdk instead of Calendar/SimpleDateFormat
        // rewrites. desugar_jdk_libs 2.1.x needs AGP 8.4+; this repo is
        // on 8.7.3.
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures { compose = true; buildConfig = true }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
    // JVM unit tests: android.util.Log etc. return defaults instead of
    // throwing, and the REAL org.json artifact shadows the android.jar stub
    // so CouchClient's JSON parsing is exercisable without an emulator
    // (CouchSyncTombstoneTest drives the tombstone guards against a fake
    // OkHttp interceptor).
    testOptions {
        unitTests.isReturnDefaultValues = true
        // Robolectric (settings import: DataStore writes + the import
        // section UI) needs the resources on the JVM.
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    // Core library desugaring (java.time et al. on minSdk 24).
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    // Navigation
    implementation("androidx.navigation:navigation-compose:2.8.5")

    // Preferences persistence
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // HTTP client (CouchDB sync)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Modern TLS engine for the API 24 floor (net/Tls.kt): the Android 7.0
    // platform stack cannot negotiate current certificates' key exchange
    // and signature algorithms. minSdk 21.
    implementation("org.conscrypt:conscrypt-android:2.10.0")

    // Serialization (sync state, remembered files)
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    // WorkManager (background sync)
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    // Image loading (remote image links in org docs)
    implementation("io.coil-kt:coil-compose:2.7.0")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    // Modus palette contrast tests use Compose Color on the JVM.
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-graphics")
    // Real org.json for JVM tests (the android.jar stub throws/returns nulls).
    testImplementation("org.json:json:20240303")
    // Settings import: DataStore + the import section under Robolectric
    // (rung 1), and the Compose test drives for the section's states.
    testImplementation("org.robolectric:robolectric:4.15.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// The Conscrypt engine ships Android-only native libraries; on the JVM
// unit-test classpath its mere presence makes Robolectric install the
// provider, which then dies on the missing .so. Unit tests run TLS on
// the JVM's own stack instead; the shipped APK keeps Conscrypt.
configurations.matching { it.name.contains("UnitTest") }.all {
    exclude(group = "org.conscrypt", module = "conscrypt-android")
}
