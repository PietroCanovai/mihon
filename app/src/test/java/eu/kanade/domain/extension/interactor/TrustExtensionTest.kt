package eu.kanade.domain.extension.interactor

import android.content.pm.PackageInfo
import eu.kanade.domain.source.service.SourcePreferences
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

class TrustExtensionTest {

    private val trustExtension = TrustExtension(
        repository = mockk(relaxed = true),
        preferences = SourcePreferences(InMemoryPreferenceStore()),
    )

    @Suppress("DEPRECATION")
    private fun pkg(versionCode: Int) = PackageInfo().apply {
        packageName = "eu.kanade.tachiyomi.extension.en.example"
        this.versionCode = versionCode
    }

    @Test
    fun `an extension stays trusted when it's updated by the same signer`() {
        trustExtension.trust("eu.kanade.tachiyomi.extension.en.example", versionCode = 10, signatureHash = "abc")

        trustExtension.isTrusted(pkg(versionCode = 11), listOf("abc"), stores = emptyList()) shouldBe true
    }

    @Test
    fun `an extension signed by someone else isn't trusted`() {
        trustExtension.trust("eu.kanade.tachiyomi.extension.en.example", versionCode = 10, signatureHash = "abc")

        trustExtension.isTrusted(pkg(versionCode = 11), listOf("evil"), stores = emptyList()) shouldBe false
    }
}
