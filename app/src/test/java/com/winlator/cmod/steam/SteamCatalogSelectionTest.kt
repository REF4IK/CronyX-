package com.winlator.cmod.steam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SteamCatalogSelectionTest {
    @Test fun declaredPrivateAndSharedBranchesRemainSelectable() {
        assertEquals(listOf("public", "beta", "preview"), SteamCatalog.availableBranches(
            setOf("public", "beta", "preview"),
        ))
    }

    @Test fun windowsLanguageDlcAndSharedDepotFiltersStayScoped() {
        assertTrue(SteamCatalog.windowsOsAllowed("windows,macos"))
        assertFalse(SteamCatalog.windowsOsAllowed("macos,linux"))
        assertTrue(SteamCatalog.windowsOsAllowed(""))
        assertTrue(SteamCatalog.depotLanguageAllowed("", "russian"))
        assertTrue(SteamCatalog.depotLanguageAllowed("Russian", "russian"))
        assertFalse(SteamCatalog.depotLanguageAllowed("english", "russian"))
        assertTrue(SteamCatalog.selectedDlcAllowed(0, emptySet(), emptySet()))
        assertTrue(SteamCatalog.selectedDlcAllowed(440001, setOf(440001), setOf(440001)))
        assertFalse(SteamCatalog.selectedDlcAllowed(440001, setOf(440001), emptySet()))
        assertFalse(SteamCatalog.selectedDlcAllowed(440001, emptySet(), setOf(440001)))
        assertEquals(440010, SteamCatalog.depotSourceAppId(440010, 440000))
        assertEquals(440000, SteamCatalog.depotSourceAppId(0, 440000))
    }

    @Test fun betaManifestDecryptsToUnsignedSteamIdBitPattern() {
        val key = ByteArray(32) { (it * 7).toByte() }
        val expected = 0xF123456789ABCDEFuL.toLong()
        val plain = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(expected).array()
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        val encrypted = cipher.doFinal(plain).joinToString("") { "%02x".format(it) }
        val keyHex = key.joinToString("") { "%02x".format(it) }
        assertEquals(expected, SteamCatalog.decryptManifest(encrypted, keyHex))
    }

    @Test fun rejectsMalformedBetaKeyAndEncryptedManifest() {
        assertFalse(runCatching { SteamCatalog.decryptManifest("00", "not-a-key") }.isSuccess)
        assertFalse(runCatching { SteamCatalog.decryptManifest("not-hex", "00".repeat(32)) }.isSuccess)
    }

    @Test fun onlyLicensedSourcePackageConfirmsDlcOwnership() {
        val packages = mapOf(440001 to setOf(10, 11), 440002 to setOf(12))
        assertEquals(SteamDlc.Ownership.OWNED, SteamDlc.ownershipFromPackages(440001, packages, setOf(11), ready = true))
        assertEquals(SteamDlc.Ownership.NOT_OWNED, SteamDlc.ownershipFromPackages(440001, packages, setOf(12), ready = true))
        assertEquals(SteamDlc.Ownership.UNKNOWN, SteamDlc.ownershipFromPackages(440001, emptyMap(), emptySet(), ready = false))
        assertEquals(SteamDlc.Ownership.NOT_OWNED, SteamDlc.ownershipFromPackages(440001, emptyMap(), emptySet(), ready = true))
        assertTrue(SteamDlc.ownershipFromPackages(440001, packages, setOf(10), true) != SteamDlc.Ownership.NOT_OWNED)
        assertTrue(SteamDlc.validLicense(flags = 0, minuteLimit = 0, minutesUsed = 0))
        assertFalse(SteamDlc.validLicense(flags = 0x10, minuteLimit = 0, minutesUsed = 0))
        assertFalse(SteamDlc.validLicense(flags = 0, minuteLimit = 60, minutesUsed = 60))
    }
}
