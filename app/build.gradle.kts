import com.android.build.api.variant.BuildConfigField
import groovy.json.JsonSlurper
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android) 
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// Signing credentials live in keystore.properties, which is gitignored and never committed.
// Without it the release build is simply unsigned, so a fresh clone still builds.
val keystoreProperties = Properties().apply {
    listOf(rootProject.file("keystore.properties"), rootProject.file("../keystore.properties"))
        .firstOrNull { it.exists() }
        ?.inputStream()
        ?.use { load(it) }
}

/**
 * What connected phones pass their sealed messages through. Nothing but the released app may use the
 * released app's, so a test can't reach anyone's ledger.
 */
val testRelay = "https://relay-dev.merapaisa.workers.dev"

/**
 * The Firebase project's settings file, as its console gives it. Nothing in it is secret, but it is about one
 * project, so it stays out of git. An app built without it can't be woken, and looks for what is new by itself.
 */
val firebaseSettings = rootProject.file("local-files/google-services.json")

/** What Firebase calls the app [id], as build config fields. All of them are empty where it doesn't know it. */
fun firebaseFields(id: String): Map<String, String> {
    val all = if (firebaseSettings.exists()) JsonSlurper().parse(firebaseSettings) as Map<*, *> else emptyMap<String, Any>()
    fun Any?.at(vararg path: String) = path.fold(this) { it, key -> (it as? Map<*, *>)?.get(key) }
    val client = (all["client"] as? List<*>).orEmpty().firstOrNull { it.at("client_info", "android_client_info", "package_name") == id }
    val key = (client.at("api_key") as? List<*>)?.firstOrNull().at("current_key")
    val found = mapOf(
        "FIREBASE_APP" to client.at("client_info", "mobilesdk_app_id"), "FIREBASE_KEY" to key,
        "FIREBASE_PROJECT" to all.at("project_info", "project_id"), "FIREBASE_SENDER" to all.at("project_info", "project_number")
    )
    return found.mapValues { (_, value) -> if (found.values.all { it is String }) value as String else "" }
}

android {
    namespace = "com.kg.merapaisa"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.kg.merapaisa"
        minSdk = 24
        targetSdk = 36
        versionCode = 28
        versionName = "4.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (keystoreProperties.getProperty("storeFile") != null) {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // Debug builds install alongside the real app rather than colliding with it.
            // Same package name with a different signing key would force an uninstall to
            // resolve, and uninstalling is what deletes the ledger.
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            buildConfigField("String", "RELAY", "\"$testRelay\"")
            // Each build opens only its own links, so a link made while testing never reaches a real ledger.
            buildConfigField("String", "PAIR_LINK", "\"merapaisa-debug://pair#\"")
        }
        release {
            signingConfig = signingConfigs.findByName("release")
            // Shrink and obfuscate: the icon and Compose libraries pull in far more than
            // this app uses, and nothing here relies on reflection over its own classes.
            isMinifyEnabled = true
            isShrinkResources = true
            buildConfigField("String", "RELAY", "\"https://relay.merapaisa.workers.dev\"")
            buildConfigField("String", "PAIR_LINK", "\"https://parth-kg.github.io/MeraPaisa/p#\"")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        // The release build's code, shrunk by the same R8 rules, under its own package and the
        // debug key, so it installs beside the release app and can be opened on a phone that
        // holds a real ledger without touching it. Nothing shipped is ever checked otherwise:
        // the release APK itself is never installed there. Its updater refuses the published
        // APK, whose certificate is not its own.
        create("check") {
            initWith(getByName("release"))
            applicationIdSuffix = ".check"
            versionNameSuffix = "-check"
            buildConfigField("String", "RELAY", "\"$testRelay\"")
            buildConfigField("String", "PAIR_LINK", "\"merapaisa-check://pair#\"")
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
        // The auto-backup worker stamps each file with the version that wrote it, so a restore
        // can say what it came from.
        buildConfig = true
    }

    // Exported Room schemas are the baseline every migration test validates against.
    sourceSets {
        getByName("androidTest").assets.srcDir("$projectDir/schemas")
        // The simulated phones run over memory here and over the real database on a device.
        getByName("test").java.srcDir("src/sharedTest/java")
        getByName("androidTest").java.srcDir("src/sharedTest/java")
    }
}

androidComponents {
    onVariants { variant ->
        firebaseFields(variant.applicationId.get()).forEach { (name, value) ->
            variant.buildConfigFields?.put(name, BuildConfigField("String", "\"$value\"", null))
        }
    }
}

// A signed release that nothing can wake would look right and be quiet.
if (keystoreProperties.getProperty("storeFile") != null) {
    val known = firebaseFields("com.kg.merapaisa").getValue("FIREBASE_APP").isNotEmpty()
    tasks.matching { it.name == "generateReleaseBuildConfig" }.configureEach {
        doFirst { check(known) { "local-files/google-services.json is missing, or doesn't have com.kg.merapaisa in it" } }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    // Core
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.datastore.preferences)
    // Declared rather than newly added: Glance already brings this in for the widget. Pinning it
    // keeps the scheduled backup on a version that cannot drift underneath us.
    implementation(libs.androidx.work.runtime.ktx)

    // Compose
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // Lifecycle + ViewModel
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    // Room
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Glance (Widget)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)

    // Coil (image loading)
    implementation(libs.coil.compose)

    // Connecting two phones. Neither does anything until someone connects: no keys are made, and
    // Firebase is started from code, not by itself (see the manifest). There is no google-services
    // plugin, whose job is to make Firebase start with the app.
    implementation(libs.tink.android)
    implementation(libs.firebase.messaging)

    // Testing
    testImplementation(libs.junit)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.room.testing)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
