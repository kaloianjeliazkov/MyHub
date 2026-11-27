package dev.myhub.banking

/** Personal setup baked into the build, so nothing has to be typed on the phone. */
object Preconfig {
    const val APP_ID = "1a186f37-a2d9-4ead-89a5-5273d78743b3"
    const val REDIRECT_URL = "https://localhost/callback"
    const val COUNTRY = "BG"
    /** app/src/main/assets/enablebanking.pem – imported into encrypted storage on first launch. */
    const val KEY_ASSET = "enablebanking.pem"

    /** One-tap "Connect …" buttons. [match] is checked against Enable Banking's bank names. */
    data class QuickBank(val label: String, val match: String, val countries: List<String>)

    val QUICK_BANKS = listOf(
        QuickBank("United Bulgarian Bank", "United Bulgarian", listOf("BG")),
        QuickBank("Revolut", "Revolut", listOf("BG", "LT")),
    )
}
