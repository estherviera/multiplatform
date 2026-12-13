plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.example.nexora"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.example.nexora"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        buildConfigField("boolean", "NEXORA_LOCAL_DEMO", "false")
        listOf("apiUrl", "authUrl", "publishableKey", "adminUrl").forEach { key ->
            val value = providers.gradleProperty("nexora.$key").orElse("").get()
            require(value.none { it in charArrayOf('"', '\\', '\r', '\n') }) { "Invalid nexora.$key" }
            if (key == "publishableKey" && value.isNotEmpty()) {
                require(value.matches(Regex("sb_publishable_[A-Za-z0-9_-]+"))) {
                    "nexora.publishableKey must be a Supabase publishable key"
                }
            }
            buildConfigField("String", "NEXORA_${key.uppercase()}", "\"$value\"")
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            val localDemo = providers.gradleProperty("nexora.localDemo").orElse("false").get().toBooleanStrict()
            buildConfigField("boolean", "NEXORA_LOCAL_DEMO", localDemo.toString())
        }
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
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    constraints {
        implementation("com.google.guava:guava:33.7.2-android")
    }

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    // Navegación entre pantallas, ViewModel e iconos
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.compose.material.icons)

    implementation(libs.androidx.lifecycle.runtime.compose)

    // Base de datos Room (usuarios y vídeos) y DataStore (sesión)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)

    // Reproductor de vídeo
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)

    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
