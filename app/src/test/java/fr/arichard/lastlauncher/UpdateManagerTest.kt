package fr.arichard.lastlauncher

import fr.arichard.lastlauncher.update.UpdateManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateManagerTest {

    @Test
    fun newerVersionsAreDetected() {
        assertTrue(UpdateManager.isNewer("1.0.1", "1.0.0"))
        assertTrue(UpdateManager.isNewer("1.10.0", "1.9.9"))
        assertTrue(UpdateManager.isNewer("2.0.0", "1.99.99"))
    }

    @Test
    fun equalOrOlderVersionsAreNotNewer() {
        assertFalse(UpdateManager.isNewer("1.0.0", "1.0.0"))
        assertFalse(UpdateManager.isNewer("0.9.0", "1.0.0"))
        assertFalse(UpdateManager.isNewer("1.0.0", "1.0.1"))
    }

    @Test
    fun nonNumericPartsCountAsZero() {
        assertTrue(UpdateManager.isNewer("1.1", "1.beta"))
        assertFalse(UpdateManager.isNewer("1.beta", "1.0"))
    }

    @Test
    fun suffixedSegmentsUseTheirFirstDigitRunOnly() {
        // "7-rc1" must parse as 7, not as the digit-concatenation 71.
        assertFalse(UpdateManager.isNewer("1.7-rc1", "1.8"))
        assertTrue(UpdateManager.isNewer("1.8.0", "1.7.0-beta2"))
        assertTrue(UpdateManager.isNewer("v1.8.0", "v1.7.9"))
    }

    @Test
    fun earlyChannelTakesTheHighestVersionPreReleaseOrNot() {
        val none = listOf(false, false, false)
        assertEquals(1, UpdateManager.newestIndex(listOf("v1.32.0", "v1.33.0", "v1.31.0"), none))
        // A stable release newer than every pre-release still wins.
        assertEquals(0, UpdateManager.newestIndex(listOf("v2.0.0", "v1.99.0"), none))
    }

    @Test
    fun earlyChannelIgnoresDraftsAndCopesWithAnEmptyList() {
        assertEquals(
            1,
            UpdateManager.newestIndex(listOf("v3.0.0", "v1.9.0", ""), listOf(true, false, false))
        )
        assertEquals(-1, UpdateManager.newestIndex(emptyList(), emptyList()))
    }
}
