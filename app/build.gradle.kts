import com.mikepenz.aboutlibraries.plugin.DuplicateMode
import com.mikepenz.aboutlibraries.plugin.DuplicateRule
import java.util.Properties
import java.util.regex.Pattern

plugins {
    alias(libs.plugins.ehviewer.android.application)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.aboutlibraries)
    alias(libs.plugins.aboutlibrariesAndroid)
    alias(libs.plugins.baselineprofile)
}

// 版本号自增：每多一个提交 patch +1，versionCode 同步 +1。
// 基准提交 97a7de3 是「很太之家 Pro」独立化那次提交，必须选远端历史里存在的提交，
// 否则 CI 上 git rev-list 会 128（旧的 e32f0d6 只存在于本地旧仓库，不在远端历史里）。
// offset 28 是旧基准 e32f0d6 到 97a7de3 之间已经发布过的提交数，补上它保证版本号连续、不倒退。
val versionBaseCommit = "97a7de3"
val versionBaseOffset = 28
val versionBasePatch = 13
// CI 上推的是单提交快照，没有基准提交的历史，git 调用会失败并让配置缓存报错；
// 加 -PciBuild 时跳过所有 git 查询，用固定值。
val ciBuild = providers.gradleProperty("ciBuild").isPresent
val commitsSinceBase = if (ciBuild) {
    0
} else {
    runCatching {
        providers.exec {
            commandLine = "git rev-list --count $versionBaseCommit..HEAD".split(' ')
        }.standardOutput.asText.get().trim().toInt()
    }.getOrDefault(0)
}
val versionCodeValue = 180077 + versionBaseOffset + commitsSinceBase
val releaseVersion = "1.15.${versionBasePatch + versionBaseOffset + commitsSinceBase}"

val supportedAbis = arrayOf("arm64-v8a", "x86_64", "armeabi-v7a")
val releaseAbi = providers.gradleProperty("releaseAbi").orNull
require(releaseAbi == null || releaseAbi in supportedAbis || releaseAbi == "universal") {
    "releaseAbi must be arm64-v8a, armeabi-v7a, x86_64 or universal"
}
val buildAbis = releaseAbi?.takeUnless { it == "universal" }?.let { arrayOf(it) } ?: supportedAbis

// The immutable regression baseline remains in Git history, not in the current tree.
val prepareNativeTestFixtures = tasks.register<NativeTestFixturesTask>("prepareNativeTestFixtures") {
    baseline.set("8fdfb6c5550fab506759a5587b1c8ee4050f507e")
    outputDirectory.set(rootProject.layout.projectDirectory.dir(".local-test-fixtures"))
}

androidComponents {
    onVariants(selector().all()) { variant ->
        variant.androidTest?.sources?.assets?.addGeneratedSourceDirectory(prepareNativeTestFixtures) { it.outputDirectory }
    }
}

android {
    splits {
        abi {
            isEnable = releaseAbi != "universal"
            reset()
            include(*buildAbis)
            isUniversalApk = releaseAbi == null
        }
    }

    val signingProperties = Properties().apply {
        rootProject.file(".private-signing/signing.properties").takeIf { it.isFile }?.inputStream()?.use(::load)
    }
    fun signingValue(environment: String, property: String): String? = providers.environmentVariable(environment).orNull ?: signingProperties.getProperty(property)
    val signingFile = file(providers.environmentVariable("EHVIEWER_KEYSTORE").orElse(rootProject.file(".private-signing/androidkey.jks").absolutePath))
    val signConfig = if (signingFile.isFile) {
        signingConfigs.create("release") {
            storeFile = signingFile
            storePassword = signingValue("EHVIEWER_STORE_PASSWORD", "storePassword")
            keyAlias = signingValue("EHVIEWER_KEY_ALIAS", "keyAlias")
            keyPassword = signingValue("EHVIEWER_KEY_PASSWORD", "keyPassword")
            require(listOf(storePassword, keyAlias, keyPassword).all { !it.isNullOrEmpty() }) { "Release signing credentials are incomplete" }
            enableV3Signing = true
            enableV4Signing = true
        }
    } else {
        require(!hasProperty("release")) { "A production release requires the original external signing key" }
        signingConfigs.getByName("debug") // Secret-free CI snapshots cannot be installed over production.
    }

    val commitSha = if (ciBuild) {
        "cibuild"
    } else {
        providers.exec {
            commandLine = "git rev-parse --short=7 HEAD".split(' ')
        }.standardOutput.asText.get().trim()
    }

    val commitTime = if (ciBuild) {
        "0"
    } else {
        providers.exec {
            commandLine = "git log -1 --format=%ct".split(' ')
        }.standardOutput.asText.get().trim()
    }

    val repoName = if (ciBuild) {
        "ehviewer-ios"
    } else {
        providers.exec {
            commandLine = "git remote get-url origin".split(' ')
        }.standardOutput.asText.get().trim().removePrefix("https://github.com/").removePrefix("git@github.com:")
            .removeSuffix(".git")
    }

    val snapshot = !hasProperty("release")

    defaultConfig {
        applicationId = "moe.tarsin.ehviewer.pro"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = versionCodeValue
        versionName = if (snapshot) {
            "$releaseVersion-SNAPSHOT"
        } else {
            releaseVersion
        }
        buildConfigField("boolean", "SNAPSHOT", "$snapshot")
        buildConfigField("String", "RAW_VERSION_NAME", "\"$versionName\"")
        buildConfigField("String", "COMMIT_SHA", "\"$commitSha\"")
        buildConfigField("long", "COMMIT_TIME", commitTime)
        buildConfigField("String", "REPO_NAME", "\"$repoName\"")
        ndk {
            // Single-ABI split builds are already filtered by splits.abi.
            // AGP rejects configuring the same single ABI in both filters.
            if (releaseAbi == null || releaseAbi == "universal") abiFilters.addAll(supportedAbis)
            debugSymbolLevel = "FULL"
        }
    }

    externalNativeBuild {
        cmake {
            path = rootProject.file("native/third-party/CMakeLists.txt")
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
    }

    packaging {
        dex {
            useLegacyPackaging = false
        }
        jniLibs {
            excludes += "**/libdatastore_shared_counter.so" // DataStore multi-process
        }
        resources {
            // Required by Layout Inspector
            pickFirsts += "/META-INF/androidx.compose.ui_ui.version"

            excludes += listOf(
                "/META-INF/**",
                "/kotlin/**",
                "**.txt",
                "**.bin",
            )
        }
    }

    androidResources {
        ignoreAssetsPatterns += listOf(
            "!PublicSuffixDatabase.list", // OkHttp
            "!composepreference.preference.generated.resources",
        )
        localeFilters += listOf(
            "zh",
            "zh-rCN",
            "zh-rHK",
            "zh-rTW",
            "es",
            "ja",
            "ko",
            "fr",
            "de",
            "th",
            "tr",
            "nb-rNO",
        )
    }

    dependenciesInfo.includeInApk = false

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles("proguard-rules.pro")
            signingConfig = signConfig
        }
        debug {
            applicationIdSuffix = ".debug"
        }
        create("benchmarkRelease") {
            initWith(buildTypes.getByName("release"))
            matchingFallbacks += listOf("release")
            applicationIdSuffix = ".benchmark"
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    namespace = "com.hippo.ehviewer"
}

baselineProfile {
    mergeIntoMain = true
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // 迁移测试要跑真实 SQLite：主机上没有 Android 的 SQLiteDatabase，用 JDBC 驱动替代
    testImplementation("org.xerial:sqlite-jdbc:3.50.3.0")
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.uiautomator)

    implementation(projects.core.common)
    implementation(projects.core.data)
    implementation(projects.core.i18n)
    implementation(projects.core.ui)

    // https://developer.android.com/jetpack/androidx/releases/activity
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.webkit)

    implementation(libs.compose.destinations.core)
    ksp(libs.compose.destinations.compiler)

    implementation(libs.compose.preference) {
        // R8 won't remove it because it adds a content provider
        exclude(group = "org.jetbrains.compose.components", module = "components-resources")
    }

    implementation(libs.androidx.core)
    implementation(libs.androidx.core.splashscreen)

    implementation(libs.androidx.datastore)

    // https://developer.android.com/jetpack/androidx/releases/lifecycle
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.compose)

    // https://developer.android.com/jetpack/androidx/releases/paging
    implementation(libs.androidx.paging.compose)

    // https://developer.android.com/jetpack/androidx/releases/room
    implementation(libs.androidx.room.paging)

    implementation(libs.androidx.work.runtime)
    implementation(libs.material.motion.core)
    implementation(libs.material.kolor)

    implementation(libs.bundles.splitties)

    // https://square.github.io/okhttp/changelogs/changelog/
    implementation(platform(libs.okhttp.bom))

    implementation(libs.logcat)

    implementation(libs.diff)

    implementation(libs.aboutlibraries.core)
    implementation(libs.aboutlibraries.compose.m3)
    implementation(libs.accompanist.drawable.painter)

    implementation(libs.reorderable)

    implementation(platform(libs.arrow.stack))
    implementation(libs.bundles.arrow)

    // https://coil-kt.github.io/coil/changelog/
    implementation(platform(libs.coil.bom))
    implementation(libs.bundles.coil)

    implementation(libs.telephoto.zoomable)

    implementation(libs.ktor.client.okhttp)

    implementation(libs.bundles.kotlinx.serialization)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.datetime)

    coreLibraryDesugaring(libs.desugar)

    implementation(libs.androidx.profileinstaller)
    "baselineProfile"(project(":benchmark"))

    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.compose.ui.tooling.preview)
}

kotlin {
    compilerOptions {
        optIn.addAll(
            "coil3.annotation.ExperimentalCoilApi",
            "androidx.paging.ExperimentalPagingApi",
            "me.saket.telephoto.ExperimentalTelephotoApi",
        )
    }
}

ksp {
    arg("compose-destinations.codeGenPackageName", "com.hippo.ehviewer.ui")
}

aboutLibraries {
    collect {
        includePlatform = false
    }
    library {
        exclusionPatterns.add(Pattern.compile("org\\.jetbrains\\.(?:compose|androidx)\\..*"))
        duplicationMode = DuplicateMode.MERGE
        duplicationRule = DuplicateRule.GROUP
    }
}
