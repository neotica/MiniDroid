package id.neotica.minidroid.hub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniDroidCatalogTest {

    @Test
    fun catalogHasAll13UniqueNonCollidingFlavors() {
        val all = MiniDroidCatalog.all
        assertEquals(13, all.size)

        assertEquals("Flavor IDs must be unique", all.size, all.map { it.id }.toSet().size)
        assertEquals("Package names must be unique", all.size, all.map { it.packageName }.toSet().size)
        assertEquals("Port offsets must be unique", all.size, all.map { it.portOffset }.toSet().size)
        assertEquals("Release prefixes must be unique", all.size, all.map { it.releaseApkPrefix }.toSet().size)

        // Ensure port offset spacing >= 10 so VNC/ADB/modem/QEMUD/HTTP port blocks never collide
        val sortedOffsets = all.map { it.portOffset }.sorted()
        for (i in 1 until sortedOffsets.size) {
            val gap = sortedOffsets[i] - sortedOffsets[i - 1]
            assertTrue("Port offset gap between ${sortedOffsets[i - 1]} and ${sortedOffsets[i]} must be >= 10", gap >= 10)
        }

        val hexColorRegex = Regex("^#[0-9A-Fa-f]{6}$")
        for (spec in all) {
            assertTrue("Package must start with id.neotica.minidroid.: ${spec.packageName}", spec.packageName.startsWith("id.neotica.minidroid."))
            assertTrue("Accent color must be #RRGGBB: ${spec.accentColorHex}", hexColorRegex.matches(spec.accentColorHex))
            assertTrue("HTTP probe port must be in valid unprivileged range: ${spec.httpProbePort}", spec.httpProbePort in 18080..18999)
        }
    }

    @Test
    fun compareVersionsHandlesSemverOrderingAndPrefixes() {
        assertEquals(0, MiniDroidCatalog.compareVersions("1.0.0", "1.0.0"))
        assertEquals(0, MiniDroidCatalog.compareVersions("v1.0.0", "1.0.0"))
        assertEquals(0, MiniDroidCatalog.compareVersions("1.0", "1.0.0"))

        assertTrue(MiniDroidCatalog.compareVersions("0.2.15", "1.0.0") < 0)
        assertTrue(MiniDroidCatalog.compareVersions("0.2.9", "0.2.15") < 0)
        assertTrue(MiniDroidCatalog.compareVersions("1.0.0", "0.2.15") > 0)
        assertTrue(MiniDroidCatalog.compareVersions("1.1.0", "1.0.9") > 0)
        assertTrue(MiniDroidCatalog.compareVersions("0.2.12-beta", "0.2.13") < 0)
    }

    @Test
    fun releasePrefixesMatchPublishedAssetNamingScheme() {
        val sampleTag = "v1.0.1"
        val expectedAssets = mapOf(
            "sooner" to "MiniDroid-sooner-$sampleTag-arm64-v8a.apk",
            "base" to "MiniDroid-1.0-$sampleTag-arm64-v8a.apk",
            "cupcake" to "MiniDroid-cupcake-$sampleTag-arm64-v8a.apk",
            "donut" to "MiniDroid-donut-$sampleTag-arm64-v8a.apk",
            "eclair" to "MiniDroid-eclair-$sampleTag-arm64-v8a.apk",
            "froyo" to "MiniDroid-froyo-$sampleTag-arm64-v8a.apk",
            "gingerbread" to "MiniDroid-gingerbread-$sampleTag-arm64-v8a.apk",
            "honeycomb" to "MiniDroid-honeycomb-$sampleTag-arm64-v8a.apk",
            "ics" to "MiniDroid-ics-$sampleTag-arm64-v8a.apk",
            "wear" to "MiniWear-$sampleTag-arm64-v8a.apk",
            "wear71" to "MiniWear-7.1-$sampleTag-arm64-v8a.apk",
            "neoticaDonut" to "NeoticaOS-1.6-$sampleTag-arm64-v8a.apk",
            "neoticaFroyo" to "NeoticaOS-2.2-$sampleTag-arm64-v8a.apk"
        )

        for ((id, assetName) in expectedAssets) {
            val matches = MiniDroidCatalog.all.filter { assetName.startsWith(it.releaseApkPrefix) }
            assertEquals("Asset $assetName should uniquely match flavor $id", listOf(id), matches.map { it.id })
        }
    }
}
