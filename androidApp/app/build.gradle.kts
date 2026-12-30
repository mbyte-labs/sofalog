import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// The TMDB key (SPEC D-047): `tmdb.apiKey` in the gitignored local.properties, then the
// SOFALOG_TMDB_API_KEY environment variable — neither committed — then the committed public key in
// gradle.properties, which is what a build from source alone (F-Droid) gets. A build with none
// still works; the app asks for the user's own key wherever it would call TMDB.
val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use(::load)
}

fun secret(property: String, env: String): String =
    (localProps.getProperty(property) ?: System.getenv(env) ?: "").trim()

val tmdbApiKey: String = secret("tmdb.apiKey", "SOFALOG_TMDB_API_KEY")
    .ifEmpty { providers.gradleProperty("sofalog.publicTmdbApiKey").getOrElse("").trim() }

// The release keystore, likewise never committed: four `release.*` entries in local.properties,
// or the SOFALOG_KEYSTORE_* environment variables. It signs the GitHub APK and is the upload key
// on Google Play; Play re-signs with its own app signing key, so a Play install and a GitHub install
// cannot update each other. Without a keystore the release build is left unsigned rather than
// failing — debug builds never need one.
val releaseStoreFile: String = secret("release.storeFile", "SOFALOG_KEYSTORE_FILE")
val releaseStorePassword: String = secret("release.storePassword", "SOFALOG_KEYSTORE_PASSWORD")
val releaseKeyAlias: String = secret("release.keyAlias", "SOFALOG_KEYSTORE_KEY_ALIAS")
val releaseKeyPassword: String = secret("release.keyPassword", "SOFALOG_KEYSTORE_KEY_PASSWORD")
val hasReleaseKeystore: Boolean = releaseStoreFile.isNotEmpty()

android {
    namespace = "ro.mbyte.sofalog"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "ro.sofalog"
        minSdk = 31
        targetSdk = 37
        versionCode = 10
        versionName = "1.5.0"

        buildConfigField("String", "TMDB_API_KEY", "\"$tmdbApiKey\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    // Two builds of one app (SPEC D-049). `foss` is the plain APK and what a build from source
    // (F-Droid) gets: it must never depend on a Google service. `play` is the bundle for Google
    // Play: the Play Billing Library, as `playImplementation`, is the one Google dependency it may
    // have, and no other Google service goes into either flavor. What
    // differs between them lives in `src/foss` and `src/play` under the same class names.
    flavorDimensions += "distribution"
    productFlavors {
        create("foss") { dimension = "distribution" }
        create("play") { dimension = "distribution" }
    }

    buildTypes {
        release {
            if (hasReleaseKeystore) signingConfig = signingConfigs.getByName("release")
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    // The one Google dependency, and only in the Google Play build (SPEC D-049).
    "playImplementation"(libs.play.billing)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}