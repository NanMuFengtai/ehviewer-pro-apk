package com.ehviewer

import com.diffplug.gradle.spotless.SpotlessExtension
import com.diffplug.spotless.LineEnding
import org.gradle.api.Project
import org.gradle.kotlin.dsl.apply
import org.gradle.kotlin.dsl.configure

internal fun Project.configureSpotless() {
    apply(plugin = libs.plugins.spotless.get().pluginId)

    configure<SpotlessExtension> {
        // Spotless 默认按平台决定换行：Windows 期望 CRLF、Linux 期望 LF，
        // 同一份源码两边必有一边判违规。统一钉成 LF，跟仓库里的字节保持一致。
        lineEndings = LineEnding.UNIX
        val ktlintVersion = libs.ktlint.get().version
        kotlin {
            // https://github.com/diffplug/spotless/issues/111
            target("src/**/*.kt")
            ktlint(ktlintVersion)
        }
        kotlinGradle {
            ktlint(ktlintVersion)
        }
    }
}
