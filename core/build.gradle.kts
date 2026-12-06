plugins {
    id("com.android.library")
}

android {
    namespace = "qing.albatross.core"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        consumerProguardFiles("consumer-rules.pro")
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.valueOf(libs.versions.javaVersion.get())
        targetCompatibility = JavaVersion.valueOf(libs.versions.javaVersion.get())
    }
    testOptions {
        // host 单测不加载真实 Android 实现：android.jar 里的方法返回默认值（SDK_INT=0 等）
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(project(":annotation"))
    testImplementation(libs.junit)
}