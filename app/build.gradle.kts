plugins {
    id("com.android.application")
}

android {
    namespace = "io.github.z3taxd.palettewave"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.z3taxd.palettewave"
        minSdk = 33
        targetSdk = 36
        versionCode = providers.gradleProperty("palettewaveVersionCode").orElse("1").get().toInt()
        versionName = providers.gradleProperty("palettewaveVersionName").orElse("1.0.0").get()
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        val keystorePath = providers.environmentVariable("PALETTEWAVE_KEYSTORE_PATH").orNull
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = providers.environmentVariable("PALETTEWAVE_KEYSTORE_PASSWORD").get()
                keyAlias = providers.environmentVariable("PALETTEWAVE_KEY_ALIAS").get()
                keyPassword = providers.environmentVariable("PALETTEWAVE_KEY_PASSWORD").get()
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    packaging {
        resources.excludes += setOf("META-INF/LICENSE*", "META-INF/NOTICE*")
    }
}

dependencies {
    compileOnly("io.github.libxposed:api:102.0.0")
    testImplementation("io.github.libxposed:api:102.0.0")
    testImplementation("junit:junit:4.13.2")
}
