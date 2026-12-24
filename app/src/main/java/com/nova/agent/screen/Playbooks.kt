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
    /** Nothing private to read out in these apps, so using one by voice in Phone mode needs no question first. */
    val nothingPersonal: Boolean = false,
    /** Written for a kind of app, not for one app: also fits a shop or cab app that isn't listed. */
    val kind: Boolean = false,
)

object Playbooks {

    val all: List<Playbook> = listOf(
        Playbook(
            "WhatsApp", setOf("com.whatsapp", "com.whatsapp.w4b"), listOf("whatsapp"),
            listOf(
                "To find a chat: tap the search bar or magnifier at the top of the Chats tab, type the name, tap the matching chat.",
                "The message box is at the bottom (hint \"Message\"). Type with submit=false, then tap the Send button that appears; the phone asks the user before it goes out.",
                "Check the name at the top of the chat before typing. If two chats fit the name, ask which one.",
                "For a plain text message, the send_whatsapp tool of the main assistant is faster; use the screen for everything else (reading a chat, replying in a group, sending a photo).",
            ),
        ),
        Playbook(
            "YouTube", setOf("com.google.android.youtube"), listOf("youtube"),
            listOf(
                "Search: tap the magnifier at the top right, type the query, submit; results are a scrolling list.",
                "Tap a video's title or thumbnail to play it. Skip results marked Sponsored, and Shorts unless asked for.",
                "An ad may play first: tap Skip when it shows.",
            ),
            nothingPersonal = true,
        ),
        Playbook(
            "Settings", setOf("com.android.settings", "com.oplus.settings"), listOf("settings", "setting"),
            listOf(
                "Use the search bar at the top of the main Settings screen (\"Search settings\") instead of scrolling through menus.",
                "Switches show {on}/{off}. If the switch already shows what the user wants, leave it and say so. The phone asks the user before a change.",
                "OxygenOS may label things differently from stock Android (e.g. \"Wi-Fi & network\" vs \"Network & internet\"). If a search finds nothing, try another word for it.",
            ),
            nothingPersonal = true,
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
            nothingPersonal = true,
        ),
        Playbook(
            "Instagram", setOf("com.instagram.android", "com.instagram.lite"), listOf("instagram", "insta"),
            listOf(
                "Bottom bar: Home, Search (magnifier), Reels, Profile. Messages are the paper-plane or chat icon at the top right of Home.",
                "Following, posting and sending are asked about by the phone itself.",
            ),
        ),
        Playbook(
            "Food delivery", setOf("in.swiggy.android", "in.swiggy.android.toing", "com.application.zomato"), listOf("swiggy", "zomato", "food", "order food"),
            listOf(
                "Search for a dish or restaurant with the search bar near the top. Search results have a Dishes and a Restaurants tab; pick the one that fits.",
                "Inside a restaurant, use its own menu search for the dish, then ADD. ADD becomes a − 1 + counter.",
                "A sheet with sizes or toppings may open after ADD: choose what the user said, else what is already selected or the regular size, no paid extras, then tap its Add item button.",
                "Starting a new restaurant while the cart has another one's food shows \"Replace cart item?\": ask the user, because it empties the cart.",
                "Without a restaurant named, take a well-rated one that is open and delivers soon.",
                "Stop at the cart. Placing the order and paying are always the user's job: say what is in the cart and hand over.",
            ),
            nothingPersonal = true,
            kind = true,
        ),
        Playbook(
            "Groceries", setOf("com.zeptoconsumerapp", "com.grofers.customerapp", "com.bigbasket.mobileapp", "in.swiggy.android.instamart"),
            listOf("zepto", "blinkit", "bigbasket", "instamart", "grocery", "groceries"),
            listOf(
                "For each item: tap the search bar at the top, type the item, submit, then tap ADD on the right product card. ADD turns into a − 1 + counter: that is how you know it worked. Tap + for more.",
                "The ADD that belongs to a product is marked \"in [number]\" with the card's number, or sits right next to the name, size and price in the picture. If you can't match them, open the product and add it from its page.",
                "If a sheet with several pack sizes opens after ADD, choose the size the user said, else the most ordinary one, and close the sheet.",
                "Go straight from one item to the next by typing in the search box again; no need to go back to the home page.",
                "\"Notify me\" or a greyed-out card means out of stock: take the closest similar product.",
                "After the last item, open the cart (a bar at the bottom, often \"View cart\") and check names, sizes and quantities. Ignore suggestions there.",
                "Stop at the cart. Checkout and payment are the user's job.",
            ),
            nothingPersonal = true,
            kind = true,
        ),
        Playbook(
            "Shopping", setOf("in.amazon.mShop.android.shopping", "com.flipkart.android", "com.myntra.android"),
            listOf("amazon", "flipkart", "myntra", "shopping"),
            listOf(
                "Search with the bar at the top; pick a suggestion or submit. The first results are often ads marked Sponsored.",
                "Open the product, check size, colour and price, scroll down to Add to cart (it can be below the picture and offers) and tap it. Close any protection plan or add-on offer without taking it.",
                "To check, open the cart (the trolley icon).",
                "Never tap Buy now, Place order or Proceed to pay: stop and hand over to the user.",
            ),
            nothingPersonal = true,
            kind = true,
        ),
        Playbook(
            "Rides", setOf("com.ubercab", "com.olacabs.customer", "com.rapido.passenger"), listOf("uber", "ola", "rapido", "cab", "auto", "ride"),
            listOf(
                "Set the destination in the \"Where to?\" box and pick it from the suggestions. Leave the pickup at the current location unless the user said otherwise.",
                "If the user named the kind of ride (auto, bike, Uber Go), choose it. If not, ask once with the two or three options that make sense and their prices.",
                "The phone asks the user before the ride is booked; anything about payment is the user's job.",
            ),
            nothingPersonal = true,
            kind = true,
        ),
        Playbook(
            "Google Maps", setOf("com.google.android.apps.maps"), listOf("maps"),
            listOf("Search here is the bar at the top. For turn-by-turn directions the start_navigation tool of the main assistant is better."),
            nothingPersonal = true,
        ),
    )

    /** The app is known to show nothing private (a shop, a map). By package only: a name or the task's words could be anything. */
    fun nothingPersonal(packageName: String?): Boolean =
        packageName != null && all.any { packageName in it.packages && it.nothingPersonal }

    /**
     * The playbook for the app on screen ([packageName]) or named in the task. Package wins over
     * name, and the app's name over words in the task. Null when none fits.
     */
    fun select(packageName: String?, appLabel: String?, task: String): Playbook? {
        packageName?.let { pkg -> all.firstOrNull { pkg in it.packages }?.let { return it } }
        appLabel?.let { label -> all.firstOrNull { matches(it, label) }?.let { return it } }
        // In an app Nova knows nothing about, "web" or "mail" in the task doesn't make it Chrome or Gmail.
        val otherApp = packageName != null && "launcher" !in packageName
        return all.firstOrNull { (it.kind || !otherApp) && matches(it, task) }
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
