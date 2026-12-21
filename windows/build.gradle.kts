import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.0.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21"
    id("org.jetbrains.compose") version "1.7.3"
}

// CI passes -Px1.version=<tag without "win-v">; MSI versions must be numeric (x.y.z)
val x1Version = (findProperty("x1.version") as String?)?.takeIf { it.matches(Regex("""\d+\.\d+\.\d+""")) } ?: "0.2.8"
group = "app.xo"
version = x1Version

kotlin { jvmToolchain(17) }

// The version string the app shows (top bar chip, settings, crash reports).
val genDir = layout.buildDirectory.dir("generated/x1")
val genVersion by tasks.registering {
    val v = x1Version
    val out = genDir
    inputs.property("v", v)
    outputs.dir(out)
    doLast {
        val f = out.get().file("app/xo/win/Version.kt").asFile
        f.parentFile.mkdirs()
        f.writeText("package app.xo.win\n\nobject Version {\n    const val NAME = \"$v\"\n}\n")
    }
}
sourceSets.main { kotlin.srcDir(genVersion) }

dependencies {
    implementation(compose.desktop.currentOs)
    // the Windows build of Skia, so a jar built on Linux (the local portable zip) also runs on Windows
    implementation(compose.desktop.windows_x64)
    implementation(compose.material3)
    implementation("org.jetbrains.compose.material:material-icons-core:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
    implementation("org.json:json:20240303")
    // 0.5.0 / Windows 0.2.1: QR codes for sharing configs and subs
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    useJUnit()
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

compose.desktop {
    application {
        mainClass = "app.xo.win.MainKt"
        jvmArgs += listOf("-Dfile.encoding=UTF-8", "-Xmx256m")
        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "X1"
            packageVersion = x1Version
            description = "X1 for XRay One"
            vendor = "Sahand F"
            copyright = "MIT"
            // xray.exe, wintun.dll, geo files, wireguard.exe, wg.exe: scripts/fetch-bins.* puts them in resources/windows
            appResourcesRootDir.set(project.layout.projectDirectory.dir("resources"))
            // jdk.localedata: country names in Persian (Geo); jdk.crypto.ec: TLS to gstatic/ipwho; java.management: elevation relaunch
            modules("java.naming", "jdk.crypto.ec", "java.management", "jdk.unsupported", "jdk.localedata", "jdk.charsets")
            windows {
                iconFile.set(project.file("icons/x1.ico"))
                menuGroup = "X1"
                shortcut = true
                menu = true
                dirChooser = true
                perUserInstall = false
                // fixed forever: lets a new MSI upgrade an installed X1
                upgradeUuid = "8a3e2f0c-51d4-4c7e-9b1a-6f0d2a7c1e93"
            }
        }
    }
}

// Renders the three tabs to PNG (no window needed): gradle renderPreview -> build/preview/*.png
tasks.register<JavaExec>("renderPreview") {
    dependsOn("classes")
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("app.xo.ui.PreviewKt")
    args(layout.buildDirectory.dir("preview").get().asFile.absolutePath)
}

// The local portable zip (scripts/make-portable.sh): the app jar and its runtime jars, without Skia for Linux/macOS
tasks.register<Sync>("portableLibs") {
    dependsOn("jar")
    from(tasks.jar)
    from(configurations.runtimeClasspath) { exclude("skiko-awt-runtime-linux*", "skiko-awt-runtime-macos*") }
    into(layout.buildDirectory.dir("portable/app"))
}
