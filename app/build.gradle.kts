plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.vic.inkflow"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.vic.inkflow"
        minSdk = 32
        targetSdk = 36
        versionCode = 31
        versionName = "1.6.25"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        manifestPlaceholders["appLabel"] = "InkFlow"
    }

    // Release signing from local.properties (gitignored). If the keystore is absent
    // (e.g. fresh clone), release builds stay unsigned rather than failing config.
    // (Manual parse: java.util.* is not on the script classpath.)
    val ksMap: Map<String, String> = rootProject.file("local.properties")
        .takeIf { it.exists() }
        ?.readLines()
        .orEmpty()
        .mapNotNull { line ->
            val i = line.indexOf('=')
            if (i <= 0) null else line.substring(0, i).trim() to line.substring(i + 1).trim()
        }
        .toMap()
    val ksFile = rootProject.file(ksMap["inkflow.storeFile"] ?: "release.pfx")
    signingConfigs {
        if (ksFile.exists() && ksMap.containsKey("inkflow.storePassword")) {
            create("release") {
                storeFile = ksFile
                storePassword = ksMap["inkflow.storePassword"]
                keyAlias = ksMap["inkflow.keyAlias"] ?: "inkflow"
                keyPassword = ksMap["inkflow.keyPassword"]
            }
        }
    }

    buildTypes {
        debug {
            // 跟 release 共存：包名不同，DB/備份/FileProvider 全部分開，互不干擾
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            manifestPlaceholders["appLabel"] = "InkFlow Debug"
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
        unitTests {
            // EditorViewModel 等類別在純 JVM 單元測試裡會打到 android.util.Log；
            // 沒有這行會丟 "Method d in android.util.Log not mocked" 讓測試全紅。
            isReturnDefaultValues = true
        }
    }

    // Flow 編輯器（webui/）打包成 APK assets：`file:///android_asset/webui/index.html`。
    // dist/ 不入版控；release 鏈在此先出 npm run build（up-to-date 失效由 inputs/outputs 決定）。
    // 注意：Android SourceSet API 不收 Provider，故傳具体 File；順序由 preBuild.dependsOn(syncWebUIAssets) 保證。
    sourceSets.getByName("main") {
        assets.srcDir(File(layout.buildDirectory.get().asFile, "generated/webui-assets"))
    }
}

// webui/dist 由 root build.gradle.kts 的 npmBuildWebUI 產出（兩個 module 共用）。
// dist 內容放進 build/generated/webui-assets/webui/ → APK assets 路徑 = webui/index.html
val syncWebUIAssets = tasks.register<Copy>("syncWebUIAssets") {
    dependsOn(rootProject.tasks.named("npmBuildWebUI"))
    // Android 只拿 Flow-only 的 index.html ＋ AI 逐字稿 ai.html；
    // pdf.html / library.html / PDF.js（約 37MB）只在桌面包。
    from(rootProject.layout.projectDirectory.file("webui/dist/index.html")) { into("webui") }
    // AI 對話逐字稿（markdown-it + KaTeX），原生 AI 面板用 WebView 載入。
    from(rootProject.layout.projectDirectory.file("webui/dist/ai.html")) { into("webui") }
    into(layout.buildDirectory.dir("generated/webui-assets"))
}

tasks.named("preBuild") { dependsOn(syncWebUIAssets) }

dependencies {
    // Code both platforms must agree on byte for byte. See :shared's build file
    // for why this exists rather than the tablet and desktop each keeping a copy.
    implementation(project(":shared"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    // Navigation
    implementation(libs.androidx.navigation.compose)

    // Room
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // DataStore
    implementation(libs.androidx.datastore.preferences)

    // WorkManager (periodic auto backup)
    implementation(libs.androidx.work.runtime.ktx)

    // Gson
    implementation(libs.gson)

    // ML Kit 中文 OCR（掃描件／圖片匯入 project 用；模型隨 APK 打包）
    implementation(libs.mlkit.text.recognition.chinese)

    // PDFBox
    implementation(libs.pdfbox.android)

    // Liquid-glass backdrop blur（全統一唯一材質；Prismal 真折射已退役）
    implementation(libs.haze)
    implementation(libs.haze.blur)
    implementation(libs.haze.glass)

    // 頁面網格拖曳排序（2026-10-14 換用成熟套件，取代手寫版——見 commit 說明）
    implementation(libs.reorderable)

    testImplementation(libs.junit)
    // 單元測試地基（P1）：runTest/Dispatchers.setMain ＋ Flow 斷言 ＋ 介面 fake。
    // 版本對齊 debugRuntimeClasspath 實際解析到的 coroutines 1.9.0。
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.mockk)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

