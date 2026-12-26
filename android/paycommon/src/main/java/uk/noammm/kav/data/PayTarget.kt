package uk.noammm.kav.data

// The payment app whose ticket screens are read (TicketScreens), as each app learns it: Kav from the rider's choice
// (PayApp), Kav payments from what Kav tells it (PayBridge). Rav-Pass until either says otherwise. Each app names its
// package, its signing certificate (SHA-256, from its links host's assetlinks.json: only that app is read) and the
// versions (its versionName) whose ticket screens Kav's reader was checked against.
internal object PayTarget {
    class App(val pkg: String, val signer: String, val versions: Set<String>)

    val RAV_PASS = App("co.hopon.client", "a8d44a2e28a995d71aa308ee08e400c8f083fe30632aba077fd786789c65396d", setOf("10.2.16", "10.2.30", "10.2.39"))
    // egg's versions are Rav-Pass's own, the same HopOn build under Egged's branding (unverified on a phone so far).
    val EGG = App("com.egged.egg", "7b3e2b1ef624d1dcde74fa7b27f0b68b752a5cab00d36c0b25b533247ee0b155", setOf("10.2.30"))

    @Volatile var current: () -> App = { RAV_PASS }
}
