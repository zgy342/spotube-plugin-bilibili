import org.spotube.PluginAbility
import org.spotube.PluginCapability
import org.jetbrains.kotlin.gradle.targets.js.yarn.YarnPlugin
import org.jetbrains.kotlin.gradle.targets.js.yarn.YarnRootExtension

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlinx.serialization)
    alias(libs.plugins.zipline.gradle.plugin)
    alias(libs.plugins.spotubeGradle)
}

spotubePlugin {
    name = "Bilibili Audio"
    version = "0.10.2"
    apiVersion = "0.2.0"
    description = "Plays Spotify tracks from Bilibili audio streams (bilibili.com). Metadata still comes from your Spotify/YouTube Music provider."
    author = "蓝色大肥鱼"
    contact = "https://github.com/zgy342/spotube-plugin-bilibili/issues"
    repository = "https://github.com/zgy342/spotube-plugin-bilibili"
    bugs = "https://github.com/zgy342/spotube-plugin-bilibili/issues"
    capabilities = listOf(
        PluginCapability.NETWORK_REQUESTS,
        PluginCapability.PERSISTENT_STORAGE,
        PluginCapability.WEBVIEW,
    )
    abilities = listOf(PluginAbility.AUDIO)
    // Only used to read the WebView's cookies after signing in on bilibili.com.
    cookieDomains = listOf("bilibili.com", "*.bilibili.com")
    license = "AGPL-3.0-or-later"
}

kotlin {
    js {
        browser()
        binaries.executable()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.spotube.plugin.interfaces)
            implementation(libs.semver)
        }
        jsMain.dependencies {
            implementation(libs.zipline.core)
        }
    }
}

zipline {
    mainFunction.set("me.dsh.bilibili.main")
}

plugins.withType<YarnPlugin> {
    the<YarnRootExtension>().yarnLockAutoReplace = true
}
