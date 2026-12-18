package com.oconeco.spring_search_tempo.base.service

import com.oconeco.spring_search_tempo.base.domain.BrowserProfile
import com.oconeco.spring_search_tempo.base.domain.BrowserType
import com.oconeco.spring_search_tempo.base.repos.BrowserProfileRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name


/**
 * Discovers Chrome and Chromium profiles on the local system and registers
 * them as [BrowserProfile] rows (browserType = CHROME).
 *
 * User-data dirs (each holds `Default`, `Profile 1`, `Profile 2`, ...):
 * - Linux:   ~/.config/google-chrome, ~/.config/chromium
 * - macOS:   ~/Library/Application Support/Google/Chrome, .../Chromium
 * - Windows: %LOCALAPPDATA%\Google\Chrome\User Data, ...\Chromium\User Data
 */
@Service
class ChromeProfileService(
    private val browserProfileRepository: BrowserProfileRepository
) {

    companion object {
        private val log = LoggerFactory.getLogger(ChromeProfileService::class.java)
        private val PROFILE_DIR = Regex("""Default|Profile \d+""")
        const val BOOKMARKS_FILE = "Bookmarks"
        const val HISTORY_FILE = "History"
    }

    /** A profile directory that has a Bookmarks and/or History file. */
    data class DiscoveredProfile(
        /** "chrome" or "chromium". */
        val flavor: String,
        /** Directory name, e.g. "Default" or "Profile 2". */
        val profileName: String,
        val profilePath: Path,
        val bookmarksPath: Path,
        val historyDbPath: Path
    )

    /** Default (flavor, user-data dir) pairs for the current platform. */
    fun getDefaultUserDataDirs(): List<Pair<String, Path>> {
        val home = System.getProperty("user.home")
        val os = System.getProperty("os.name").lowercase()
        return when {
            os.contains("linux") -> listOf(
                "chrome" to Path.of(home, ".config", "google-chrome"),
                "chromium" to Path.of(home, ".config", "chromium")
            )
            os.contains("mac") -> listOf(
                "chrome" to Path.of(home, "Library", "Application Support", "Google", "Chrome"),
                "chromium" to Path.of(home, "Library", "Application Support", "Chromium")
            )
            os.contains("windows") -> {
                val local = System.getenv("LOCALAPPDATA") ?: return emptyList()
                listOf(
                    "chrome" to Path.of(local, "Google", "Chrome", "User Data"),
                    "chromium" to Path.of(local, "Chromium", "User Data")
                )
            }
            else -> {
                log.warn("Unsupported operating system for Chrome discovery: {}", os)
                emptyList()
            }
        }
    }

    fun discoverProfiles(): List<DiscoveredProfile> =
        getDefaultUserDataDirs().flatMap { (flavor, dir) -> discoverProfilesIn(flavor, dir) }

    /** Discover profiles under one user-data dir (also used by tests and custom locations). */
    fun discoverProfilesIn(flavor: String, userDataDir: Path): List<DiscoveredProfile> {
        if (!userDataDir.exists() || !userDataDir.isDirectory()) {
            log.debug("Chrome user-data dir not found: {}", userDataDir)
            return emptyList()
        }
        return try {
            Files.list(userDataDir).use { stream ->
                stream.filter { it.isDirectory() && PROFILE_DIR.matches(it.name) }
                    .map { dir ->
                        DiscoveredProfile(
                            flavor = flavor,
                            profileName = dir.name,
                            profilePath = dir,
                            bookmarksPath = dir.resolve(BOOKMARKS_FILE),
                            historyDbPath = dir.resolve(HISTORY_FILE)
                        )
                    }
                    .filter { it.bookmarksPath.isRegularFile() || it.historyDbPath.isRegularFile() }
                    .toList()
            }.sortedWith(compareBy({ it.profileName != "Default" }, { it.profileName.length }, { it.profileName }))
        } catch (e: Exception) {
            log.error("Error scanning Chrome user-data dir {}", userDataDir, e)
            emptyList()
        }
    }

    /**
     * Create a [BrowserProfile] row for every discovered profile not yet registered
     * (matched by profile path). Existing rows keep their `enabled` flag so an operator
     * can disable a profile and have it stay disabled. If the same flavor and profile name
     * turns up at a new path, the existing row's `profilePath` and `placesDbPath` are
     * updated in place (no new row).
     *
     * @return the number of profiles newly registered (moved profiles are not counted)
     */
    @Transactional
    fun registerDiscoveredProfiles(): Int = registerProfiles(discoverProfiles())

    @Transactional
    fun registerProfiles(discovered: List<DiscoveredProfile>): Int {
        var created = 0
        for (d in discovered) {
            val path = d.profilePath.toAbsolutePath().toString()
            if (browserProfileRepository.existsByProfilePath(path)) continue
            // Same flavor + profile name at a different path (profile folder moved, e.g. Snap -> Flatpak
            // or a reinstall): the uri is unique, so repoint the existing row at the new location.
            val uri = "browserprofile:chrome:${d.flavor}:${d.profileName}"
            val existing = browserProfileRepository.findByUri(uri)
            if (existing != null) {
                val newPlacesDb = d.historyDbPath.toAbsolutePath().toString()
                log.info(
                    "Chrome profile {} moved from {} to {}; updating registered paths",
                    uri, existing.profilePath, path
                )
                existing.profilePath = path
                existing.placesDbPath = newPlacesDb
                browserProfileRepository.save(existing)
                continue
            }
            val flavorLabel = d.flavor.replaceFirstChar { it.uppercase() }
            browserProfileRepository.save(
                BrowserProfile().apply {
                    this.uri = uri
                    label = "$flavorLabel ${d.profileName}"
                    browserType = BrowserType.CHROME
                    profileName = "${d.flavor}/${d.profileName}"
                    profilePath = path
                    placesDbPath = d.historyDbPath.toAbsolutePath().toString()
                    enabled = true
                }
            )
            created++
            log.info("Registered Chrome profile {} at {}", d.profileName, path)
        }
        return created
    }

}
