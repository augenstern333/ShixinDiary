import java.net.URI

plugins {
    id("com.android.application") version "9.3.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10"
}

val emotionServiceUrl = providers.gradleProperty("emotionServiceUrl").orNull?.let { value ->
    val uri = URI(value)
    require(uri.scheme == "https" && uri.host != null && uri.userInfo == null &&
        uri.query == null && uri.fragment == null) {
        "emotionServiceUrl must be an HTTPS base URL without credentials, query, or fragment"
    }
    uri.toASCIIString().trimEnd('/')
}

android {
    namespace = "cn.shixin.diary"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "cn.shixin.diary"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0-m0"
        buildConfigField("String", "EMOTION_SERVICE_URL", "\"" + emotionServiceUrl.orEmpty() + "\"")
    }

    buildTypes {
        debug {
            val baseUrl = emotionServiceUrl ?: "http://10.0.2.2:8000"
            buildConfigField("String", "EMOTION_SERVICE_URL", "\"$baseUrl\"")
        }
    }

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

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.08.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    testImplementation("junit:junit:4.13.2")
}
