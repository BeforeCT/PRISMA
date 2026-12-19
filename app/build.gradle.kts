import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Signing details live in keystore.properties, which is not in the repository (see README).
val keystore = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    namespace = "app.lite.container"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.lite.container"
        minSdk = 26
        targetSdk = 34
        versionCode = 28
        versionName = "0.17.0-eksperimen.1"
    }

    signingConfigs {
        // A build can only update an existing install when it is signed with the same key,
        // so the key and its passwords stay with whoever publishes the APK.
        create("local") {
            storeFile = rootProject.file(keystore.getProperty("storeFile", "prisma.jks"))
            storePassword = keystore.getProperty("storePassword", "")
            keyAlias = keystore.getProperty("keyAlias", "prisma")
            keyPassword = keystore.getProperty("keyPassword", "")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("local")
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.testLogging { events("passed", "failed", "skipped") }
            // StressTest loads the Rust core built for this machine (see test.sh).
            System.getenv("PRISMACORE_HOST_DIR")?.let { dir ->
                it.systemProperty("java.library.path", dir)
                // Rerun the tests when the core changes, not only when Kotlin does.
                it.inputs.files(fileTree(dir) { include("libprismacore.*") })
            }
            it.maxHeapSize = "2g"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        resources.excludes += setOf("META-INF/**", "kotlin/**", "DebugProbesKt.bin")
    }
}

dependencies {
    implementation("androidx.webkit:webkit:1.12.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
