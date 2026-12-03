plugins {
    id("com.android.application")
}

android {
    namespace = "ai.chalkesahil.cliphub"
    compileSdk = 36

    defaultConfig {
        applicationId = "ai.chalkesahil.cliphub"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the debug key so the release APK installs without a keystore setup.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module", "META-INF/LICENSE*", "META-INF/NOTICE*")
    }
}

dependencies {
    implementation(project(":hub-core"))
    implementation("com.google.zxing:core:3.5.3")
}
