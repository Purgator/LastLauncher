import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "fr.arichard.lastlauncher"
    compileSdk = 34

    defaultConfig {
        applicationId = "fr.arichard.lastlauncher"
        minSdk = 26
        targetSdk = 34
        versionCode = 56
        versionName = "1.33.1"
    }

    // Optional release signing: reads keystore.properties at the repo root when present.
    val keystoreProps = rootProject.file("keystore.properties")
    if (keystoreProps.isFile) {
        val props = Properties().apply { keystoreProps.inputStream().use { load(it) } }
        signingConfigs {
            create("release") {
                storeFile = rootProject.file(props.getProperty("storeFile"))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // APK diet, nothing the app uses is touched:
    // - the app speaks English and French only, so the ~80 other translations that
    //   AndroidX/Material bundle for their own few strings are dead weight in
    //   resources.arsc (it was 45 % of the APK). ADDING A LANGUAGE: add it here too,
    //   or its library strings silently fall back to English.
    // - Kotlin's .kotlin_builtins / tooling metadata only serve kotlin-reflect and
    //   build tools (neither is used); the coroutines debug probe and the per-library
    //   .version stamps only serve Android Studio's inspectors.
    // - the dependency list block is read by Google Play only; releases ship on GitHub.
    androidResources {
        localeFilters += listOf("en", "fr")
    }
    packaging {
        resources {
            excludes += setOf(
                "**/*.kotlin_builtins",
                "kotlin-tooling-metadata.json",
                "DebugProbesKt.bin",
                "META-INF/*.version",
            )
        }
    }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    testImplementation("junit:junit:4.13.2")
}
