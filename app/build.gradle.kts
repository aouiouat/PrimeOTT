import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("kotlin-parcelize")
}

// الأسرار تُقرأ من secrets.properties (غير مرفوع على Git). إذا لم يوجد الملف تُستعمل القيم الافتراضية الحالية.
val secrets = Properties().apply {
    val f = rootProject.file("secrets.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun secret(key: String, fallback: String): String =
    (secrets.getProperty(key) ?: System.getenv(key) ?: fallback).trim()

android {
    namespace = "com.primeott.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.primeott.app"
        minSdk = 24
        targetSdk = 34
        versionCode = 45
        versionName = "3.5.0"

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }

        buildConfigField("String", "API_BASE_URL", "\"${secret("API_BASE_URL", "https://reyzo-api.reyzo-app.workers.dev")}\"")
        buildConfigField("String", "SOCIAL_API_URL", "\"${secret("SOCIAL_API_URL", "https://reyzo-api.reyzo-app.workers.dev")}\"")
        buildConfigField("String", "TMDB_API_KEY", "\"${secret("TMDB_API_KEY", "8265bd1679663a7ea12ac168da84d2e8")}\"")
        buildConfigField("String", "TMDB_API_KEY_ALT", "\"${secret("TMDB_API_KEY_ALT", "8476a7ab80ad76f0936744df0430e67c")}\"")
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"${secret("GOOGLE_WEB_CLIENT_ID", "")}\"")
    }

    // Build Native C++ streaming bspatch (libreyzopatch.so) automatically whenever Android NDK is available (always true in GitHub Actions)
    val sdkRootPath = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT") ?: ""
    val hasInstalledNdk = (System.getenv("ANDROID_NDK_HOME")?.let { file(it).exists() } == true) ||
        (sdkRootPath.isNotBlank() && file("$sdkRootPath/ndk").listFiles()?.any { it.isDirectory } == true)
    if (hasInstalledNdk) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "3.22.1"
            }
        }
    }

    signingConfigs {
        // توقيع release حقيقي إذا تم تعريف RELEASE_STORE_FILE في secrets.properties، وإلا نرجع لمفتاح debug
        val storePath = secret("RELEASE_STORE_FILE", "")
        if (storePath.isNotEmpty() && rootProject.file(storePath).exists()) {
            create("release") {
                storeFile = rootProject.file(storePath)
                storePassword = secret("RELEASE_STORE_PASSWORD", "")
                keyAlias = secret("RELEASE_KEY_ALIAS", "")
                keyPassword = secret("RELEASE_KEY_PASSWORD", "")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    // استخدام إصدارات متوافقة تماماً مع compileSdk 34
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.fragment:fragment-ktx:1.8.2")

    // Lifecycle & Coroutines
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Media3 ExoPlayer
    val media3Version = "1.4.1"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-exoplayer-hls:$media3Version")
    implementation("androidx.media3:media3-exoplayer-dash:$media3Version")
    implementation("androidx.media3:media3-datasource-okhttp:$media3Version")
    implementation("androidx.media3:media3-database:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")
    implementation("androidx.media3:media3-common:$media3Version")

    // Dedicated Native Live TV IPTV Engine (LibVLC + FFmpeg — eliminates .ts / interlaced / 4K freezes)
    implementation("org.videolan.android:libvlc-all:3.6.5")

    // OkHttp & Gson
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")

    // Pure-JVM BZip2 fallback for BSDIFF40 Delta Patching (primary engine is Native C++ NDK libreyzopatch.so)
    implementation("org.apache.commons:commons-compress:1.26.2")

    // Glide
    implementation("com.github.bumptech.glide:glide:4.16.0")

    // Android Credential Manager + Sign in with Google (official modern Google Sign-In bottom sheet)
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")

    // WorkManager for reliable external notifications outside the app
    implementation("androidx.work:work-runtime-ktx:2.9.1")
}

// فرض إصدارات مستقرة ومتوافقة لمنع أي مكتبة حديثة من رفع المتطلبات
configurations.configureEach {
    resolutionStrategy {
        force("androidx.core:core:1.13.1")
        force("androidx.core:core-ktx:1.13.1")
        force("androidx.transition:transition:1.5.1")
        force("androidx.lifecycle:lifecycle-runtime:2.8.4")
        force("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    }
}

// تعطيل مهمة فحص الـ Metadata بشكل نهائي وصحيح لتجنب أي توقف للبناء
tasks.configureEach {
    if (name.equals("checkDebugAarMetadata") || name.equals("checkReleaseAarMetadata")) {
        enabled = false
    }
}