package com.oconeco.spring_search_tempo.base.service

import com.oconeco.spring_search_tempo.base.repos.BrowserProfileRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.mock
import java.nio.file.Files
import java.nio.file.Path


/** Unit tests for Chrome/Chromium profile discovery. */
class ChromeProfileServiceTest {

    @TempDir
    lateinit var tempDir: Path

    private val service = ChromeProfileService(mock(BrowserProfileRepository::class.java))

    private fun profile(name: String, vararg files: String) {
        val dir = Files.createDirectories(tempDir.resolve(name))
        files.forEach { Files.writeString(dir.resolve(it), "x") }
    }

    @Test
    fun `discovers Default and numbered profiles that have Bookmarks or History`() {
        profile("Profile 2", "History")
        profile("Default", "Bookmarks", "History")
        profile("Profile 1", "Bookmarks")
        profile("Profile 10", "History")

        val found = service.discoverProfilesIn("chromium", tempDir)

        assertThat(found.map { it.profileName }).containsExactly("Default", "Profile 1", "Profile 2", "Profile 10")
        assertThat(found).allMatch { it.flavor == "chromium" }
        assertThat(found.first().bookmarksPath).isEqualTo(tempDir.resolve("Default/Bookmarks"))
        assertThat(found.first().historyDbPath).isEqualTo(tempDir.resolve("Default/History"))
    }

    @Test
    fun `ignores system guest and empty profile dirs and non-profile folders`() {
        profile("System Profile", "Bookmarks", "History")
        profile("Guest Profile", "Bookmarks")
        profile("Profile 3")                    // no data files
        profile("ShaderCache", "History")       // not a profile dir name
        Files.writeString(tempDir.resolve("Local State"), "{}")

        assertThat(service.discoverProfilesIn("chrome", tempDir)).isEmpty()
    }

    @Test
    fun `returns empty for a missing user-data dir`() {
        assertThat(service.discoverProfilesIn("chrome", tempDir.resolve("nope"))).isEmpty()
    }
}
