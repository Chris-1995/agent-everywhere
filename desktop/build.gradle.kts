import java.time.LocalDate
import java.time.ZoneOffset
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

val appVersionName = providers.gradleProperty("appVersionName").getOrElse("0.1.0")
val buildDate = LocalDate.now(ZoneOffset.UTC).toString()
val buildInfoSource = layout.buildDirectory.dir("generated/buildInfo/kotlin")
val generateBuildInfo = tasks.register("generateBuildInfo") {
    val outputDir = buildInfoSource
    val date = buildDate
    val versionName = appVersionName
    inputs.property("buildDate", date)
    inputs.property("appVersionName", versionName)
    outputs.dir(outputDir)
    doLast {
        val file = outputDir.get()
            .file("de/hohlbein/agenteverywhere/desktop/DesktopVersionInfo.kt")
            .asFile
        file.parentFile.mkdirs()
        file.writeText(
            """
            |package de.hohlbein.agenteverywhere.desktop
            |
            |import de.hohlbein.agenteverywhere.shared.AppVersionInfo
            |
            |internal val desktopVersionInfo = AppVersionInfo(
            |    versionCode = null,
            |    versionName = "$versionName",
            |    buildDate = "$date",
            |)
            |
            """.trimMargin(),
        )
    }
}

kotlin {
    jvmToolchain(17)
    sourceSets["main"].kotlin.srcDir(generateBuildInfo)
}

tasks.named("compileKotlin") {
    dependsOn(generateBuildInfo)
}

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation(compose.runtime)
    implementation(compose.foundation)
    implementation(compose.material3)
    implementation(compose.ui)
    implementation(compose.animation)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
    testImplementation(kotlin("test"))
}

compose.desktop {
    application {
        mainClass = "de.hohlbein.agenteverywhere.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "Agent Everywhere"
            packageVersion = "1.0.0"
        }
    }
}
