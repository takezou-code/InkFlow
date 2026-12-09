// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false

    // Declared here, applied in the desktop module. A module may not carry a
    // plugin version once it is part of a multi-project build — that is why the
    // desktop app could never simply be `include`d before.
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.jetbrains.compose) apply false

    // :shared - the Kotlin Multiplatform library both apps depend on. Tracked by
    // the same `kotlin` version as the tablet, because Kotlin metadata is not
    // forward-compatible between compiler versions.
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false
}

// ── Flow 編輯器（webui/）打包共用：webui/dist 由 npm 產出，dist/ 不入版控 ──
// :app（APK assets）與 :flowShell（app resources）都依賴同一個 npmBuildWebUI，
// 輸入/輸出由 Gradle up-to-date 判斷，release 鏈兩邊都會先過 npm run build。
val webuiDir = layout.projectDirectory.dir("webui")
val isWindowsHost = System.getProperty("os.name").lowercase().contains("windows")
fun npmCommand(args: List<String>): List<String> =
    if (isWindowsHost) listOf("cmd", "/c", "npm") + args else listOf("npm") + args

// 只在 node_modules 缺失、或 package-lock 比 node_modules 裡的 marker 新時重跑 npm ci
val npmInstallWebUI = tasks.register<Exec>("npmInstallWebUI") {
    workingDir = webuiDir.asFile
    val lockFile = webuiDir.file("package-lock.json").asFile
    val marker = webuiDir.file("node_modules/.package-lock.json").asFile
    // 宣告 inputs 讓 up-to-date 正確跳過；onlyIf 管「要不要重跑 npm ci」
    inputs.file(lockFile).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.file(marker)
    onlyIf { !marker.exists() || (lockFile.exists() && lockFile.lastModified() > marker.lastModified()) }
    commandLine(npmCommand(listOf("ci")))
}

val npmBuildWebUI = tasks.register<Exec>("npmBuildWebUI") {
    dependsOn(npmInstallWebUI)
    workingDir = webuiDir.asFile
    commandLine(npmCommand(listOf("run", "build")))
    inputs.files(
        webuiDir.dir("src"),
        // 建置腳本（單入口建置、singlefile 護欄）改了也要重跑，否則會沿用舊 dist。
        webuiDir.dir("scripts"),
        // 四個 HTML entry 都是輸入；漏掉任何一個都可能讓 dist 與原始碼不同步。
        webuiDir.file("index.html"),
        webuiDir.file("pdf.html"),
        webuiDir.file("library.html"),
        webuiDir.file("ai.html"),
        webuiDir.file("package.json"),
        webuiDir.file("vite.config.ts"),
        webuiDir.file("tsconfig.json")
    )
    outputs.dir(webuiDir.dir("dist"))
}
