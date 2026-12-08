import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.util.Properties
import java.net.URI
import java.security.MessageDigest

val appVersion = "0.1.0"
val appVersionCode = 1

val appVersionSource = file("src/commonMain/kotlin/dev/stade/beemio/AppVersion.kt")
val declaredAppVersion = Regex("""APP_VERSION\s*=\s*"([^"]+)"""")
    .find(appVersionSource.readText())?.groupValues?.get(1)
check(declaredAppVersion == appVersion) {
    "APP_VERSION in ${appVersionSource.name} is $declaredAppVersion but the build declares $appVersion. Update both."
}

val macAppVersion = appVersion.split(".").let { parts ->
    val declaredMajor = parts.getOrNull(0)?.toIntOrNull() ?: 0
    val major = if (declaredMajor < 1) declaredMajor + 1 else declaredMajor
    val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
    val patch = parts.getOrNull(2)?.toIntOrNull() ?: 0
    "$major.$minor.$patch"
}

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.androidApplication)
}

val stadeCoreSdkDir = providers.gradleProperty("stadeCoreSdkDir")
    .orElse(rootProject.layout.projectDirectory.dir("../stade-core/target").asFile.absolutePath)
    .map { file(it) }
val stadeCoreRevision = "73beb2d2b7ff7aaa06b5a444caa1204c2d9fc3e7"
val stagedCoreBindings = stadeCoreSdkDir.map { it.resolve("generated/kotlin/dev/stade/core/stade_core_ffi.kt") }
val stageStadeCoreNative by tasks.registering {
    val library = stadeCoreSdkDir.map { it.resolve("release/${System.mapLibraryName("stade_core_ffi")}") }
    val manifest = stadeCoreSdkDir.map { it.resolve("kotlin-provenance.properties") }
    val packaged = layout.buildDirectory.dir("stadeCoreNativeResources")
    inputs.files(library, manifest, stagedCoreBindings)
    inputs.property("stadeCoreRevision", stadeCoreRevision)
    outputs.dir(packaged)
    doLast {
        val provenance = Properties().apply { manifest.get().inputStream().use { load(it) } }
        check(provenance.getProperty("revision") == stadeCoreRevision) {
            "Unexpected Stade Core source revision"
        }
        check(provenance.getProperty("uniffi") == "0.31.0") { "Unexpected Stade Core UniFFI version" }
        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val length = input.read(buffer)
                    if (length < 0) break
                    digest.update(buffer, 0, length)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        }
        check(sha256(stagedCoreBindings.get()) == provenance.getProperty("bindings_sha256")) {
            "Stade Core Kotlin bindings checksum mismatch"
        }
        val source = library.get()
        val expected = provenance.getProperty("library_sha256")
        check(sha256(source) == expected) { "Stade Core native artifact checksum mismatch" }
        val destination = packaged.get().asFile.resolve("stade-core-native").apply { mkdirs() }
        val staged = source.copyTo(destination.resolve(source.name), overwrite = true)
        check(sha256(staged) == expected) { "Stade Core staged library checksum mismatch" }
        destination.resolve("sha256.txt").writeText(expected + "\n")
        manifest.get().copyTo(destination.resolve("provenance.properties"), overwrite = true)
    }
}

dependencyLocking {
    lockAllConfigurations()
}

kotlin {
    jvmToolchain(17)

    applyDefaultHierarchyTemplate {
        common {
            group("jvmCommon") {
                withAndroidTarget()
                withJvm()
            }
        }
    }

    androidTarget {
        compilations.all {
            kotlinOptions { jvmTarget = "17" }
        }
    }

    jvm("desktop") {
        compilations.all {
            kotlinOptions { jvmTarget = "17" }
        }
    }

    sourceSets {
        val commonMain by getting {
            dependencies {
                implementation(compose.runtime)
                implementation(compose.foundation)
                implementation(compose.material3)
                implementation(compose.materialIconsExtended)
                implementation(compose.ui)
                implementation(compose.components.resources)
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.serialization.json)
                implementation(libs.kotlinx.datetime)
                implementation(libs.ktor.network)
            }
        }
        val jvmCommonMain by getting {
            dependencies {
                implementation(libs.bouncycastle)
                implementation(libs.ktor.client.core)
                implementation(libs.ktor.client.cio)
                implementation(libs.zxing.core)
            }
        }
        val androidMain by getting {
            dependencies {
                implementation(libs.androidx.activity.compose)
                implementation(libs.androidx.core.ktx)
                implementation(libs.androidx.biometric)
                implementation(libs.androidx.fragment)
                implementation(libs.kotlinx.coroutines.android)
                implementation(libs.androidx.camera.core)
                implementation(libs.androidx.camera.camera2)
                implementation(libs.androidx.camera.lifecycle)
                implementation(libs.androidx.camera.view)
            }
        }
        val desktopMain by getting {
            kotlin.srcDir(stadeCoreSdkDir.map { it.resolve("generated/kotlin") })
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation(libs.kotlinx.coroutines.swing)
                runtimeOnly(libs.slf4j.nop)
                implementation("net.java.dev.jna:jna:5.14.0")
                implementation("net.java.dev.jna:jna-platform:5.14.0")
            }
            resources.srcDir(layout.buildDirectory.dir("torBinaries"))
            resources.srcDir(stageStadeCoreNative)
        }
        val desktopTest by getting {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.kotlinx.coroutines.test)
            }
        }
        val androidInstrumentedTest by getting {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.androidx.test.runner)
                implementation(libs.androidx.test.core)
                implementation(libs.androidx.test.ext.junit)
            }
        }
    }
}

android {
    namespace = "dev.stade.beemio"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.stade.beemio"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    val localProps = Properties().also { props ->
        rootProject.file("local.properties").takeIf { it.exists() }
            ?.inputStream()?.use { props.load(it) }
    }

    val ksPath = System.getenv("BEEMIO_KEYSTORE_FILE") ?: localProps.getProperty("keystore.path")
    signingConfigs {
        create("release") {
            if (ksPath != null) {
                storeFile = rootProject.file(ksPath)
                storePassword = System.getenv("BEEMIO_KEYSTORE_PASSWORD") ?: localProps.getProperty("keystore.password") ?: ""
                keyAlias = System.getenv("BEEMIO_KEY_ALIAS") ?: localProps.getProperty("keystore.alias") ?: ""
                keyPassword = System.getenv("BEEMIO_KEY_PASSWORD") ?: localProps.getProperty("keystore.keyPassword") ?: ""
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (ksPath != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        debug {
            isMinifyEnabled = false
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
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        jniLibs.useLegacyPackaging = true
    }
    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("torAndroid/jniLibs"))
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("torAndroid/assets"))
}

compose.desktop {
    application {
        mainClass = "dev.stade.beemio.MainKt"
        val localProps = Properties()
        rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { localProps.load(it) }
        javaHome = localProps.getProperty("java.home") ?: System.getProperty("java.home")
        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.Rpm, TargetFormat.Exe, TargetFormat.Dmg)
            modules(
                "jdk.unsupported",
                "java.naming",
                "java.net.http",
                "java.management",
                "java.security.jgss",
                "jdk.crypto.cryptoki",
                "jdk.security.auth",
                "java.desktop"
            )
            packageName = "Beemio"
            packageVersion = appVersion
            windows {
                menuGroup = "Beemio"
                upgradeUuid = "3b8e6f14-92c7-4d0a-b5e1-7c4a2f9d6e30"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                iconFile.set(project.file("icons/beemio.ico"))
            }
            linux {
                packageName = "beemio"
                menuGroup = "Utility"
                appCategory = "Utility"
                debMaintainer = "Stade Development <contact@stade.dev>"
                appRelease = "1"
                shortcut = true
                iconFile.set(project.file("icons/beemio.png"))
            }
            macOS {
                bundleID = "dev.stade.beemio"
                System.getenv("MAC_SIGNING_IDENTITY")?.takeIf { it.isNotBlank() }?.let { id ->
                    signing {
                        sign.set(true)
                        identity.set(id)
                    }
                    notarization {
                        appleID.set(System.getenv("MAC_NOTARY_APPLE_ID"))
                        password.set(System.getenv("MAC_NOTARY_PASSWORD"))
                        teamID.set(System.getenv("MAC_NOTARY_TEAM_ID"))
                    }
                }
                packageVersion = macAppVersion
                packageBuildVersion = appVersionCode.toString()
                iconFile.set(project.file("icons/beemio.icns"))
                infoPlist {
                    extraKeysRawXml = """
                        <key>CFBundleDocumentTypes</key>
                        <array>
                            <dict>
                                <key>CFBundleTypeName</key>
                                <string>Any file</string>
                                <key>CFBundleTypeRole</key>
                                <string>Viewer</string>
                                <key>LSHandlerRank</key>
                                <string>Alternate</string>
                                <key>LSItemContentTypes</key>
                                <array>
                                    <string>public.item</string>
                                </array>
                            </dict>
                        </array>
                    """.trimIndent()
                }
            }
        }
    }
}


val torBundleVersion: String = providers.gradleProperty("tor.bundle.version").getOrElse("15.0.23")
val torDistBase = "https://archive.torproject.org/tor-package-archive/torbrowser"

data class TorPlatform(val key: String, val triple: String, val shaProp: String)

val torPlatforms = listOf(
    TorPlatform("windows-x86_64", "windows-x86_64", "tor.sha256.windows.x86_64"),
    TorPlatform("linux-x86_64", "linux-x86_64", "tor.sha256.linux.x86_64"),
    TorPlatform("macos-x86_64", "macos-x86_64", "tor.sha256.macos.x86_64"),
    TorPlatform("macos-aarch64", "macos-aarch64", "tor.sha256.macos.aarch64")
)

val torBinariesRoot = layout.buildDirectory.dir("torBinaries/tor")

val downloadTorBinaries by tasks.registering {
    group = "tor"
    description = "Downloads and extracts the Tor Expert Bundle for each desktop platform."
    val outRoot = torBinariesRoot
    doNotTrackState("Tor binaries are large external downloads managed via version markers.")
    inputs.property("torVersion", torBundleVersion)
    outputs.upToDateWhen {
        val rootDir = outRoot.get().asFile
        torPlatforms.all { plat ->
            rootDir.resolve("${plat.key}/.ok-$torBundleVersion").exists()
        }
    }
    doLast {
        val rootDir = outRoot.get().asFile
        rootDir.mkdirs()
        torPlatforms.forEach { plat ->
            val targetDir = rootDir.resolve(plat.key)
            val marker = targetDir.resolve(".ok-$torBundleVersion")
            if (marker.exists()) return@forEach
            targetDir.deleteRecursively()
            targetDir.mkdirs()
            val fname = "tor-expert-bundle-${plat.triple}-$torBundleVersion.tar.gz"
            val urlStr = "$torDistBase/$torBundleVersion/$fname"
            logger.lifecycle("Downloading $urlStr")
            val tmp = File.createTempFile("tor-bundle-${plat.key}-", ".tar.gz")
            try {
                URI(urlStr).toURL().openStream().use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out) }
                }
                val actualSha = MessageDigest.getInstance("SHA-256")
                    .digest(tmp.readBytes())
                    .joinToString("") { byte -> "%02x".format(byte) }
                val expected = providers.gradleProperty(plat.shaProp).orNull?.trim()?.takeIf { it.isNotEmpty() }
                if (expected == null) {
                    logger.warn("[tor] ${plat.key} SHA-256 NOT pinned. Actual=$actualSha  -> set ${plat.shaProp} in gradle.properties")
                } else if (!expected.equals(actualSha, ignoreCase = true)) {
                    throw GradleException("Tor binary ${plat.key} hash mismatch. expected=$expected actual=$actualSha")
                }
                copy {
                    from(tarTree(resources.gzip(tmp)))
                    into(targetDir)
                }
                marker.writeText(actualSha)
            } finally {
                tmp.delete()
            }
        }
    }
}

tasks.matching { it.name == "desktopProcessResources" || it.name == "jvmProcessResources" }.configureEach {
    dependsOn(downloadTorBinaries)
}

data class AndroidTorAbi(val bundleTriple: String, val abi: String, val shaProp: String)

val androidTorAbis = listOf(
    AndroidTorAbi("android-aarch64", "arm64-v8a", "tor.sha256.android.aarch64"),
    AndroidTorAbi("android-armv7", "armeabi-v7a", "tor.sha256.android.armv7"),
    AndroidTorAbi("android-x86_64", "x86_64", "tor.sha256.android.x86_64"),
    AndroidTorAbi("android-x86", "x86", "tor.sha256.android.x86")
)

val androidTorRoot = layout.buildDirectory.dir("torAndroid")

val downloadAndroidTorBinaries by tasks.registering {
    group = "tor"
    description = "Downloads Tor Expert Bundle for Android ABIs and stages jniLibs + assets."
    val outRoot = androidTorRoot
    doNotTrackState("Tor binaries are large external downloads managed via version markers.")
    inputs.property("torVersion", torBundleVersion)
    outputs.upToDateWhen {
        val rootDir = outRoot.get().asFile
        val assetsOk = rootDir.resolve("assets/tor/geoip").exists() && rootDir.resolve("assets/tor/geoip6").exists()
        assetsOk && androidTorAbis.all { abi ->
            rootDir.resolve("jniLibs/${abi.abi}/libtor.so").exists() &&
                rootDir.resolve("jniLibs/${abi.abi}/.ok-$torBundleVersion").exists()
        }
    }
    doLast {
        val rootDir = outRoot.get().asFile
        val jniLibsDir = rootDir.resolve("jniLibs")
        val assetsDir = rootDir.resolve("assets/tor")
        jniLibsDir.mkdirs()
        assetsDir.mkdirs()
        androidTorAbis.forEach { abi ->
            val jniDir = jniLibsDir.resolve(abi.abi)
            val marker = jniDir.resolve(".ok-$torBundleVersion")
            if (marker.exists() && jniDir.resolve("libtor.so").exists()) return@forEach
            jniDir.deleteRecursively()
            jniDir.mkdirs()
            val fname = "tor-expert-bundle-${abi.bundleTriple}-$torBundleVersion.tar.gz"
            val urlStr = "$torDistBase/$torBundleVersion/$fname"
            logger.lifecycle("Downloading $urlStr")
            val tmp = File.createTempFile("tor-android-${abi.abi}-", ".tar.gz")
            try {
                URI(urlStr).toURL().openStream().use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out) }
                }
                val actualSha = MessageDigest.getInstance("SHA-256")
                    .digest(tmp.readBytes())
                    .joinToString("") { byte -> "%02x".format(byte) }
                val expected = providers.gradleProperty(abi.shaProp).orNull?.trim()?.takeIf { it.isNotEmpty() }
                if (expected == null) {
                    logger.warn("[tor-android] ${abi.abi} SHA-256 NOT pinned. Actual=$actualSha")
                } else if (!expected.equals(actualSha, ignoreCase = true)) {
                    throw GradleException("Android Tor binary ${abi.abi} hash mismatch. expected=$expected actual=$actualSha")
                }
                val extractDir = File.createTempFile("tor-android-${abi.abi}-extract", "").apply {
                    delete(); mkdirs()
                }
                try {
                    copy {
                        from(tarTree(resources.gzip(tmp)))
                        into(extractDir)
                    }
                    val torBin = sequenceOf(
                        extractDir.resolve("tor/tor"),
                        extractDir.resolve("tor/libTor.so"),
                        extractDir.resolve("tor/libtor.so"),
                        extractDir.resolve("tor")
                    ).firstOrNull { it.isFile }
                        ?: throw GradleException("tor binary not found in bundle for ${abi.abi}")
                    torBin.copyTo(jniDir.resolve("libtor.so"), overwrite = true)
                    val lyrebirdBin = sequenceOf(
                        extractDir.resolve("tor/pluggable_transports/lyrebird"),
                        extractDir.resolve("pluggable_transports/lyrebird")
                    ).firstOrNull { it.isFile }
                    if (lyrebirdBin != null) {
                        lyrebirdBin.copyTo(jniDir.resolve("liblyrebird.so"), overwrite = true)
                    }
                    listOf("geoip", "geoip6").forEach { gn ->
                        val candidate = sequenceOf(
                            extractDir.resolve("data/$gn"),
                            extractDir.resolve("tor/$gn"),
                            extractDir.resolve(gn)
                        ).firstOrNull { it.isFile }
                        if (candidate != null) candidate.copyTo(assetsDir.resolve(gn), overwrite = true)
                    }
                } finally {
                    extractDir.deleteRecursively()
                }
                marker.writeText(actualSha)
            } finally {
                tmp.delete()
            }
        }
    }
}

tasks.matching {
    val n = it.name
    n.startsWith("merge") && (n.endsWith("JniLibFolders") || n.endsWith("Assets") || n.endsWith("Resources")) ||
        n == "preBuild" || n == "generateDebugAssets" || n == "generateReleaseAssets"
}.configureEach {
    dependsOn(downloadAndroidTorBinaries)
}

tasks.register<JavaExec>("torEndToEnd") {
    group = "verification"
    description = "Runs Beemio instances against the real Tor network and exercises pairing, ring sync, transfers and beam links."
    dependsOn("desktopTestClasses", "desktopProcessResources")
    val test = kotlin.targets.getByName("desktop").compilations.getByName("test")
    classpath = files(test.output.allOutputs, test.runtimeDependencyFiles)
    mainClass.set("dev.stade.beemio.e2e.TorEndToEndKt")
    args((project.findProperty("e2e") as String?)?.split(",") ?: emptyList<String>())
    workingDir = layout.buildDirectory.dir("tor-e2e").get().asFile.also { it.mkdirs() }
}

tasks.register<JavaExec>("renderScreens") {
    group = "verification"
    description = "Renders key screens to PNG files for visual review."
    dependsOn("desktopTestClasses", "desktopProcessResources")
    val test = kotlin.targets.getByName("desktop").compilations.getByName("test")
    classpath = files(test.output.allOutputs, test.runtimeDependencyFiles)
    mainClass.set("dev.stade.beemio.render.RenderScreensKt")
    args((project.findProperty("out") as String?) ?: layout.buildDirectory.dir("renders").get().asFile.path)
}

tasks.register<JavaExec>("releaseTool") {
    group = "distribution"
    description = "Generates the release signing key, or signs and verifies a folder of release assets."
    dependsOn("desktopTestClasses", "desktopProcessResources")
    val test = kotlin.targets.getByName("desktop").compilations.getByName("test")
    classpath = files(test.output.allOutputs, test.runtimeDependencyFiles)
    mainClass.set("dev.stade.beemio.release.ReleaseToolKt")
    args(((project.findProperty("releaseArgs") as String?) ?: "").split(' ').filter { it.isNotBlank() })
}

tasks.matching { it.name == "assembleRelease" || it.name == "bundleRelease" }.configureEach {
    doFirst {
        if (System.getenv("CI") != null && System.getenv("BEEMIO_KEYSTORE_FILE") == null) {
            throw GradleException("CI release builds need BEEMIO_KEYSTORE_FILE; refusing to ship a debug-signed APK")
        }
    }
}
