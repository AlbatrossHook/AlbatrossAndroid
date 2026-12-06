
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "qing.albatross"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "qing.albatross.demo64"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = libs.versions.versionCode.get().toInt()
        versionName = libs.versions.versionName.get()
        ndk{
            abiFilters.addAll(arrayOf( "arm64-v8a", "armeabi-v7a","x86","x86_64"))
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
//                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        // 非 debuggable、也不裁代码的变体，用于"真 AOT"回归（debug 变体是 java-debuggable，
        // ART 对 debuggable 进程既不用 app 的 AOT 代码也不做内联）。用 debug 签名只为能直接安装。
        // 注意：embedded + pm compile 会把框架自己也 AOT 掉，镜像字段（@FieldRef）偏移对 AOT
        // 代码无效，依赖镜像字段的用例会按 Albatross.isFrameworkAot() skip。
        create("aot") {
            initWith(getByName("release"))
            isDebuggable = false
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
            // 依赖的 library 模块没有 aot 变体，按 release 兜底（标准变体匹配）
            matchingFallbacks += listOf("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.valueOf(libs.versions.javaVersion.get())
        targetCompatibility = JavaVersion.valueOf(libs.versions.javaVersion.get())
    }
//    kotlinOptions {
//        jvmTarget = "1.8"
//    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(project(":annotation"))
    implementation(project(":core"))
    implementation(project(":demo"))
    implementation(project(":ocean"))

}