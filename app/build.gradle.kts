import java.net.URI

plugins {
    id("com.android.application") version "9.3.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10"
    id("com.google.devtools.ksp") version "2.3.4"
}

val releaseEmotionUrl = providers.gradleProperty("shixinEmotionApiUrl").orNull?.let { raw ->
    val uri = URI(raw)
    require(uri.scheme == "https" && uri.host != null && uri.userInfo == null && uri.query == null && uri.fragment == null) {
        "shixinEmotionApiUrl must be an HTTPS base URL"
    }
    uri.toASCIIString().trimEnd('/')
}.orEmpty()

android {
    namespace = "cn.shixin.diary"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "cn.shixin.diary"
        minSdk = 29
        targetSdk = 37
        versionCode = 3
        versionName = "0.3.0-m1b"
        buildConfigField("String", "EMOTION_API_URL", "\"" + releaseEmotionUrl + "\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".m1a"
            buildConfigField("String", "EMOTION_API_URL", "\"http://10.0.2.2:8001\"")
        }
    }

    sourceSets.getByName("androidTest").assets.directories.add("schemas")

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

ksp {
    arg("room.schemaLocation", layout.projectDirectory.dir("schemas").asFile.path)
}

dependencies {
    implementation("androidx.room:room-runtime:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")
    implementation("androidx.work:work-runtime:2.12.0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    implementation(platform("androidx.compose:compose-bom:2025.08.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    testImplementation("junit:junit:4.13.2")
}
