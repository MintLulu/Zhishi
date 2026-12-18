import java.net.URI

plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.zhishi.student"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.zhishi.student"
        minSdk = 31
        targetSdk = 37
        versionCode = 3
        versionName = "1.0.2"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        val studentWebUrl = providers.gradleProperty("studentWebUrl")
            .orElse("http://120.78.121.213/")
            .get()
        val studentWebHost = URI(studentWebUrl).host
            ?: error("studentWebUrl must be an absolute HTTP(S) URL")
        buildConfigField("String", "STUDENT_WEB_URL", "\"$studentWebUrl\"")
        buildConfigField("String", "STUDENT_WEB_HOST", "\"$studentWebHost\"")
    }

    buildTypes {
        debug {
            // Keep WebView inspection available only in the debug artifact.
            isDebuggable = true
        }
        release {
            isDebuggable = false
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
        buildConfig = true
    }
}

dependencies {
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}
