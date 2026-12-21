import com.android.build.gradle.internal.tasks.factory.dependsOn
import com.google.firebase.crashlytics.buildtools.gradle.CrashlyticsExtension
import com.google.firebase.crashlytics.buildtools.gradle.CrashlyticsPlugin
import com.google.gms.googleservices.GoogleServicesPlugin
import java.io.BufferedReader
import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.kapt)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.jetbrainsKotlinAndroid)
    alias(libs.plugins.navigation)
}

fun loadBrandConfig(brandId: String): Map<String, Any> {
    val repoRoot = rootProject.layout.projectDirectory.asFile
    val brandDir = repoRoot.resolve("brands").resolve(brandId)
    val propsFile = brandDir.resolve("brand.properties")
    if (!propsFile.isFile) {
        error("Brand '$brandId' not found: ${propsFile.absolutePath}")
    }
    val props = Properties()
    propsFile.inputStream().use { props.load(it) }
    return mapOf(
        "brandId" to brandId,
        "brandDir" to brandDir,
        "props" to props,
        "brandIdKey" to props.getProperty("brand.id", brandId),
        "displayName" to props.getProperty("brand.displayName", brandId),
        "applicationId" to (
            props.getProperty("applicationId")
            ?: error("applicationId missing in ${propsFile.absolutePath}")
        ),
        "versionNameBase" to props.getProperty("versionNameBase", "6.3.0"),
        "versionNameSuffix" to props.getProperty("versionNameSuffix", brandId),
        "versionCode" to props.getProperty("versionCode", "1").toInt(),
        "catalogBaseUrl" to props.getProperty("catalog.baseUrl", "https://dns.xdexboard.com"),
        "catalogRootCaAsset" to props.getProperty("catalog.rootCaAsset", "xmobile_catalog_root_ca.pem"),
        "defaultSipTransport" to props.getProperty("defaultSipTransport", "TCP"),
        "installUrl" to props.getProperty("install.url", ""),
        "updateUrl" to props.getProperty("update.url", ""),
        "keystoreProperties" to props.getProperty("keystore.properties", "keystore.properties"),
        "uploadEnabled" to props.getProperty("upload.enabled", "false").toBoolean(),
        "uploadRemote" to props.getProperty("upload.remote", ""),
        "uploadRemoteDir" to props.getProperty("upload.remoteDir", ""),
        "uploadKeepHistory" to props.getProperty("upload.keepHistory", "true").toBoolean(),
        "uploadHistoryDir" to props.getProperty("upload.historyDir", ""),
        "pushCompatibleDomains" to props.getProperty("push.compatibleDomains", ""),
        "githubRepo" to props.getProperty("github.repo", ""),
        "donateUrl" to props.getProperty("donate.url", ""),
        "updatePageUrl" to props.getProperty("updatePage.url", ""),
    )
}

val brandName: String = providers.gradleProperty("brand").orElse("solsip").get()
val brand: Map<String, Any> = loadBrandConfig(brandName)
val brandDir = brand["brandDir"] as java.io.File

// XMobile platform — SIP client for Flexisip; brand overlay under ./brands/<id>/
val packageName = brand["applicationId"] as String
val brandVersionName = brand["versionNameBase"] as String
val brandVersionCode = brand["versionCode"] as Int
val useDifferentPackageNameForDebugBuild = false

println("Brand flavor: [$brandName] applicationId=[$packageName] version=[$brandVersionName]")

val sdkPath = providers.gradleProperty("LinphoneSdkBuildDir").get()
val googleServices = File(projectDir.absolutePath + "/google-services.json")
val linphoneLibs = File("$sdkPath/libs/")
val linphoneDebugLibs = File("$sdkPath/libs-debug/")

/**
 * Package names described by google-services.json.
 *
 * The Google Services plugin creates one task per variant (process<Variant>GoogleServices) and fails
 * it when the applicationId of that variant has no client in the file. Since the file is shared by
 * every brand, each brand that is not listed there must skip the plugin instead of failing the build.
 */
fun googleServicesPackageNames(file: File): Set<String> {
    if (!file.isFile) return emptySet()
    return try {
        val parsed = groovy.json.JsonSlurper().parseText(file.readText()) as Map<*, *>
        val clients = parsed["client"] as? List<*> ?: emptyList<Any>()
        clients.mapNotNull { client ->
            val info = (client as? Map<*, *>)?.get("client_info") as? Map<*, *>
            val androidInfo = info?.get("android_client_info") as? Map<*, *>
            androidInfo?.get("package_name") as? String
        }.toSet()
    } catch (exception: Exception) {
        error("Could not read ${file.absolutePath}: ${exception.message}")
    }
}

val googleServicesPackages = googleServicesPackageNames(googleServices)
val firebaseConfiguredForBrand = packageName in googleServicesPackages
val firebaseCloudMessagingAvailable = firebaseConfiguredForBrand
val crashlyticsAvailable = firebaseConfiguredForBrand && linphoneLibs.exists() && linphoneDebugLibs.exists()

if (firebaseCloudMessagingAvailable) {
    println("google-services.json found, enabling Firebase CloudMessaging feature")
    apply<GoogleServicesPlugin>()
} else if (googleServices.isFile) {
    println(
        "google-services.json has no client for applicationId [$packageName], disabling Firebase " +
            "CloudMessaging for flavor [$brandName]; clients in the file: " +
            googleServicesPackages.sorted().joinToString(", ").ifEmpty { "none" }
    )
} else {
    println("google-services.json not found, disabling Firebase CloudMessaging feature")
}
if (crashlyticsAvailable) {
    println("google-services.json found and Linphone SDK libs-debug folder found, enabling Crashlytics feature")
    apply<CrashlyticsPlugin>()
} else {
    println(
        "Crashlytics has been disabled: google-services client for [$packageName]=" +
            "$firebaseConfiguredForBrand, Linphone SDK libs folder=${linphoneLibs.exists()}, " +
            "libs-debug folder=${linphoneDebugLibs.exists()}"
    )
}

var gitVersion = "6.3.0-alpha"
var gitBranch = ""
try {
    val gitDescribe = ProcessBuilder()
        .command("git", "describe", "--abbrev=0")
        .directory(project.rootDir)
        .start()
        .inputStream.bufferedReader().use(BufferedReader::readText)
        .trim()
    println("Git describe: $gitDescribe")

    val gitCommitsCount = ProcessBuilder()
        .command("git", "rev-list", "$gitDescribe..HEAD", "--count")
        .directory(project.rootDir)
        .start()
        .inputStream.bufferedReader().use(BufferedReader::readText)
        .trim()
    println("Git commits count: $gitCommitsCount")

    val gitCommitHash = ProcessBuilder()
        .command("git", "rev-parse", "--short", "HEAD")
        .directory(project.rootDir)
        .start()
        .inputStream.bufferedReader().use(BufferedReader::readText)
        .trim()
    println("Git commit hash: $gitCommitHash")

    gitBranch = ProcessBuilder()
        .command("git", "name-rev", "--name-only", "HEAD")
        .directory(project.rootDir)
        .start()
        .inputStream.bufferedReader().use(BufferedReader::readText)
        .trim()
    println("Git branch name: $gitBranch")

    gitVersion =
        if (gitDescribe.isBlank()) {
            "6.3.0-xmobile+$gitCommitHash"
        } else if (gitCommitsCount.toInt() == 0) {
            gitDescribe
        } else {
            "$gitDescribe.$gitCommitsCount+$gitCommitHash"
        }
} catch (e: Exception) {
    println("Git not found [$e], using $gitVersion")
}
println("Computed git version: $gitVersion")

configurations {
    implementation { isCanBeResolved = true }
}

tasks.register("linphoneSdkSource") {
    doLast {
        configurations.implementation.get().incoming.resolutionResult.allComponents.forEach {
            if (it.id.displayName.contains("linphone-sdk-android")) {
                println("Linphone SDK used is ${it.moduleVersion?.version}")
            }
        }
    }
}
project.tasks.preBuild.dependsOn("linphoneSdkSource")

android {
    namespace = "org.linphone"
    compileSdk = 37

    defaultConfig {
        minSdk = 28
        targetSdk = 36
        ndk {
            //noinspection ChromeOsAbiSupport
            // armeabi-v7a removed: <1% of Android devices, ARM64 is standard
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
        externalNativeBuild {
            cmake {
                cppFlags += ""
                arguments += listOf("-DANDROID_STL=c++_shared")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    flavorDimensions += "brand"
    productFlavors {
        create(brandName) {
            dimension = "brand"
            applicationId = packageName
            versionCode = brandVersionCode
            versionName = brandVersionName
            manifestPlaceholders["appAuthRedirectScheme"] = packageName
            buildConfigField("String", "BRAND_ID", "\"${brand["brandIdKey"]}\"")
            buildConfigField("String", "BRAND_DISPLAY_NAME", "\"${brand["displayName"]}\"")
            buildConfigField("String", "BRAND_CATALOG_BASE_URL", "\"${brand["catalogBaseUrl"]}\"")
            buildConfigField("String", "BRAND_CATALOG_CA_ASSET", "\"${brand["catalogRootCaAsset"]}\"")
            buildConfigField("String", "BRAND_DEFAULT_SIP_TRANSPORT", "\"${brand["defaultSipTransport"]}\"")
            buildConfigField("String", "BRAND_INSTALL_URL", "\"${brand["installUrl"]}\"")
            buildConfigField(
                "String",
                "PUSH_COMPATIBLE_DOMAINS",
                "\"${brand["pushCompatibleDomains"]}\""
            )
            buildConfigField("boolean", "FCM_AVAILABLE", "$firebaseCloudMessagingAvailable")
            buildConfigField("String", "BRAND_GITHUB_REPO", "\"${brand["githubRepo"]}\"")
            buildConfigField("String", "BRAND_DONATE_URL", "\"${brand["donateUrl"]}\"")
            buildConfigField("String", "BRAND_UPDATE_PAGE_URL", "\"${brand["updatePageUrl"]}\"")
        }
    }

    val brandAndroidDir = brandDir.resolve("android")
    sourceSets {
        getByName(brandName) {
            val resDir = brandAndroidDir.resolve("res")
            val assetsDir = brandAndroidDir.resolve("assets")
            if (resDir.isDirectory) {
                res.srcDir(resDir)
                println("Brand [$brandName] res overlay: ${resDir.absolutePath}")
            }
            if (assetsDir.isDirectory) {
                assets.srcDir(assetsDir)
                println("Brand [$brandName] assets overlay: ${assetsDir.absolutePath}")
            }
        }
    }

    applicationVariants.all {
        val variant = this
        variant.outputs
            .map { it as com.android.build.gradle.internal.api.BaseVariantOutputImpl }
            .forEach { output ->
                // Stable name for scripts: xmobile-debug.apk / xmobile-release.apk
                output.outputFileName = "${variant.flavorName}-${variant.buildType.name}.apk"
            }
    }

    val keystorePropertiesFile = rootProject.file(brand["keystoreProperties"] as String)
    val keystoreProperties = Properties()
    if (keystorePropertiesFile.isFile) {
        FileInputStream(keystorePropertiesFile).use { keystoreProperties.load(it) }
    }
    val releaseKeyStorePath = keystoreProperties.getProperty("storeFile").orEmpty()
    val releaseKeyStore =
        if (releaseKeyStorePath.isNotBlank()) project.file(releaseKeyStorePath) else null
    val hasReleaseKeystore = releaseKeyStore != null && releaseKeyStore.exists()

    signingConfigs {
        create("release") {
            if (hasReleaseKeystore) {
                storeFile = releaseKeyStore
                storePassword = keystoreProperties["storePassword"] as String
                keyAlias = keystoreProperties["keyAlias"] as String
                keyPassword = keystoreProperties["keyPassword"] as String
                println("Signing config release is using keystore [$storeFile]")
            } else {
                println("keystore.properties/storeFile not found — release will be signed with debug key")
            }
        }
    }

    buildTypes {
        getByName("debug") {
            if (useDifferentPackageNameForDebugBuild) {
                applicationIdSuffix = ".debug"
            }
            isDebuggable = true
            isJniDebuggable = true

            val appVersion = gitVersion
            val appBranch = gitBranch
            println("Debug flavor app version is [$appVersion], app branch is [$appBranch]")
            resValue("string", "linphone_app_version", appVersion)
            resValue("string", "linphone_app_branch", appBranch)
            if (useDifferentPackageNameForDebugBuild) {
                resValue("string", "file_provider", "$packageName.debug.fileprovider")
            } else {
                resValue("string", "file_provider", "$packageName.fileprovider")
            }
            resValue("string", "linphone_openid_callback_scheme", packageName)

            if (crashlyticsAvailable) {
                val path = File("$sdkPath/libs-debug/").toString()
                configure<CrashlyticsExtension> {
                    nativeSymbolUploadEnabled = true
                    unstrippedNativeLibsDir = path
                }
            }
            buildConfigField("Boolean", "CRASHLYTICS_ENABLED", crashlyticsAvailable.toString())
        }

        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.getByName(
                if (hasReleaseKeystore) "release" else "debug"
            )

            val appVersion = gitVersion
            val appBranch = gitBranch
            println("Release flavor app version is [$appVersion], app branch is [$appBranch]")
            resValue("string", "linphone_app_version", appVersion)
            resValue("string", "linphone_app_branch", appBranch)
            resValue("string", "file_provider", "$packageName.fileprovider")
            resValue("string", "linphone_openid_callback_scheme", packageName)

            if (crashlyticsAvailable) {
                val path = File("$sdkPath/libs-debug/").toString()
                configure<CrashlyticsExtension> {
                    nativeSymbolUploadEnabled = true
                    unstrippedNativeLibsDir = path
                }
            }
            buildConfigField("Boolean", "CRASHLYTICS_ENABLED", crashlyticsAvailable.toString())
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        dataBinding = true
        buildConfig = true
        resValues = true
    }

    lint {
        abortOnError = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.annotations)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraint.layout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.splashscreen)
    implementation(libs.androidx.telecom)
    implementation(libs.androidx.media)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.swiperefreshlayout)
    implementation(libs.androidx.slidingpanelayout)
    implementation(libs.androidx.window)
    implementation(libs.androidx.gridlayout)
    implementation(libs.androidx.security.crypto.ktx)
    implementation(libs.androidx.navigation.fragment.ktx)
    implementation(libs.androidx.navigation.ui.ktx)
    implementation(libs.androidx.emoji2)
    implementation(libs.androidx.car)

    // https://github.com/google/flexbox-layout/blob/main/LICENSE Apache v2.0
    implementation(libs.google.flexbox)
    // https://github.com/material-components/material-components-android/blob/master/LICENSE Apache v2.0
    implementation(libs.google.material)
    // To be able to parse native crash tombstone and print them with SDK logs the next time the app will start
    implementation(libs.google.protobuf)

    implementation(platform(libs.google.firebase.bom))
    implementation(libs.google.firebase.messaging)
    if (crashlyticsAvailable) {
        implementation(libs.google.firebase.crashlytics)
    } else {
        compileOnly(libs.google.firebase.crashlytics)
    }

    // https://github.com/coil-kt/coil/blob/main/LICENSE.txt Apache v2.0
    implementation(libs.coil)
    implementation(libs.coil.gif)
    implementation(libs.coil.svg)
    implementation(libs.coil.video)
    implementation(libs.coil.network.okhttp)
    implementation(libs.zxing.core)
    // https://github.com/tommybuonomo/dotsindicator/blob/master/LICENSE Apache v2.0
    implementation(libs.dots.indicator)
    // https://github.com/Baseflow/PhotoView/blob/master/LICENSE Apache v2.0
    implementation(libs.photoview)
    // https://github.com/openid/AppAuth-Android/blob/master/LICENSE Apache v2.0
    implementation(libs.openid.appauth)

    // Shizuku — on-device shell (uid 2000) execution for the Lab "Disable Doze" helper.
    // https://github.com/RikkaApps/Shizuku-API (MIT). 12.2.x keeps a public
    // Shizuku#newProcess(...); 13.x made it private (UserService-only). minSdk 28 → ok.
    // `provider` artifact carries rikka.shizuku.ShizukuProvider (declared in our manifest).
    implementation("dev.rikka.shizuku:api:12.2.0")
    implementation("dev.rikka.shizuku:provider:12.2.0")

    implementation(libs.linphone)

    implementation(libs.okhttp)

    // Google Play Services — Location API для точного определения города
    implementation("com.google.android.gms:play-services-location:21.3.0")

    testImplementation(libs.junit)
    testImplementation(libs.mockk)
}

configure<org.jlleitschuh.gradle.ktlint.KtlintExtension> {
    android.set(true)
    ignoreFailures.set(true)
    additionalEditorconfig.set(
        mapOf(
            "max_line_length" to "120",
            "ktlint_standard_max-line-length" to "disabled",
            "ktlint_standard_function-signature" to "disabled",
            "ktlint_standard_no-blank-line-before-rbrace" to "disabled",
            "ktlint_standard_no-empty-class-body" to "disabled",
            "ktlint_standard_annotation-spacing" to "disabled",
            "ktlint_standard_class-signature" to "disabled",
            "ktlint_standard_function-expression-body" to "disabled",
            "ktlint_standard_function-type-modifier-spacing" to "disabled",
            "ktlint_standard_if-else-wrapping" to "disabled",
            "ktlint_standard_argument-list-wrapping" to "disabled",
            "ktlint_standard_trailing-comma-on-call-site" to "disabled",
            "ktlint_standard_trailing-comma-on-declaration-site" to "disabled",
            "ktlint_standard_no-empty-first-line-in-class-body" to "disabled",
            "ktlint_standard_no-empty-first-line-in-method-block" to "disabled",
            "ktlint_standard_no-trailing-spaces" to "disabled",
            "ktlint_standard_no-blank-line-in-list" to "disabled",
            "ktlint_standard_no-multi-spaces" to "disabled",
            "ktlint_standard_try-catch-finally-spacing" to "disabled",
            "ktlint_standard_block-comment-initial-star-alignment" to "disabled",
            "ktlint_standard_spacing-between-declarations-with-comments" to "disabled",
            "ktlint_standard_no-consecutive-comments" to "disabled",
            "ktlint_standard_multiline-expression-wrapping" to "disabled",
            "ktlint_standard_parameter-list-wrapping" to "disabled",
            "ktlint_standard_comment-wrapping" to "disabled",
            "ktlint_standard_discouraged-comment-location" to "disabled",
            "ktlint_standard_string-template-indent" to "disabled",
            "ktlint_standard_parameter-list-spacing" to "disabled",
            "ktlint_standard_statement-wrapping" to "disabled",
            "ktlint_standard_import-ordering" to "disabled",
            "ktlint_standard_paren-spacing" to "disabled",
            "ktlint_standard_curly-spacing" to "disabled",
            "ktlint_standard_indent" to "disabled",
        )
    )
}
project.tasks.preBuild.dependsOn("ktlintFormat")

if (crashlyticsAvailable) {
    afterEvaluate {
        tasks.getByName("assembleDebug").finalizedBy(
            tasks.getByName("uploadCrashlyticsSymbolFileDebug"),
        )
        tasks.getByName("packageDebug").finalizedBy(
            tasks.getByName("uploadCrashlyticsSymbolFileDebug"),
        )
        tasks.getByName("assembleRelease").finalizedBy(
            tasks.getByName("uploadCrashlyticsSymbolFileRelease"),
        )
        tasks.getByName("packageRelease").finalizedBy(
            tasks.getByName("uploadCrashlyticsSymbolFileRelease"),
        )
    }
}
