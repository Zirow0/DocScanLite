import org.jetbrains.compose.ExperimentalComposeLibrary

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.jetbrains.compose)
    alias(libs.plugins.kotlin.compose)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":shared-ui"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.jetbrains.lifecycle.runtime.compose)
    implementation(libs.jetbrains.lifecycle.viewmodel.compose)

    testImplementation(kotlin("test"))
    @OptIn(ExperimentalComposeLibrary::class)
    testImplementation(compose.uiTest)
    testImplementation(libs.kotlinx.coroutines.test)
}

compose.desktop {
    application {
        mainClass = "com.docscanlite.desktop.MainKt"
        nativeDistributions {
            packageName = "DocScanLite"
            packageVersion = "1.0.0"
        }
    }
}

tasks.register<JavaExec>("runAgent") {
    group = "application"
    description = "Runs DocScan Lite on Linux in headless Skia + LLM HTTP Debug Bridge mode (127.0.0.1:9742)"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.docscanlite.desktop.MainKt")
    args("--headless-agent", "--port=9742")
}
