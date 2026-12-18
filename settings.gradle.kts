pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
        // The Compose Multiplatform Gradle plugin resolves through here (used by :flowShell).
        maven("https://maven.pkg.jetbrains.space/public/p/compose/dev")
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven(url = "https://jitpack.io") {
            content { includeGroup("com.github.styropyr0") }
        }
        maven(url = "https://maven.pkg.jetbrains.space/public/p/compose/dev")
    }
}

rootProject.name = "InkFlow"
include(":app")

// Windows 桌面：唯一的殼（Compose Desktop + JCEF windowed）。
// 薄殼承載 webui（Flow 文件 + PDF 檢視 + 手寫），共用 ~/.inkflow/inkflow.db。
// legacy :desktopApp 已移除；協定文件搬到根目錄 SYNC_PROTOCOL.md / SYNC_GUIDE.md。
include(":flowShell")

// Cross-platform library: the code both apps must agree on byte for byte —
// the ink format, the sync protocol, the glass material, the motion language.
// A file that lives here cannot drift between the two.
include(":shared-core")
include(":shared")