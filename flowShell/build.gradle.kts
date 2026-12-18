plugins {
    // Versions live in the root build's plugin block; a module inside a
    // multi-project build must not declare its own.
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

group = "com.vic.inkflow"
version = "1.0-SNAPSHOT"

// 沒有 repositories {} —— 全由 settings.gradle.kts 集中宣告（FAIL_ON_PROJECT_REPOS）。

dependencies {
    // 只依賴 :shared-core（協議/DTO/設計 token），不背 :shared 的 haze／icons／UI 元件；
    // DB 仍是共用的 ~/.inkflow/inkflow.db（D7）。
    implementation(project(":shared-core"))

    // Compose Desktop
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.foundation)
    implementation(compose.materialIconsExtended)

    // JSON-RPC（與 Android 端同一線格式；gson 為桌面既有依賴）
    implementation(libs.gson)

    // Windows 深色標題列（DWM API）。JNA 只做 user32／dwmapi 呼叫，不含額外原生碼。
    implementation("net.java.dev.jna:jna:5.6.0")
    implementation("net.java.dev.jna:jna-platform:5.6.0")

    // SQLite（與 legacy 同一 ~/.inkflow/inkflow.db）
    implementation(libs.sqlite.jdbc)

    // PDF 頁面操作（新增/刪除/移動/旋轉/合併/匯出選取頁）——legacy 已用同一版本，離線可用。
    implementation(libs.pdfbox)

    // JCEF（D3）：windowed 模式，natives 打包進安裝包（app/lib 內 171MB 依賴），
    // 首啟由 classpath 解壓安裝，零下載。
    implementation("me.friwi:jcefmaven:152.0.6")
    implementation(
        "me.friwi:jcef-natives-windows-amd64:jcef-17e805a+cef-152.0.6+g708dc14+chromium-152.0.7977.83@jar"
    )

    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}

kotlin {
    jvmToolchain(17)
}

// webui/dist 進 app jar：File(classLoader.getResource("webui/index.html")) 定位
tasks.named<Copy>("processResources") {
    dependsOn(rootProject.tasks.named("npmBuildWebUI"))
    // 注意：into 必須是 from 的 child spec，才會放到 build/resources/main/webui/。
    // 寫在 task 層會覆寫 destinationDir，結果 index.html 落在 resources 根，
    // FlowEditorPane 的 getResourceAsStream("webui/index.html") 就會找不到。
    from(rootProject.layout.projectDirectory.dir("webui/dist")) {
        into("webui")
    }
}

compose.desktop {
    application {
        mainClass = "com.vic.inkflow.flowshell.MainKt"

        jvmArgs += "--add-opens=java.base/java.nio=ALL-UNNAMED"

        nativeDistributions {
            packageName = "InkFlow Flow"
            packageVersion = "1.0.0"

            // java.sql 必備（SQLite）；java.naming/java.logging 保險（logback/jndi）。
            modules(
                "java.sql",
                "java.naming",
                "java.logging"
            )

            windows {
                menuGroup = "InkFlow"
                // 獨立於 legacy 桌面包的升級 UUID
                upgradeUuid = "b7f3c2a1-9d4e-4a8b-a1c5-7e2f6d9b3048"
                iconFile.set(rootProject.file("flowShell/src/main/resources/inkflow.ico"))
            }
        }

        buildTypes.release {
            proguard {
                isEnabled = false
            }
        }
    }
}
