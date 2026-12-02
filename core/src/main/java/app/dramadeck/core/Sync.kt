package app.dramadeck.core

/**
 * The TV app runs a small HTTP server on the home network so the phone app can sync My List and
 * send a drama to the TV. The phone finds the TV over mDNS (Android NSD) and pairs with a 6-digit
 * code shown on the TV; after that every call carries the key the TV handed out (header X-Key).
 *
 *   GET  /api/hello                         -> {app, name, version}
 *   POST /api/pair     {code, phone}        -> {key}
 *   GET  /api/profiles                      -> {profiles:[{id,name,color}]}
 *   POST /api/sync     {profile, saved:[]}  -> {saved:[], progress:[], site}
 *   POST /api/play     {profile, slug, episode?} -> {ok}
 */
object Sync {
    const val PORT = 8642
    const val SERVICE_TYPE = "_dramadeck._tcp."
    const val APP = "dramadeck"
}
