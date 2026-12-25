package com.v2ray.ang.handler

import com.v2ray.ang.dto.GitHubRelease
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class UpdateCheckerManagerTest {

    private fun asset(name: String) = GitHubRelease.Asset(name, "https://example.invalid/$name")

    private val assets = listOf(
        asset("SaeidNG_2.4.7.13_arm64-v8a.apk"),
        asset("SaeidNG_2.4.7.13_armeabi-v7a.apk"),
        asset("SaeidNG_2.4.7.13_x86.apk"),
        asset("SaeidNG_2.4.7.13_x86_64.apk"),
        asset("SaeidNG_2.4.7.13_universal.apk"),
        asset("SaeidNG_fdroid_2.4.7.13_arm64-v8a.apk"),
        asset("SaeidNG_fdroid_2.4.7.13_universal.apk"),
        asset("SaeidNG_2.4.7.13_arm64-v8a.apk.sig")
    )

    @Test
    fun arm64PhoneGetsArm64Apk() {
        val selected = UpdateCheckerManager.selectAsset(assets, listOf("arm64-v8a", "armeabi-v7a"), false)
        assertEquals("SaeidNG_2.4.7.13_arm64-v8a.apk", selected?.name)
    }

    @Test
    fun armeabiTvBoxGetsArmeabiApk() {
        val selected = UpdateCheckerManager.selectAsset(assets, listOf("armeabi-v7a", "armeabi"), false)
        assertEquals("SaeidNG_2.4.7.13_armeabi-v7a.apk", selected?.name)
    }

    @Test
    fun unknownAbiFallsBackToUniversal() {
        val selected = UpdateCheckerManager.selectAsset(assets, listOf("riscv64"), false)
        assertEquals("SaeidNG_2.4.7.13_universal.apk", selected?.name)
    }

    @Test
    fun missingExactAbiFallsBackToUniversal() {
        val noArmeabi = assets.filterNot { it.name.contains("armeabi") }
        val selected = UpdateCheckerManager.selectAsset(noArmeabi, listOf("armeabi-v7a"), false)
        assertEquals("SaeidNG_2.4.7.13_universal.apk", selected?.name)
    }

    @Test
    fun fdroidBuildGetsFdroidApkOnly() {
        val selected = UpdateCheckerManager.selectAsset(assets, listOf("arm64-v8a"), true)
        assertEquals("SaeidNG_fdroid_2.4.7.13_arm64-v8a.apk", selected?.name)
    }

    @Test
    fun noApkReturnsNull() {
        assertNull(UpdateCheckerManager.selectAsset(listOf(asset("notes.txt")), listOf("arm64-v8a"), false))
    }
}
