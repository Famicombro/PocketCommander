import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Gradle rechecks the day when reusing the configuration cache.
abstract class ApkBuildDate : ValueSource<String, ValueSourceParameters.None> {
    override fun obtain(): String =
        LocalDate.now().format(DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.ROOT))
}

val apkBuildDate = providers.of(ApkBuildDate::class) {}.get()

android {
    namespace = "com.famicombro.pocketcommander"
    compileSdk {
        version = release(37)
    }

    // Keep the universal APK small. Android extracts only the installed ABI.
    packaging.jniLibs.useLegacyPackaging = true
    ndkVersion = "28.2.13676358"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    defaultConfig {
        applicationId = "com.famicombro.pocketcommander"
        minSdk = 26
        targetSdk = 37
        versionCode = 228
        versionName = "0.20.28"
        buildConfigField("String", "BUILD_DATE", "\"$apkBuildDate\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
        create("profileable") {
            initWith(getByName("release"))
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        aidl = true
        buildConfig = true
        compose = true
    }
}

dependencies {
    implementation("org.apache.commons:commons-compress:1.28.0")
    implementation("org.tukaani:xz:1.13")
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.aidl)
    implementation(libs.shizuku.provider)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

// Optional desktop JNI build for archive tests (same UnRAR sources as Android).
val rarHost = layout.buildDirectory.dir("rar-host-jni")
tasks.withType<Test>().configureEach {
    systemProperty("java.library.path", rarHost.get().asFile.absolutePath + File.pathSeparator + System.getProperty("java.library.path"))
}
