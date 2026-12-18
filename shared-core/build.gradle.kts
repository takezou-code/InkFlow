import com.android.build.api.withAndroid

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    // AGP 9 的 KMP library plugin（與 :shared 相同）。
    alias(libs.plugins.android.kotlin.multiplatform.library)
}

// :shared-core ── 兩個 App 共用的「非 UI 重量級」內容：
//   - 協議與演算法：sync/、json/、schema/、agent/、data/
//   - 純工具：UndoStack、手勢狀態機、筆寬模型、雙指仲裁
//   - 設計 token：ui/theme 的 Color/Accent/ColorSchemes（Material3 ColorScheme，兩個 App 都讀）
//   - 純文字排版 helper：ui/TextWrapping
//
// 留在 :shared（UI 層）的是 Compose 元件、玻璃材質（haze）、圖示集、背景動畫。
// flowShell 只依賴本模組，因此安裝包不再夾帶 haze/icons 等 UI 依賴；
// app 經由 :shared 的 api 依賴拿到全部，原始碼完全不用改。

kotlin {
    jvmToolchain(17)

    jvm("desktop")

    listOf(iosArm64(), iosSimulatorArm64()).forEach { iosTarget ->
        iosTarget.binaries.framework {
            baseName = "InkFlowSharedCore"
            isStatic = true
        }
    }

    android {
        namespace = "com.vic.inkflow.shared.core"
        compileSdk = 37
        minSdk = 32
        // 測試（協議 golden vectors、agent loop）必須真的在 Android host 上跑，
        // 不能只在 desktop 編譯過就算數（細節見 :shared 的同段註解）。
        withHostTest {
            isIncludeAndroidResources = true
        }
    }

    // Android 與 Windows JVM 共用 androidJvmMain（SyncWire 的 java.io 幀層）。
    applyDefaultHierarchyTemplate {
        common {
            group("androidJvm") {
                withJvm()
                withAndroid()
            }
        }
    }

    sourceSets {
        commonMain.dependencies {
            val cmp = libs.versions.composeMultiplatform.get()
            // 只有 ColorScheme/Color：不含 foundation、haze、icons。
            implementation("org.jetbrains.compose.ui:ui:$cmp")
            implementation(
                "org.jetbrains.compose.material3:material3:" + libs.versions.composeMaterial3.get()
            )
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
