import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// Release signing: optional, read from outside the repo.
val signingProps = Properties().apply {
    val f = File(System.getProperty("user.home"), ".android-keys/car-trace.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "dev.lnk.cartrace"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.lnk.cartrace"
        minSdk = 33
        targetSdk = 34
        versionCode = 16
        versionName = "0.1.15"
        buildConfigField("long", "BUILD_TIME_MS", "${System.currentTimeMillis()}L")
    }

    signingConfigs {
        if (signingProps.containsKey("storeFile")) {
            create("release") {
                storeFile = file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfigs.findByName("release")?.let { signingConfig = it }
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
        unitTests.isIncludeAndroidResources = true
    }
}

/** Copies the server's fault-code catalogue into the assets: one source, and the tablet works offline. */
abstract class CopyDtcCatalog : DefaultTask() {
    @get:InputFile
    abstract val source: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        source.get().asFile.copyTo(outputDir.get().file("dtc_catalog.json").asFile, overwrite = true)
    }
}

androidComponents.onVariants { variant ->
    val name = "copy${variant.name.replaceFirstChar { it.uppercase() }}DtcCatalog"
    val copy = tasks.register<CopyDtcCatalog>(name) {
        source.set(rootProject.file("../server/app/dtc_catalog.json"))
    }
    variant.sources.assets?.addGeneratedSourceDirectory(copy, CopyDtcCatalog::outputDir)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.room.testing)
}
