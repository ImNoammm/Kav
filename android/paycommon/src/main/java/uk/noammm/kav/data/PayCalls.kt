package uk.noammm.kav.data

// What Kav and Kav payments say to each other, one call at a time through Kav's PayBridge (a content provider's call,
// answered only to Kav payments signed by Kav's own key, and asked by Kav payments only of a Kav signed by its own). Kav
// keeps everything: the tickets, the ride history, the rider's choices. Kav payments reads the payment app's screens,
// draws the button back to Kav and asks Kav each thing.
internal object PayCalls {
    fun authority(kavPackage: String) = "$kavPackage.paybridge"
    fun permission(kavPackage: String) = "$kavPackage.permission.PAY_BRIDGE"
    // Kav payments' service, as Android's accessibility settings name it.
    const val READER_CLASS = "uk.noammm.kav.pay.TicketReader"
    // Kav telling Kav payments that paying was turned off: the reader turns itself off.
    const val ACTION_OFF = "uk.noammm.kav.pay.action.OFF"
    // Kav opened on a ticket by the reader (TicketReader.back, PayEntry.ticket).
    const val EXTRA_TICKET = "uk.noammm.kav.TICKET"

    // Everything the reader and the button check, in one answer.
    const val STATE = "state"
    // A ticket read (K_TICKETS, one ticket as Tickets.text): kept, its stored form back with whether it's new.
    const val ADD = "add"
    // The payment app says it has no active ticket of these kinds (K_KINDS) since K_SINCE.
    const val END = "end"
    // Whether the rider was already brought back for a ticket (K_KEY); with K_MARK, marked so now, true only the first time.
    const val RETURNED = "returned"
    // The fare profile's text read on the Profile tab (K_TEXT).
    const val FARE = "fare"
    // The Profile tab came up after a place Kav opened over it: done with that place.
    const val PLACE_DONE = "placeDone"
    // How the button back to Kav looks now: Kav's colors, its words in the rider's language and the trip's line.
    const val PILL = "pill"

    const val K_ON = "on"
    const val K_PAY_PKG = "payPkg"
    const val K_PAY_TAPPED = "payTapped"
    const val K_ARMED = "armedAt"
    const val K_BUTTON = "button"
    const val K_SPLIT = "split"
    const val K_SHOW_ASKED = "showAsked"
    const val K_PLACE = "placeOpenedAt"
    const val K_FARE_ASKED = "fareAsked"
    const val K_TICKETS = "tickets"
    const val K_NEW = "new"
    const val K_KINDS = "kinds"
    const val K_SINCE = "since"
    const val K_KEY = "key"
    const val K_MARK = "mark"
    const val K_TEXT = "text"
    const val K_RESULT = "result"
    const val K_RTL = "rtl"
    const val K_COLORS = "colors"
    const val K_BACK = "back"
    const val K_READING = "reading"
    const val K_GOT = "got"
    const val K_LINE = "line"
}
