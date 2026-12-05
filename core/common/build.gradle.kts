plugins {
    alias(libs.plugins.ehviewer.multiplatform.library)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    sourceSets {
        commonTest {
            dependencies {
                implementation(kotlin("test"))
            }
        }
        commonMain {
            dependencies {
                api(libs.kotlinx.coroutines.core)
                api(libs.kotlinx.datetime)
                api(libs.kotlinx.io)
                api(libs.okio)
                api(libs.serialization.cbor)
                api(libs.serialization.json)
                api(project.dependencies.platform(libs.arrow.stack))
                api(libs.bundles.arrow)
                // logcat 只有 JVM 变体，放 commonMain 会让 iOS 目标解析失败
                // （No matching variant ... platform.type native）；它也只被 app 用，
                // 所以 Logcat.kt 一起挪到了 androidMain。
            }
        }
        androidMain {
            dependencies {
                api(libs.kotlinx.coroutines.android)
                api(libs.splitties.appctx)
                api(libs.logcat)
                implementation(libs.androidx.core)
            }
        }
    }
}
