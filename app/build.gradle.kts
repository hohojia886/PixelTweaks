import com.android.build.api.dsl.ApplicationExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val appVersionName = "1.4.2"
val appVersionCode = 29

val localProperties = Properties().apply {
    val localPropertiesFile = rootProject.file("local.properties")
    if (localPropertiesFile.exists()) {
        localPropertiesFile.inputStream().use { load(it) }
    }
}

val projectDebugKeystore = rootProject.file("debug.keystore")
val personalKeystorePath = localProperties.getProperty("keystore.file")
    ?: System.getenv("KEYSTORE_FILE")
    ?: "app/keystore/release.jks"
val personalKeystoreFile = rootProject.file(personalKeystorePath)
val personalStorePassword = localProperties.getProperty("keystore.storePassword")
    ?: System.getenv("KEYSTORE_STORE_PASSWORD")
    ?: ""
val personalKeyAlias = localProperties.getProperty("keystore.keyAlias")
    ?: System.getenv("KEYSTORE_KEY_ALIAS")
    ?: ""
val personalKeyPassword = localProperties.getProperty("keystore.keyPassword")
    ?: System.getenv("KEYSTORE_KEY_PASSWORD")
    ?: ""

val hasPersonalKeystore = personalKeystoreFile.exists() &&
    personalStorePassword.isNotBlank() &&
    personalKeyAlias.isNotBlank() &&
    personalKeyPassword.isNotBlank()

val signDebugWithPersonal = (localProperties.getProperty("keystore.signDebug") ?: "true")
    .toBooleanStrictOrNull() ?: true

if (hasPersonalKeystore) {
    logger.lifecycle("[Signing] Using local personal keystore for release (signDebug=$signDebugWithPersonal).")
} else {
    logger.lifecycle("[Signing] Using shared project debug.keystore for debug and release builds.")
}

configure<ApplicationExtension> {
    namespace = "io.github.hohojia886.pixeltweaks"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.hohojia886.pixeltweaks"
        minSdk = 34
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    signingConfigs {
        create("projectDebug") {
            storeFile = projectDebugKeystore
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (hasPersonalKeystore) {
            create("personal") {
                storeFile = personalKeystoreFile
                storePassword = personalStorePassword
                keyAlias = personalKeyAlias
                keyPassword = personalKeyPassword
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (hasPersonalKeystore) {
                signingConfigs.getByName("personal")
            } else {
                signingConfigs.getByName("projectDebug")
            }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        getByName("debug") {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (hasPersonalKeystore && signDebugWithPersonal) {
                signingConfigs.getByName("personal")
            } else {
                signingConfigs.getByName("projectDebug")
            }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// APK naming and output path customization
androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val buildType = variant.buildType?.lowercase() ?: ""
            @Suppress("UnstableApiUsage")
            output.outputFileName.set("pixel-tweaks-v$appVersionName-$buildType.apk")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // libxposed API 102
    compileOnly("io.github.libxposed:api:102.0.0")
    testImplementation("io.github.libxposed:api:102.0.0")
    implementation("io.github.libxposed:service:102.0.0")

    // AndroidX & Material Design
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.core:core-ktx:1.19.0")
    implementation("androidx.activity:activity-ktx:1.13.0")

    // Jetpack Compose & Material 3
    val composeBom = platform("androidx.compose:compose-bom:2025.02.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.13.0")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Unit tests
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.mockito:mockito-core:5.23.0")
    testImplementation("org.mockito.kotlin:mockito-kotlin:6.3.0")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("androidx.test.ext:junit:1.3.0")
    testImplementation("org.jetbrains.kotlin:kotlin-test")

    // Instrumentation tests
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
}

// --- Automated backup task ---
tasks.register<Zip>("backupProject") {
    description = "Creates a zip backup of project source code"
    group = "backup"

    duplicatesStrategy = DuplicatesStrategy.EXCLUDE

    val backupDirStr = localProperties.getProperty("backup.dir")
        ?: localProperties.getProperty("backup.path")
        ?: System.getenv("BACKUP_DIR")
        ?: "${rootProject.rootDir}/Backups"

    archiveFileName.set(providers.provider {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss").format(Date())
        "PixelTweaks2_$timestamp.zip"
    })
    destinationDirectory.set(file(backupDirStr))

    from(project.rootDir) {
        exclude("**/build/**")
        exclude("**/.gradle/**")
        exclude("**/.kotlin/**")
        exclude("**/.git/**")
        exclude("**/.idea/**")
        exclude("**/.artifacts/**")
        exclude("**/Backups/**")
        exclude("**/local.properties")
        exclude("**/tmp/**")
        exclude("**/app/keystore/**")
    }
}
