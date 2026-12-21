package com.nova.agent.screen

import java.util.Locale

/**
 * Short hints for apps people often ask Nova to use. They go to Claude as context at the start of
 * a task ("search is the magnifier at the top"), never as scripts: app layouts change, so Claude
 * still reads the screen and decides every step. Safety never depends on them.
 */
data class Playbook(
    val app: String,
    val packages: Set<String>,
    /** Words in the app's name or the task that point to this app. */
    val keywords: List<String>,
    val hints: List<String>,
)

object Playbooks {

    val all: List<Playbook> = listOf(
        Playbook(
            "WhatsApp", setOf("com.whatsapp", "com.whatsapp.w4b"), listOf("whatsapp"),
            listOf(
                "To find a chat: tap the search bar or magnifier at the top of the Chats tab, type the name, tap the matching chat.",
                "The message box is at the bottom (hint \"Message\"); the send button appears after typing. Sending needs the user's yes.",
                "For a plain text message, the send_whatsapp tool of the main assistant is faster; use the screen for everything else (reading a chat, replying in a group, sending a photo).",
            ),
        ),
        Playbook(
            "YouTube", setOf("com.google.android.youtube"), listOf("youtube"),
            listOf(
                "Search: tap the magnifier at the top right, type the query, submit; results are a scrolling list.",
                "Tap a video's title or thumbnail to play it.",
            ),
        ),
        Playbook(
            "Settings", setOf("com.android.settings", "com.oplus.settings"), listOf("settings", "setting"),
            listOf(
                "Use the search bar at the top of the main Settings screen (\"Search settings\") instead of scrolling through menus.",
                "Switches show {on}/{off}; tap the switch or its row to flip it. Every change in Settings needs the user's yes.",
                "OxygenOS may label things differently from stock Android (e.g. \"Wi-Fi & network\" vs \"Network & internet\").",
            ),
        ),
        Playbook(
            "Chrome", setOf("com.android.chrome"), listOf("chrome", "browser", "website", "web"),
            listOf(
                "The address bar (id url_bar or search_box_text) is at the top; type a site or search and submit.",
                "Web pages often have a thin element list; scroll, or look at the screen when it isn't readable.",
            ),
        ),
        Playbook(
            "Gmail", setOf("com.google.android.gm"), listOf("gmail", "email", "mail"),
            listOf(
                "Search mail with the bar at the top; Compose is the button at the bottom right.",
                "Sending an email needs the user's yes.",
            ),
        ),
        Playbook(
            "Spotify", setOf("com.spotify.music"), listOf("spotify"),
            listOf("Search is a tab at the bottom; type, submit, then tap a song, artist or playlist. The play_music tool is quicker for simply playing something."),
        ),
        Playbook(
            "Instagram", setOf("com.instagram.android", "com.instagram.lite"), listOf("instagram", "insta"),
            listOf(
                "Bottom bar: Home, Search (magnifier), Reels, Profile. Messages are the paper-plane or chat icon at the top right of Home.",
                "Following, liking and posting change the user's account: they need a yes.",
            ),
        ),
        Playbook(
            "Food delivery", setOf("in.swiggy.android", "com.application.zomato"), listOf("swiggy", "zomato", "food", "order food"),
            listOf(
                "Search for a dish or restaurant with the search bar near the top; open the restaurant, use ADD to put items in the cart.",
                "Stop at the cart. Placing the order and paying are always the user's job: say what is in the cart and hand over.",
            ),
        ),
        Playbook(
            "Groceries", setOf("com.zeptoconsumerapp", "com.grofers.customerapp", "com.bigbasket.mobileapp", "in.swiggy.android.instamart"),
            listOf("zepto", "blinkit", "bigbasket", "instamart", "grocery", "groceries"),
            listOf(
                "Search for each item, tap Add (or +) on the right product, then open the cart to check it.",
                "Stop at the cart. Checkout and payment are the user's job.",
            ),
        ),
        Playbook(
            "Shopping", setOf("in.amazon.mShop.android.shopping", "com.flipkart.android", "com.myntra.android"),
            listOf("amazon", "flipkart", "myntra", "shopping"),
            listOf(
                "Search with the bar at the top; open a product, then Add to cart.",
                "Never tap Buy now, Place order or Proceed to pay: stop and hand over to the user.",
            ),
        ),
        Playbook(
            "Rides", setOf("com.ubercab", "com.olacabs.customer", "com.rapido.passenger"), listOf("uber", "ola", "rapido", "cab", "auto", "ride"),
            listOf(
                "Set the destination in the \"Where to?\" box, pick it from the suggestions, then read the ride options and prices to the user.",
                "Booking a ride needs the user's yes; anything about payment is the user's job.",
            ),
        ),
        Playbook(
            "Google Maps", setOf("com.google.android.apps.maps"), listOf("maps"),
            listOf("Search here is the bar at the top. For turn-by-turn directions the start_navigation tool of the main assistant is better."),
        ),
    )

    /**
     * The playbook for the app on screen ([packageName]) or named in the task. Package wins over
     * name, and the app's name over words in the task. Null when none fits.
     */
    fun select(packageName: String?, appLabel: String?, task: String): Playbook? {
        packageName?.let { pkg -> all.firstOrNull { pkg in it.packages }?.let { return it } }
        appLabel?.let { label -> all.firstOrNull { matches(it, label) }?.let { return it } }
        return all.firstOrNull { matches(it, task) }
    }

    private fun matches(playbook: Playbook, text: String): Boolean {
        // Plain lowercase words: Fuzzy.words would split "YouTube" into "you tube".
        val words = text.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        val joined = words.joinToString(" ")
        return playbook.keywords.any { key ->
            if (key.contains(' ')) " $joined ".contains(" $key ") else key in words
        }
    }

    fun render(playbook: Playbook): String = buildString {
        appendLine("<playbook app=\"${playbook.app}\">")
        playbook.hints.forEach { append("- ").appendLine(it) }
        append("</playbook>")
    }
}
