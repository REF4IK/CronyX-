package com.winlator.cmod.steam

import android.content.Context
import com.winlator.cmod.feature.stores.steam.ludashisteam.LudashiSteamSession
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SteamDetailsHostTest {
    private lateinit var context: Context
    private lateinit var session: LudashiSteamSession
    private fun json(raw: String) = JSONObject(raw)
    private fun info(depots: String) = json("""{"appid":100,"depots":$depots}""")
    private fun rejected(action: () -> Any?) = assertTrue("Expected request to be rejected", runCatching(action).isFailure)

    @Before fun setup() {
        context = Context(Files.createTempDirectory("steam-details-").toFile())
        session = LudashiSteamSession()
        SteamSession.session = session; SteamSession.signedIn = true; SteamSession.gameActive = false
        SteamSession.downloading = false; SteamSession.libraryLoading = false; SteamSession.tasks = emptyList()
        SteamCredentials.userId = 1L; SteamStoreMetadata.store = JSONObject()
    }

    @Test fun baseCatalogExcludesLinuxForeignLanguageAndUnselectedDlc() {
        val app = info("""{"branches":{"public":{}},"101":{"manifests":{"public":{"gid":"1","size":"50"}}},
            "102":{"config":{"oslist":"linux"},"manifests":{"public":"2"}},
            "103":{"config":{"language":"russian"},"manifests":{"public":"3"}},
            "104":{"dlcappid":"200","manifests":{"public":"4"}}}""")
        assertEquals(listOf(101), SteamCatalog.depots(app).map { it.id })
        assertEquals(setOf(101, 103), SteamCatalog.depots(app, language = "russian").map { it.id }.toSet())
        rejected { SteamCatalog.selectDepots(app, 100, selectedDlc = setOf(200)) }
    }

    @Test fun encryptedBetaDoesNotFallBackToPublicAndDecryptsUnsignedGid() {
        val key = ByteArray(32) { it.toByte() }
        val manifest = 0xF000000000000001uL.toLong()
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        val encrypted = cipher.doFinal(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(manifest).array()).joinToString("") { "%02x".format(it) }
        val keyHex = key.joinToString("") { "%02x".format(it) }
        val app = info("""{"branches":{"public":{},"private":{"pwdrequired":"1"}},"101":{"manifests":{"public":"2"},"encryptedmanifests":{"private":{"gid":"$encrypted"}}}}""")
        assertTrue("private" in SteamCatalog.branches(app))
        assertTrue(SteamCatalog.passwordRequired(app, "private"))
        rejected { SteamCatalog.depots(app, "private") }
        assertEquals(manifest, SteamCatalog.selectDepots(app, 100, "private", betaKey = { _, _ -> keyHex }).single().manifest)
    }

    @Test fun sharedDepotUsesSourceAppAndActualFallbackBranch() {
        val app = info("""{"branches":{"public":{},"beta":{}},"101":{"depotfromapp":"300"}}""")
        val source = info("""{"branches":{"public":{}},"101":{"manifests":{"public":{"gid":"5","size":"123"}}}}""")
        val result = SteamCatalog.selectDepots(app, 100, "beta", appInfo = { assertEquals(300, it); source }).single()
        assertEquals(300, result.appId); assertEquals(5, result.manifest); assertEquals(123, result.size)
        assertEquals("public", result.branch)
    }

    @Test fun cyclicSharedDepotFailsClosed() {
        val app = info("""{"branches":{"public":{}},"101":{"depotfromapp":"300"}}""")
        val source = info("""{"branches":{"public":{}},"101":{"depotfromapp":"100"}}""")
        rejected { SteamCatalog.selectDepots(app, 100, appInfo = { if (it == 100) app else source }) }
    }

    @Test fun publicPicsMetadataDoesNotGrantOwnershipAndExpiredLicenseIsRejected() {
        val snapshot = json("""{"owned_apps":[{"id":200,"src_packages":[10]},{"id":201,"src_packages":[]}]}""")
        val valid = JSONArray("""[{"packageId":10,"flags":0}]""")
        val expired = JSONArray("""[{"packageId":10,"flags":8}]""")
        assertEquals(SteamDlc.Ownership.OWNED, SteamDlc.ownership(200, snapshot, valid, true))
        assertEquals(SteamDlc.Ownership.NOT_OWNED, SteamDlc.ownership(200, snapshot, expired, true))
        assertEquals(SteamDlc.Ownership.NOT_OWNED, SteamDlc.ownership(201, snapshot, valid, true))
        assertEquals(SteamDlc.Ownership.UNKNOWN, SteamDlc.ownership(200, snapshot, null, true))
    }

    @Test fun selectionPersistsBeforeFirstInstallAndNotifiesPreferenceObservers() {
        val changes = mutableListOf<String>()
        context.getSharedPreferences("steam-settings", 0).observe { changes += it }
        SteamInstallOptions.setBranch(context, 100, "beta")
        SteamInstallOptions.setLanguage(context, 100, "russian")
        SteamInstallOptions.setSelectedDlc(context, 100, setOf(200))
        assertEquals(SteamInstallOptions.Selection("beta", "russian", setOf(200)), SteamInstallOptions.selection(context, 100))
        assertTrue(changes.containsAll(listOf("install-branch-100", "install-language-100", "install-dlc-1-100")))
        SteamCredentials.userId = 2L
        assertTrue(SteamInstallOptions.selectedDlc(context, 100).isEmpty())
    }

    @Test fun installedRecordDefaultsAndApplyDifferenceRemainSeparate() {
        val record = json("""{"ludashiInstallBranch":"beta","ludashiInstallLanguage":"russian","ludashiInstallDlc":[200]}""")
        context.filesDir.resolve("steam-library").mkdirs()
        context.filesDir.resolve("steam-library/100.json").writeText(record.toString())
        val selection = SteamInstallOptions.selection(context, 100)
        assertEquals(SteamInstallOptions.Selection("beta", "russian", setOf(200)), selection)
        assertFalse(SteamInstallOptions.changed(selection, record))
        SteamInstallOptions.setLanguage(context, 100, "english")
        assertTrue(SteamInstallOptions.changed(SteamInstallOptions.selection(context, 100), record))
        assertEquals("russian", record.getString("ludashiInstallLanguage"))
        assertEquals(setOf(200), SteamInstallOptions.recordedDlc(SteamInstallOptions.record(JSONObject(), setOf(200))))
    }

    @Test fun queuedOptionsAreImmutableButAnotherAppCanBeConfigured() {
        SteamSession.downloading = true; SteamSession.tasks = listOf(SteamSession.Task(999))
        SteamInstallOptions.setLanguage(context, 100, "russian")
        SteamSession.tasks = listOf(SteamSession.Task(100))
        rejected { SteamInstallOptions.setLanguage(context, 100, "english") }
    }

    @Test fun acceptedBetaRequiresServerKeyForTheSelectedBranchAndNeverSavesPassword() {
        val key = "ab".repeat(32)
        session.betaResponse = """{"eresult":1,"betas":{"private":"$key"}}"""
        SteamInstallOptions.unlockBeta(context, 100, "private", "secret-password")
        assertEquals("private", SteamInstallOptions.branch(context, 100))
        assertEquals(key, SteamInstallOptions.betaKey(context, 100, "private"))
        session.betaResponse = """{"eresult":1,"betas":{"different":"$key"}}"""
        rejected { SteamInstallOptions.unlockBeta(context, 100, "other", "secret-password") }
        assertNull(SteamInstallOptions.betaKey(context, 100, "other"))
        SteamCredentials.userId = 2L
        assertNull(SteamInstallOptions.betaKey(context, 100, "private"))
    }

    @Test fun downloadContractIncludesOnlyOwnedSelectedDlcAndRetainsSourceApp() {
        val app = info("""{"branches":{"public":{}},"101":{"manifests":{"public":"1"}},"201":{"dlcappid":"200","depotfromapp":"300"}}""")
        session.licenses = """[{"packageId":10,"flags":0}]"""
        session.snapshot = """{"owned_apps":[{"id":200,"src_packages":[10]}]}"""
        session.metadata[200] = """{"appinfo":{"common":{"parent":100}}}"""
        session.metadata[300] = """{"appinfo":{"depots":{"201":{"manifests":{"public":"9"}}}}}"""
        val depots = SteamInstallOptions.depots(context, 100, app, "public", "english", setOf(200))
        assertEquals(setOf(101, 201), depots.map { it.id }.toSet())
        assertEquals(300, depots.first { it.id == 201 }.appId)
        session.licenses = "[]"
        rejected { SteamInstallOptions.depots(context, 100, app, "public", "english", setOf(200)) }
    }

    @Test fun standaloneDlcUsesItsOwnLicensedAppAndCanMarkOwnDlcAppId() {
        val app = info("""{"branches":{"public":{}},"101":{"manifests":{"public":"1"}}}""")
        SteamStoreMetadata.store = json("""{"dlc":[200]}""")
        session.licenses = """[{"packageId":10,"flags":0}]"""
        session.snapshot = """{"owned_apps":[{"id":200,"src_packages":[10]}]}"""
        session.metadata[200] = """{"appinfo":{"common":{"parent":100},"depots":{"branches":{"public":{}},"201":{"dlcappid":200,"manifests":{"public":"9"}}}}}"""
        val result = SteamInstallOptions.depots(context, 100, app, "public", "english", setOf(200))
        val dlc = result.first { it.id == 201 }
        assertEquals(200, dlc.appId); assertEquals(200, dlc.dlcAppId)
    }
}
