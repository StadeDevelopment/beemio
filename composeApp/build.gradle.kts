import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.util.Locale
import java.util.Properties
import java.net.URI
import java.nio.file.Files
import java.security.MessageDigest
import org.jetbrains.compose.desktop.application.tasks.AbstractJLinkTask
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask

val appVersion = "27.1.0"
val appVersionCode = 3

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
val stadeCoreRevision = "824034e47f7a1c3993df8bed11c21a822aa5b980"
extensions.extraProperties["desktopCoreRevision"] = stadeCoreRevision
apply(from = stadeCoreSdkDir.get().parentFile.resolve("tools/stage-kotlin-desktop.gradle.kts"))

val beemioCoreSmoke = providers.gradleProperty("beemioCoreSmoke").orNull == "true"
extensions.extraProperties["androidCoreRevision"] = stadeCoreRevision
extensions.extraProperties["androidCoreAbis"] =
    if (beemioCoreSmoke) "arm64-v8a,x86_64" else "arm64-v8a,x86_64,armeabi-v7a,x86"
apply(from = stadeCoreSdkDir.get().parentFile.resolve("tools/stage-kotlin-android.gradle.kts"))

dependencyLocking {
    lockAllConfigurations()
}

val stadeCoreBindingsSha256 = "1c9e44117e19ac7e7532630300dcb2b062d51cbb0b0c9303b389cf0993b47976"
val stadeCoreLoaderSha256 = "aef1b72303384b110fba0b6be6595a8f630ecac7cb517936a49547de8d7a6625"
val stadeCoreAndroidAbiSha256 = mapOf(
    "arm64-v8a_sha256" to "8dc7d096956d6565fc6b4e52380c993b1edaee0963cb01d1b60a84109d5873c0",
    "x86_64_sha256" to "4889646e210110210d8e9774fd68de55ecf9abf1c3c548f6686e1705cb838581",
    "armeabi-v7a_sha256" to "57c74b03a3ba01ef99b701bdf6c9d70a7af359b906a35c18861ae281b887296a",
    "x86_sha256" to "9541e586ededa5d62c07169b9bd937f1ef077f99cbb4e2785ef4b2dbbc774be5"
)
val intelMacBuildHost: Boolean =
    System.getProperty("os.name").lowercase(Locale.ROOT).contains("mac") && System.getProperty("os.arch") == "x86_64"
val stadeCoreMacosSha256 = if (intelMacBuildHost) {
    "a56015e7ef3585397f6f0a24fcd8b22aff1907d1f44ac094353c83b2cb3b2288"
} else {
    "f6cc22f011ec8b99c27cc8941eed779068b36b9a005aa6c21fd818291a23aae6"
}
val desktopPackagingTask = Regex(
    "^(createDistributable|createReleaseDistributable|runDistributable|package(Release)?(Dmg|Pkg|Exe|Msi|Deb|Rpm|DistributionForCurrentOS|UberJarForCurrentOS)|notarize.*|checkNotarizationStatus.*)$"
)
val androidReleaseTask = Regex("^(assemble|bundle|package|install)Release$")

fun requireStadeCoreProvenance(kind: String, relativePath: String, libraries: Map<String, String?>) {
    val provenanceFile = stadeCoreSdkDir.get().resolve(relativePath)
    if (!provenanceFile.isFile) {
        throw GradleException("$kind release build requires the verified Stade Core SDK: $provenanceFile is missing")
    }
    val provenance = Properties().apply { provenanceFile.inputStream().use { load(it) } }
    mapOf(
        "revision" to stadeCoreRevision,
        "uniffi" to "0.31.0",
        "bindings_sha256" to stadeCoreBindingsSha256,
        "loader_sha256" to stadeCoreLoaderSha256
    ).forEach { (key, value) ->
        if (provenance.getProperty(key) != value) {
            throw GradleException("$kind release build rejected: Stade Core $key is ${provenance.getProperty(key)}, expected $value")
        }
    }
    libraries.forEach { (key, pinned) ->
        val actual = provenance.getProperty(key).orEmpty()
        if (!Regex("[0-9a-f]{64}").matches(actual) || (pinned != null && actual != pinned)) {
            throw GradleException("$kind release build rejected: Stade Core $key is not the accepted native library")
        }
    }
}

gradle.taskGraph.whenReady {
    val scheduled = allTasks.filter { it.project == project }.map { it.name }
    if (scheduled.any { desktopPackagingTask.matches(it) }) {
        val macos = System.getProperty("os.name").lowercase().contains("mac")
        requireStadeCoreProvenance("Desktop", "kotlin-provenance.properties", mapOf("library_sha256" to if (macos) stadeCoreMacosSha256 else null))
    }
    if (scheduled.any { androidReleaseTask.matches(it) }) {
        requireStadeCoreProvenance("Android", "kotlin-android/provenance.properties", stadeCoreAndroidAbiSha256)
    }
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
            kotlin.srcDir(stadeCoreSdkDir.map { it.resolve("generated/kotlin") })
            dependencies {
                implementation(libs.bouncycastle)
                implementation(libs.ktor.client.core)
                implementation(libs.ktor.client.cio)
                implementation(libs.zxing.core)
            }
        }
        val androidMain by getting {
            dependencies {
                implementation("net.java.dev.jna:jna:5.18.1@aar")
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
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation(libs.kotlinx.coroutines.swing)
                runtimeOnly(libs.slf4j.nop)
                implementation("net.java.dev.jna:jna:5.14.0")
                implementation("net.java.dev.jna:jna-platform:5.14.0")
            }
            resources.srcDir(layout.buildDirectory.dir("torBinaries"))
            resources.srcDir(tasks.named("stageStadeCoreNative"))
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

val playStore = providers.gradleProperty("beemio.playStore").orNull == "true"

android {
    namespace = "dev.stade.beemio"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.stade.beemio"
        ndk.abiFilters += (extensions.extraProperties["androidCoreAbis"] as String).split(",")
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("boolean", "PLAY_STORE", playStore.toString())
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
            val unsignedRelease = providers.gradleProperty("beemio.unsignedRelease").orNull == "true"
            if (unsignedRelease && ksPath != null) {
                throw GradleException("An unsigned release build cannot also use a release keystore")
            }
            signingConfig = when {
                ksPath != null -> signingConfigs.getByName("release")
                unsignedRelease -> null
                else -> signingConfigs.getByName("debug")
            }
        }
        debug {
            if (beemioCoreSmoke) applicationIdSuffix = ".coresmoke"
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
        jniLibs.keepDebugSymbols += "**/libstade_core_ffi.so"
    }
    if (playStore) {
        listOf("debug", "release").forEach { sourceSets[it].manifest.srcFile("src/androidPlayStore/AndroidManifest.xml") }
    }
    sourceSets["main"].jniLibs.srcDir(tasks.named("stageAndroidStadeCore"))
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
                if (intelMacBuildHost) minimumSystemVersion = "11.0"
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


val torBundleVersion: String = providers.gradleProperty("tor.bundle.version").getOrElse("15.0.26")
val torDistBase = "https://archive.torproject.org/tor-package-archive/torbrowser"

data class TorPlatform(val key: String, val triple: String, val shaProp: String)

val torPlatforms = listOf(
    TorPlatform("windows-x86_64", "windows-x86_64", "tor.sha256.windows.x86_64"),
    TorPlatform("linux-x86_64", "linux-x86_64", "tor.sha256.linux.x86_64"),
    TorPlatform("macos-x86_64", "macos-x86_64", "tor.sha256.macos.x86_64"),
    TorPlatform("macos-aarch64", "macos-aarch64", "tor.sha256.macos.aarch64")
)

val torBinariesRoot = layout.buildDirectory.dir("torBinaries/tor")

val hostTorPlatformKey: String = run {
    val os = System.getProperty("os.name").lowercase(Locale.ROOT)
    val arch = System.getProperty("os.arch").lowercase(Locale.ROOT)
    val osKey = when {
        "win" in os -> "windows"
        "mac" in os || "darwin" in os -> "macos"
        else -> "linux"
    }
    val archKey = if (arch == "aarch64" || arch == "arm64") "aarch64" else "x86_64"
    "$osKey-$archKey"
}

val packagedTorPlatforms = torPlatforms.filter { it.key == hostTorPlatformKey }

val downloadTorBinaries by tasks.registering {
    group = "tor"
    description = "Downloads and extracts the Tor Expert Bundle for each desktop platform."
    val outRoot = torBinariesRoot
    doNotTrackState("Tor binaries are large external downloads managed via version markers.")
    inputs.property("torVersion", torBundleVersion)
    inputs.property("torPlatform", hostTorPlatformKey)
    outputs.upToDateWhen {
        val rootDir = outRoot.get().asFile
        packagedTorPlatforms.isNotEmpty() &&
            rootDir.listFiles().orEmpty().map { it.name }.toSet() == packagedTorPlatforms.map { it.key }.toSet() &&
            packagedTorPlatforms.all { plat ->
                rootDir.resolve(plat.key).listFiles().orEmpty().filter { it.name.startsWith(".ok-") }.map { it.name } == listOf(".ok-$torBundleVersion")
            }
    }
    doLast {
        if (packagedTorPlatforms.isEmpty()) {
            throw GradleException("No embedded Tor bundle for host platform $hostTorPlatformKey")
        }
        val rootDir = outRoot.get().asFile
        rootDir.mkdirs()
        rootDir.listFiles().orEmpty().filter { candidate -> packagedTorPlatforms.none { it.key == candidate.name } }.forEach { it.deleteRecursively() }
        packagedTorPlatforms.forEach { plat ->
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
                    throw GradleException("Tor binary ${plat.key} has no pinned SHA-256; set ${plat.shaProp} in gradle.properties")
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
                    throw GradleException("Android Tor binary ${abi.abi} has no pinned SHA-256; set ${abi.shaProp} in gradle.properties")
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


androidComponents.beforeVariants(androidComponents.selector().withBuildType("release")) {
    if (beemioCoreSmoke) it.enable = false
}

dependencies {
    constraints {
        listOf("androidMainImplementation", "androidUnitTestImplementation", "androidInstrumentedTestImplementation").forEach { configuration ->
            add(configuration, "androidx.autofill:autofill:${libs.versions.androidx.autofill.get()}")
            add(configuration, "androidx.customview:customview:${libs.versions.androidx.customview.get()}")
        }
    }
}

compose.resources {
    packageOfResClass = "dev.stade.beemio.resources"
    publicResClass = false
    generateResClass = always
}

val licenseInventoryDirectory = layout.projectDirectory.dir("src/commonMain/composeResources/files/licenses")

val verifyLicenseInventory by tasks.registering {
    group = "verification"
    description = "Fails when the shipped license inventory differs from the resolved runtime components or its own text files."
    val inventoryRoot = licenseInventoryDirectory.asFile
    val androidRuntime = configurations.named("releaseRuntimeClasspath")
    val desktopRuntime = configurations.named("desktopRuntimeClasspath")
    inputs.dir(inventoryRoot)
    doLast {
        @Suppress("UNCHECKED_CAST")
        val inventory = groovy.json.JsonSlurper().parse(inventoryRoot.resolve("inventory.json")) as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val texts = inventory["texts"] as Map<String, Map<String, String>>
        @Suppress("UNCHECKED_CAST")
        val components = inventory["components"] as List<Map<String, Any?>>
        val problems = mutableListOf<String>()
        fun strings(component: Map<String, Any?>, key: String): List<String> {
            @Suppress("UNCHECKED_CAST")
            return (component[key] as List<String>?).orEmpty()
        }
        val listed = components.flatMap { strings(it, "modules") }.toSet()
        val platform = components.flatMap { strings(it, "platformModules") }.toSet()
        val resolved = listOf(androidRuntime.get(), desktopRuntime.get()).flatMap { configuration ->
            configuration.incoming.resolutionResult.allComponents.mapNotNull { it.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier }
                .map { "${it.group}:${it.module}:${it.version}" }
        }.toSet()
        (resolved - listed - platform).sorted().forEach { problems += "runtime component missing from the license inventory: $it" }
        (listed - resolved).sorted().forEach { problems += "license inventory lists a component that is not shipped: $it" }
        val referenced = components.flatMap { strings(it, "texts") }.toSet()
        (referenced - texts.keys).sorted().forEach { problems += "component refers to an unknown text: $it" }
        (texts.keys - referenced).sorted().forEach { problems += "license text is not used by any component: $it" }
        val textRoot = inventoryRoot.resolve("texts")
        val present = textRoot.walkTopDown().filter { it.isFile }.map { it.relativeTo(textRoot).invariantSeparatorsPath }.toSet()
        (present - texts.keys).sorted().forEach { problems += "unlisted file in the license texts: $it" }
        texts.forEach { (path, record) ->
            val file = textRoot.resolve(path)
            if (!file.isFile) {
                problems += "listed license text is missing: $path"
            } else {
                val actual = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
                if (actual != record["sha256"]) problems += "license text digest differs: $path"
            }
        }
        val extra = inventoryRoot.listFiles().orEmpty().map { it.name }.toSet() - setOf("inventory.json", "texts")
        extra.sorted().forEach { problems += "unexpected file in the license inventory: $it" }
        if (problems.isNotEmpty()) throw GradleException(problems.joinToString("\n"))
    }
}

tasks.matching { it.name == "assembleRelease" || it.name == "bundleRelease" || it.name == "check" || it.name.startsWith("package") }.configureEach {
    dependsOn(verifyLicenseInventory)
}

if (intelMacBuildHost) {
    tasks.withType<AbstractJPackageTask>().configureEach {
        when (name) {
            "createDistributable", "createReleaseDistributable" -> doLast {
                sealIntelBundle(destinationDir.get().asFile.resolve("Beemio.app"))
            }
            "packageDmg", "packageReleaseDmg" -> doLast {
                val directory = destinationDir.get().asFile
                val intelImage = directory.resolve("Beemio-Intel-$macAppVersion.dmg")
                if (!directory.resolve("Beemio-$macAppVersion.dmg").renameTo(intelImage)) {
                    throw GradleException("Cannot name the Intel disk image $intelImage")
                }
            }
        }
    }
}

fun isThinMachO(file: File): Boolean =
    file.inputStream().use { it.readNBytes(4) }.contentEquals(byteArrayOf(0xcf.toByte(), 0xfa.toByte(), 0xed.toByte(), 0xfe.toByte()))

fun runCodesign(arguments: List<String>, failure: String) {
    val process = ProcessBuilder(listOf("/usr/bin/codesign") + arguments).redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().readText()
    if (process.waitFor() != 0) throw GradleException("$failure: $output")
}

fun sealIntelBundle(app: File) {
    require(app.isDirectory) { "The macOS app bundle was not produced" }
    if (!System.getenv("MAC_SIGNING_IDENTITY").isNullOrBlank()) return
    val rights = listOf("allow-jit", "allow-unsigned-executable-memory", "disable-library-validation")
    val entitlements = layout.buildDirectory.file("macos/unsigned.entitlements").get().asFile
    entitlements.parentFile.mkdirs()
    entitlements.writeText(
        rights.joinToString(
            "",
            """<?xml version="1.0" encoding="UTF-8"?><plist version="1.0"><dict>""",
            "</dict></plist>"
        ) { "<key>com.apple.security.cs.$it</key><true/>" }
    )
    val launchers = app.resolve("Contents/MacOS")
    val natives = app.walkTopDown()
        .filter { it.isFile && !Files.isSymbolicLink(it.toPath()) && it.parentFile != launchers && isThinMachO(it) }
        .sortedByDescending { it.path.count { character -> character == File.separatorChar } }
        .toList()
    (natives + app.resolve("Contents/runtime") + app).forEach { target ->
        val rightsArguments = if (target.canExecute()) listOf("--entitlements", entitlements.absolutePath) else emptyList()
        runCodesign(
            listOf("--force", "--sign", "-", "--timestamp=none", "--options", "runtime") + rightsArguments + target.absolutePath,
            "Cannot seal ${target.name} in the Intel bundle"
        )
    }
    runCodesign(listOf("--verify", "--deep", "--strict", app.absolutePath), "The sealed Intel bundle does not verify")
}

val packagingArchitecture: String = System.getProperty("os.arch")
tasks.withType<AbstractJLinkTask>().configureEach {
    inputs.property("packagingArchitecture", packagingArchitecture)
}
tasks.withType<AbstractJPackageTask>().configureEach {
    inputs.property("packagingArchitecture", packagingArchitecture)
}
