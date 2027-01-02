import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

if (file("google-services.json").exists()) {
    apply(plugin = libs.plugins.google.services.get().pluginId)
}

val localPropertiesFile = rootProject.layout.projectDirectory.file("local.properties")
val defaultUpdateManifestUrl =
    "https://raw.githubusercontent.com/RiskiJayaPutra/Mood-Music_on_our_Demand-/main/release-manifest.json"
val updateManifestUrl: String = providers.fileContents(localPropertiesFile).asText.map { text ->
    val props = Properties().apply { load(text.reader()) }
    props.getProperty("UPDATE_MANIFEST_URL", "").trim()
}.orElse("").map { configured ->
    configured.ifBlank { defaultUpdateManifestUrl }.replace("\"", "\\\"")
}.get()

val googleWebClientId: String = providers.fileContents(localPropertiesFile).asText.map { text ->
    val props = Properties().apply { load(text.reader()) }
    props.getProperty("GOOGLE_WEB_CLIENT_ID", "").trim().replace("\"", "\\\"")
}.orElse("").get()

val moodCloudApiUrl: String = providers.fileContents(localPropertiesFile).asText.map { text ->
    val props = Properties().apply { load(text.reader()) }
    props.getProperty("MOOD_CLOUD_API_URL", "").trim()
}.orElse("")
    .zip(providers.environmentVariable("MOOD_CLOUD_API_URL").orElse("")) { propVal, envVal ->
        propVal.ifBlank { envVal.trim() }
    }
    .map { raw ->
        raw.trim()
            .trimEnd('/')
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\r", "")
            .replace("\n", "")
    }
    .get()

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.mood.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.mood.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 27
        versionName = "6.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "UPDATE_MANIFEST_URL", "\"$updateManifestUrl\"")
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"$googleWebClientId\"")
        buildConfigField("String", "MOOD_CLOUD_API_URL", "\"$moodCloudApiUrl\"")
    }

    signingConfigs {
        val storeFilePath = keystoreProperties.getProperty("storeFile", "").trim()
        val storePasswordValue = keystoreProperties.getProperty("storePassword", "").trim()
        val keyAliasValue = keystoreProperties.getProperty("keyAlias", "").trim()
        val keyPasswordValue = keystoreProperties.getProperty("keyPassword", "").trim()
        val resolvedStoreFile = if (storeFilePath.isNotEmpty()) rootProject.file(storeFilePath) else null
        if (resolvedStoreFile != null && resolvedStoreFile.exists() &&
            storePasswordValue.isNotEmpty() && keyAliasValue.isNotEmpty() && keyPasswordValue.isNotEmpty()
        ) {
            create("release") {
                storeFile = resolvedStoreFile
                storePassword = storePasswordValue
                keyAlias = keyAliasValue
                keyPassword = keyPasswordValue
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/services/javax.script.ScriptEngineFactory"
        }
    }
}

kotlin {
    jvmToolchain(17)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// Prevent debug & release KSP tasks from racing on the same Room exported schema JSON file.
tasks.configureEach {
    if (name == "kspReleaseKotlin") {
        mustRunAfter("kspDebugKotlin")
    }
}

dependencies {
    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.window)
    implementation(libs.androidx.navigationevent)
    implementation(libs.androidx.navigationevent.compose)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.adaptive)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)

    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.datasource)
    implementation(libs.media3.database)
    implementation(libs.media3.exoplayer.workmanager)
    implementation(libs.media3.common)
    implementation(libs.work.runtime.ktx)

    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.datastore.preferences)

    val firebaseBom = platform(libs.firebase.bom)
    implementation(firebaseBom)
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)

    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.androidx.palette.ktx)
    implementation(libs.newpipe.extractor)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.mockk)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.room.testing)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)

    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.espresso.core)
}
