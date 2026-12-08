package com.winlator.cmod.feature.stores.steam.ludashisteam

/** The network boundary is simulated; resolver, crypto, persistence and ownership are production. */
class LudashiSteamSession {
    var licenses = "[]"
    var snapshot = "{}"
    var betaResponse: String? = null
    val metadata = mutableMapOf<Int, String>()
    fun getLicenseList(): String = licenses
    fun getLibrarySnapshotJson(): String = snapshot
    fun getPicsAppInfo(appId: Int, accessToken: Long = 0L): String? = metadata[appId]
    fun getPicsAppProductInfo(ids: List<Int>, tokens: List<Long>): String = "[]"
    fun checkAppBetaPassword(appId: Int, password: String): String? = betaResponse
}
