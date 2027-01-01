package uk.noammm.kav

import android.app.Application

// Before any part of Kav connects (the map's tiles, a trip service, an alert): the rider's proxy, if they set one.
class KavApp : Application() {
    override fun onCreate() {
        super.onCreate()
        uk.noammm.kav.data.RiderProxy.install(this)
        uk.noammm.kav.data.KavLive.appKey =
            runCatching { assets.open("kav-server-key").use { it.readBytes().decodeToString() } }.getOrDefault("")
        uk.noammm.kav.data.KavLive.roads = uk.noammm.kav.data.Roads(java.io.File(cacheDir, "roads"))
        // The rider's payment app, once for every part of Kav in this process (the ticket reader, the quick settings tile
        // and the ticket's notification run without Kav's screens); choosing another updates it (PayApp.choose).
        uk.noammm.kav.ui.PayApp.refresh(this)
        // Their language and clock too: started for one of them alone, Kav would name the ticket in English and in 24 hours.
        Prefs.startLanguage(this)
        uk.noammm.kav.ui.T.lang = Prefs.lang(this)
        uk.noammm.kav.ext.Languages.assets = assets
        uk.noammm.kav.ui.T.words = Prefs.addedLanguage(this)?.let(uk.noammm.kav.ext.Languages::load)
        uk.noammm.kav.ui.Shown.twelveHour = Prefs.twelveHour(this)
        // Their stop names too: a notification made with Kav closed named them in Hebrew.
        uk.noammm.kav.data.StopNames.english = Prefs.stopNamesEnglish(this)
        // Debug builds only: a test block list's address and key first, as ExtApp.start makes the hub at once (since the
        // Home body, ExtShown) and the hub keeps the key it was made with (src/debug, Fixtures.kt).
        if (BuildConfig.DEBUG) runCatching {
            Class.forName("uk.noammm.kav.ext.Fixtures").getMethod("keys", android.content.Context::class.java).invoke(null, this)
        }
        // Compose state that a background thread may touch first, so it's made here, before any screen is composed: made
        // by the extensions' own thread while a screen composed, that screen couldn't read it and Kav closed.
        uk.noammm.kav.ext.Parts.remade("")
        uk.noammm.kav.ui.ExtNative.prepare()
        listOf(
            uk.noammm.kav.ui.ExtUpdates, uk.noammm.kav.ui.ExtShown, uk.noammm.kav.ext.Selections, uk.noammm.kav.ext.ResultsButtons,
            uk.noammm.kav.data.ServerAlerts, uk.noammm.kav.data.GoogleAlerts, uk.noammm.kav.data.KavFleet,
            uk.noammm.kav.data.RailPlatforms, uk.noammm.kav.data.SearchLog, UsualRides, SavedTripReminders, TicketStore,
        ).forEach { it.hashCode() }
        // Extensions: safe mode, the crash count and the rider's picks, only once something was added (ExtApp).
        if (java.io.File(filesDir, "ext").isDirectory) uk.noammm.kav.ext.ExtApp.start(this)
        // Debug builds only: the extension test fixtures, when a test put their file in place (src/debug, Fixtures.kt).
        if (BuildConfig.DEBUG) runCatching {
            Class.forName("uk.noammm.kav.ext.Fixtures").getMethod("install", android.content.Context::class.java).invoke(null, this)
        }
    }
}
