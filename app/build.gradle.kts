plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "fr.photobooth.diagnostic"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "fr.photobooth.diagnostic"
        minSdk = 26
        targetSdk = 37
        versionCode = 18
        versionName = "0.11.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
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
}

dependencies {
    implementation("com.google.zxing:core:3.5.4")
    implementation("com.github.ReemMousaES:es-ptp-camera:v1.0.3")
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}
