package com.nova.agent.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitiveActionsTest {

    private fun asks(vararg own: String, button: Boolean = false, around: List<String> = emptyList(), pkg: String = "com.app") =
        SensitiveActions.needsYes(own.toList(), button, around, pkg)

    @Test fun `commands that can't be undone ask`() {
        listOf(
            "Send", "Post", "Share now", "Delete chat", "Remove friend", "Book now", "Book Uber Go", "Submit", "Confirm pickup",
            "Uninstall", "Accept", "Subscribe", "Follow", "Call", "Publish", "Cancel order", "Cancel my ride", "Request ride",
            "Yes, delete", "Yes, delete everything from this device", "Swipe to book", "Press and hold to delete",
        ).forEach { assertTrue(it, asks(it)) }
        assertTrue(asks("Permanently delete 3 photos from all devices", button = true))
    }

    @Test fun `clearing, leaving, blocking and reserving ask`() {
        listOf("Clear chat", "Clear all messages", "Exit group", "Leave channel", "Block", "Block Rahul", "Report and block", "Empty trash now", "Reserve", "Reserve a table",
            "Repost", "Retweet", "Block a contact", "Delete number")
            .forEach { assertTrue(it, asks(it)) }
        assertTrue(asks("OK", around = listOf("Clear this chat?")))
        assertTrue(asks("OK", around = listOf("Delete number?")))
        listOf("Block 5, Koramangala", "Block B, Prestige Shantiniketan", "Block 5A", "Reposts", "Clear all", "Clear search", "Exit", "Reserve Bank of India keeps rates", "Unblock users list").forEach { assertFalse(it, asks(it)) }
    }

    @Test fun `a reply counts once it would post something`() {
        listOf("Reply", "Post reply", "Comment", "Tweet", "Add a comment").forEach { assertTrue(it, SensitiveActions.postsDraft(listOf(it))) }
        listOf("Comments", "View all 23 comments", "Replies", "Send").forEach { assertFalse(it, SensitiveActions.postsDraft(listOf(it))) }
    }

    @Test fun `finding your way around never asks`() {
        listOf(
            "Search", "Add to cart", "ADD", "View cart", "Next", "Following", "Cancel", "Filters", "Accept all cookies", "Post code",
            "Remove item", "Remove from cart", "Delete text", "Delete search", "Paneer 200 g", "2", "Sort by price",
            "The Little Book of Hygge by Meik Wiking", "Great phone, the camera is good and the call quality is fine",
        ).forEach { assertFalse(it, asks(it)) }
    }

    @Test fun `in a shop Remove and Confirm location are part of shopping, in a ride app they may not be`() {
        val shop = "com.zeptoconsumerapp"
        assertFalse(asks("Remove", pkg = shop))
        assertFalse(asks("Confirm location", pkg = shop))
        assertFalse(asks("Confirm delivery address", pkg = shop))
        assertTrue(asks("Remove"))
        assertTrue(asks("Confirm location", pkg = "com.ubercab"))
        assertTrue(asks("Confirm", pkg = shop))
        assertTrue(asks("Delete account", pkg = shop))
        assertTrue(asks("Remove address", pkg = shop))
    }

    @Test fun `a control that says nothing takes its meaning from what is around it`() {
        assertTrue(asks("OK", around = listOf("Delete this chat?")))
        assertTrue(asks(around = listOf("Are you sure you want to delete these photos?")))
        assertTrue(asks("\u20b945", around = listOf("Book this table")))
        assertTrue(asks("Proceed anyway", around = listOf("Delete 3 files?")))
        assertTrue(asks("Let's go", around = listOf("Submit your answers?")))
        assertFalse("plus is a quantity button", asks("+", around = listOf("Share this cart")))
        assertFalse(asks("OK", around = listOf("Your cart was updated")))
        assertFalse(asks("ADD", around = listOf("Delete this chat?")))
    }

    @Test fun `Hindi buttons count, other scripts say nothing`() {
        assertTrue(asks("\u092d\u0947\u091c\u0947\u0902"))
        assertTrue(asks("\u0939\u091f\u093e\u090f\u0902"))
        assertFalse(asks("\u0916\u094b\u091c\u0947\u0902"))
        assertTrue(SensitiveActions.saysNothing("\u0bb5\u0bbf\u0b9f\u0bc1"))
    }

    @Test fun `a title that starts with a verb is content, a long button is not`() {
        assertFalse(asks("Call Me Maybe - Carly Rae Jepsen - 1.6B views - 12 years ago"))
        assertTrue(asks("Send message to Rahul and everyone else in this group now", button = true))
    }

    @Test fun `the verb for the question`() {
        assertEquals("send", SensitiveActions.verbOf("Yes, send it"))
        assertEquals(null, SensitiveActions.verbOf("Add to cart"))
    }
}
