import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Version is read from version.properties (gitignored, bumped by
// scripts/bin/android-release) so release bumps don't dirty the tracked
// build.gradle.kts. See configs/agents/skills/android-build-files.
val versionProps = Properties().apply {
    val f = rootProject.file("version.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}


apply(from = rootProject.file("../forge-secrets.gradle"))

fun forgeSecret(property: String, extract: String): String =
    (extra["forgeSecretLiteral"] as groovy.lang.Closure<*>).call(property, extract) as String


android {
    namespace = "com.connor.notes"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.connor.notes"
        minSdk = 26
        targetSdk = 35
        versionCode = (versionProps.getProperty("versionCode") ?: "1").toInt()
        versionName = versionProps.getProperty("versionName") ?: "1.0"
        vectorDrawables { useSupportLibrary = true }

        // CouchDB sync credentials — same `notes` database as the the desktop sync daemon
        // daemon. Password is sops couchdb/adminPassword, baked in at build time.
        buildConfigField("String", "COUCH_URL", "\"https://db.example.com\"")
        // e2e builds (-Papp.e2e=true, set by scripts/android-e2e) point at the
        // scratch `notes-e2e` database so scenarios can exercise real sync
        // without touching production notes; -Papp.couchDb overrides. The
        // release/default build stays on "notes". The same flag gates the
        // debug-only test hooks + scroll trace (BuildConfig.E2E and the src/debug
        // manifest's enabled placeholders: the insert-driver service, the
        // agenda pass and the sync gate receivers): the phone-shipped build
        // type IS the debug type, so "debug" alone doesn't keep e2e
        // machinery out of the APK.
        val e2eBuild = providers.gradleProperty("app.e2e").isPresent
        val couchDb = providers.gradleProperty("app.couchDb")
            .orElse(providers.gradleProperty("app.e2e").map { "notes-e2e" })
            .getOrElse("notes")
        buildConfigField("boolean", "E2E", "$e2eBuild")
        manifestPlaceholders["e2eInsertDriverEnabled"] = "$e2eBuild"
        manifestPlaceholders["e2eAgendaTestEnabled"] = "$e2eBuild"
        buildConfigField("String", "COUCH_DB", "\"$couchDb\"")
        buildConfigField("String", "COUCH_USER", "\"connor\"")
        buildConfigField(
            "String",
            "COUCH_PASSWORD",
            forgeSecret("couchPassword", """["couchdb"]["adminPassword"]""")
        )
        buildConfigField("String", "COUCH_DEVICE", "\"phone-1\"")
        // S2 attachment uploads (editor "attach image" → files.example.com).
        // ATTACH_KEY is the API master key (sops api/serverKey), not the
        // low-privilege s2 token. The server names the file
        // <yymmdd>-<slug>.<32-hex-token>.<ext> at the s2 root — the URL's
        // token is the only secret on the file itself (no auth on s2).
        buildConfigField(
            "String",
            "ATTACH_URL",
            "\"https://the configured upload endpoint\""
        )
        buildConfigField(
            "String",
            "ATTACH_KEY",
            forgeSecret("apiServerKey", """["api"]["serverKey"]""")
        )
        // Send to Agent (snowflake button): POST to the configured agent endpoint on the api
        // app, dedicated low-privilege token (sops api/agentSendToken),
        // same pattern as the example voice token in the proxy app.
        buildConfigField(
            "String",
            "AGENT_SEND_URL",
            "\"https://agent.example.com\""
        )
        buildConfigField(
            "String",
            "AGENT_SEND_TOKEN",
            forgeSecret("agentSendToken", """["api"]["agentSendToken"]""")
        )
        // Content hash of the app source, passed by scripts/android-release as
        // -Papp.sourceHash. Baked into the APK so the release script can verify
        // the built APK matches the source it was invoked against (see
        // read_apk_source_hash). Defaults to "dev" for normal local builds.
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
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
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
}
