package com.nova.agent.routines

import com.nova.agent.apps.LaunchableApp
import com.nova.agent.context.PhoneNumber
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutineRulesTest {
    private val apps = listOf(
        LaunchableApp("Google", "com.google.android.googlequicksearchbox"),
        LaunchableApp("YouTube", "com.google.android.youtube"),
        LaunchableApp("Zepto", "com.zeptoconsumerapp"),
        LaunchableApp("PhonePe", "com.phonepe.app"),
        LaunchableApp("Play Store", "com.android.vending"),
        LaunchableApp("Instagram", "com.instagram.android"),
        LaunchableApp("Instagram Lite", "com.instagram.lite"),
    )
    private val contacts = listOf("Shruti Rao", "Rahul Verma")
    private val env = RoutineEnv(apps, contacts)

    private fun step(tool: String, vararg args: Pair<String, String>) = RoutineStep(tool, args.toMap())

    private val goodMorning = Routine(
        "r1", "Good morning",
        listOf(
            step("next_alarm"),
            step("use_app", "app_name" to "google", "task" to "show today's weather"),
            step("play_music", "query" to "morning playlist", "app" to "any"),
        ),
    )

    private fun valid(r: Routine, others: List<Routine> = emptyList()): Routine {
        val v = RoutineRules.validate(r, others, env)
        assertTrue("expected valid, got $v", v is RoutineRules.Result.Valid)
        return (v as RoutineRules.Result.Valid).routine
    }

    private fun problems(r: Routine, others: List<Routine> = emptyList(), e: RoutineEnv = env): List<RoutineRules.Problem> {
        val v = RoutineRules.validate(r, others, e)
        assertTrue("expected invalid, got $v", v is RoutineRules.Result.Invalid)
        return (v as RoutineRules.Result.Invalid).problems
    }

    // --- format ----------------------------------------------------------------------------

    @Test fun `routines round trip, including tabs, newlines and equals signs in messages`() {
        val odd = Routine("r2", "Leaving work", listOf(step("send_sms", "contact" to "Shruti Rao", "message" to "Leaving now\n\tsee you = soon \\o/")))
        val list = listOf(goodMorning, odd)
        assertEquals(list, Routines.decode(Routines.encode(list)))
    }

    @Test fun `corrupt lines are skipped and a routine without steps is dropped`() {
        val good = Routines.encode(listOf(goodMorning))
        assertEquals(listOf(goodMorning), Routines.decode("junk\nS\tplay_music\tquery=x\nR\tempty\tNo steps\n$good"))
    }

    // --- validation ------------------------------------------------------------------------

    @Test fun `a normal routine is valid and apps resolve to their exact label`() {
        val r = valid(goodMorning)
        assertEquals("Google", r.steps[1].args["app_name"])
        assertEquals("any", r.steps[2].args["app"])
    }

    @Test fun `optional fields get their defaults and unknown fields are dropped`() {
        val r = valid(Routine("r", "Commute", listOf(step("start_navigation", "destination" to "home", "evil" to "x"))))
        assertEquals(mapOf("destination" to "home", "travel_mode" to "driving"), r.steps.single().args)
    }

    @Test fun `only allowlisted tools can be steps`() {
        for (tool in listOf("run_routine", "remember", "forget", "recall", "remember_correction", "ask_user", "tap", "made_up")) {
            assertTrue(tool, problems(Routine("r", "Bad one", listOf(step(tool)))).isNotEmpty())
        }
    }

    @Test fun `step and use_app caps`() {
        val eleven = (1..11).map { step("next_alarm") }
        assertTrue(problems(Routine("r", "Too long", eleven)).any { it.step == null })
        val apps = (1..4).map { step("use_app", "app_name" to "YouTube", "task" to "search lofi") }
        assertTrue(problems(Routine("r", "Too many apps", apps)).any { it.step == null })
        assertTrue(problems(Routine("r", "Empty", emptyList())).isNotEmpty())
    }

    @Test fun `names must be real and unique`() {
        problems(goodMorning.copy(name = " "))
        problems(goodMorning.copy(name = "Ok")) // run_routine could never match it as the user's own words
        problems(goodMorning.copy(name = "x".repeat(41)))
        problems(goodMorning.copy(id = "other", name = "good  MORNING"), others = listOf(goodMorning))
        valid(goodMorning, others = listOf(goodMorning)) // editing itself is fine
    }

    @Test fun `numbers and secrets can't be in any step`() {
        assertTrue(problems(Routine("r", "Bad", listOf(step("send_sms", "contact" to "Shruti Rao", "message" to "call 98450 12345")))).isNotEmpty())
        assertTrue(problems(Routine("r", "Bad", listOf(step("use_app", "app_name" to "YouTube", "task" to "type my password hunter2")))).isNotEmpty())
        assertTrue(problems(Routine("r", "Bad", listOf(step("start_navigation", "destination" to "the OTP office")))).isNotEmpty())
    }

    @Test fun `payment apps, payment tasks and guarded system apps are refused at save time`() {
        assertTrue(problems(Routine("r", "Pay", listOf(step("open_app", "app_name" to "PhonePe")))).isNotEmpty())
        assertTrue(problems(Routine("r", "Pay", listOf(step("use_app", "app_name" to "Zepto", "task" to "add milk and check out")))).isNotEmpty())
        assertTrue(problems(Routine("r", "Store", listOf(step("use_app", "app_name" to "Play Store", "task" to "update apps")))).isNotEmpty())
        // A message that mentions paying is still a message; the policy checks payments at run time.
        valid(Routine("r", "Rent", listOf(step("send_sms", "contact" to "Shruti Rao", "message" to "I'll pay the rent today"))))
    }

    @Test fun `apps and contacts must resolve to exactly one`() {
        assertTrue(problems(Routine("r", "Insta", listOf(step("open_app", "app_name" to "insta")))).isNotEmpty())
        assertTrue(problems(Routine("r", "Nope", listOf(step("open_app", "app_name" to "Snapchat")))).isNotEmpty())
        val r = valid(Routine("r", "Call", listOf(step("call_contact", "contact" to "shruti"))))
        assertEquals("Shruti Rao", r.steps.single().args["contact"])
        assertTrue(problems(Routine("r", "Who", listOf(step("call_contact", "contact" to "Nobody Known")))).isNotEmpty())
    }

    @Test fun `numbers in fields are range-checked`() {
        assertTrue(problems(Routine("r", "Alarm", listOf(step("set_alarm", "hour" to "25", "minute" to "0")))).isNotEmpty())
        assertTrue(problems(Routine("r", "Timer", listOf(step("set_timer", "seconds" to "0")))).isNotEmpty())
        assertTrue(problems(Routine("r", "Media", listOf(step("media_control", "command" to "explode")))).isNotEmpty())
        valid(Routine("r", "Alarm", listOf(step("set_alarm", "hour" to "6", "minute" to "30"))))
    }

    @Test fun `structural checks run without the phone's lists`() {
        // On load the app has no app or contact lists yet: only structure is checked.
        val r = Routine("r", "Call", listOf(step("call_contact", "contact" to "anyone")))
        assertTrue(RoutineRules.validate(r, emptyList(), RoutineEnv.STRUCTURE_ONLY) is RoutineRules.Result.Valid)
        assertTrue(problems(Routine("r", "Nest", listOf(step("run_routine", "name" to "x"))), e = RoutineEnv.STRUCTURE_ONLY).isNotEmpty())
    }

    @Test fun `a text or call to a contact with several numbers must say which one`() {
        val phones = mapOf(
            "Shruti Rao" to listOf(PhoneNumber("98450 11111", "Mobile", false), PhoneNumber("080 2222 3333", "Work", false)),
            "Rahul Verma" to listOf(PhoneNumber("98450 44444", "Mobile", false)),
        )
        val e = RoutineEnv(apps, contacts, phones)
        val sms = Routine("r", "Leaving", listOf(step("send_sms", "contact" to "shruti rao", "message" to "leaving now")))
        val p = problems(sms, e = e)
        assertEquals(0, p.single().step)
        assertTrue(p.single().message, p.single().message.contains("Mobile, Work"))
        assertTrue("never digits", p.single().message.none { it.isDigit() })
        assertTrue(RoutineRules.validate(sms.copy(steps = listOf(sms.steps[0].copy(args = sms.steps[0].args + ("which_number" to "mobile")))), emptyList(), e) is RoutineRules.Result.Valid)
        assertTrue(RoutineRules.validate(Routine("r", "Call", listOf(step("call_contact", "contact" to "Rahul Verma"))), emptyList(), e) is RoutineRules.Result.Valid)
        val noNumber = RoutineEnv(apps, contacts, phones + ("Rahul Verma" to emptyList()))
        assertEquals("Rahul Verma has no phone number.", problems(Routine("r", "Call", listOf(step("call_contact", "contact" to "Rahul Verma"))), e = noNumber).single().message)
    }
    @Test fun `a WhatsApp step to a contact with two mobile numbers must say which one`() {
        val phones = mapOf(
            "Shruti Rao" to listOf(PhoneNumber("98450 11111", "Mobile", false), PhoneNumber("98450 22222", "Mobile", false)),
            "Rahul Verma" to listOf(PhoneNumber("98450 44444", "Mobile", false), PhoneNumber("080 2222 3333", "Work", false)),
        )
        val e = RoutineEnv(apps, contacts, phones)
        val wa = Routine("r", "Reached", listOf(step("send_whatsapp", "contact" to "Shruti Rao", "message" to "reached")))
        val p = problems(wa, e = e).single()
        assertTrue(p.message, p.message.contains("Mobile 1, Mobile 2"))
        assertTrue("never digits besides the labels", p.message.replace("Mobile 1", "").replace("Mobile 2", "").none { it.isDigit() })
        val picked = wa.copy(steps = listOf(wa.steps[0].copy(args = wa.steps[0].args + ("which_number" to "Mobile 2"))))
        assertEquals("Mobile 2", valid2(picked, e).steps.single().args["which_number"])
        // WhatsApp prefers the mobile, so one mobile plus a work number needs no choice.
        valid2(Routine("r", "Reached", listOf(step("send_whatsapp", "contact" to "Rahul Verma", "message" to "reached"))), e)
    }

    @Test fun `two contacts with the same name are refused at save time`() {
        val e = RoutineEnv(apps, listOf("Shruti Rao", "Shruti Rao", "Rahul Verma"))
        for (tool in listOf("call_contact", "send_sms", "send_whatsapp")) {
            val args = arrayOf("contact" to "Shruti Rao", "message" to "hi")
            val p = problems(Routine("r", "Hello", listOf(step(tool, *args))), e = e).single()
            assertTrue(p.message, p.message.contains("Two contacts are named Shruti Rao"))
        }
        valid2(Routine("r", "Hello", listOf(step("call_contact", "contact" to "Rahul Verma"))), e)
    }

    private fun valid2(r: Routine, e: RoutineEnv): Routine {
        val v = RoutineRules.validate(r, emptyList(), e)
        assertTrue("expected valid, got $v", v is RoutineRules.Result.Valid)
        return (v as RoutineRules.Result.Valid).routine
    }
    // --- triggers (M7) ---------------------------------------------------------------------

    private val india = java.time.ZoneId.of("Asia/Kolkata")
    private val monday6am = java.time.ZonedDateTime.of(2026, 12, 21, 6, 0, 0, 0, india)
    private val saving = RoutineEnv(apps, contacts, savingAt = monday6am, places = listOf("home", "work"), pinnedPlaces = setOf("home"))
    private val weekdays = setOf(java.time.DayOfWeek.MONDAY, java.time.DayOfWeek.FRIDAY)
    private fun weekly(h: Int = 7, days: Set<java.time.DayOfWeek> = weekdays, safe: Boolean = false) =
        RoutineTrigger(TriggerEvent.Weekly(java.time.LocalTime.of(h, 0), days), safe)

    @Test fun `triggers round trip in the file, and files without one still load`() {
        val list = listOf(
            goodMorning.copy(trigger = weekly(safe = true)),
            goodMorning.copy(id = "r2", name = "Leave", trigger = RoutineTrigger(TriggerEvent.Once(java.time.LocalDate.of(2026, 12, 21), java.time.LocalTime.of(18, 30)))),
            goodMorning.copy(id = "r3", name = "Arrive\tat work", trigger = RoutineTrigger(TriggerEvent.Place("my\twork", arriving = true))),
            goodMorning.copy(id = "r4", name = "Leave home", trigger = RoutineTrigger(TriggerEvent.Place("home", arriving = false))),
            goodMorning.copy(id = "r5", name = "No trigger"),
        )
        assertEquals(list, Routines.decode(Routines.encode(list)))
        // A v0.6 file has no T lines.
        assertEquals(null, Routines.decode("R\tr1\tGood morning\nS\tnext_alarm").single().trigger)
        // A broken T line is dropped, the routine kept.
        assertEquals(null, Routines.decode("R\tr1\tGood morning\nT\tweekly\t99:99\tMON\nS\tnext_alarm").single().trigger)
    }

    private fun triggerProblems(r: Routine, e: RoutineEnv = saving) = problems(r, e = e).filter { it.trigger }

    @Test fun `a time trigger needs a day, and a once trigger must be ahead`() {
        assertEquals(RoutineRules.NO_DAYS, triggerProblems(goodMorning.copy(trigger = weekly(days = emptySet()))).single().message)
        val past = RoutineTrigger(TriggerEvent.Once(java.time.LocalDate.of(2026, 12, 21), java.time.LocalTime.of(5, 30)))
        assertEquals(RoutineRules.TIME_PASSED, triggerProblems(goodMorning.copy(trigger = past)).single().message)
        val ahead = RoutineTrigger(TriggerEvent.Once(java.time.LocalDate.of(2026, 12, 21), java.time.LocalTime.of(18, 30)))
        assertEquals(ahead, (RoutineRules.validate(goodMorning.copy(trigger = ahead), emptyList(), saving) as RoutineRules.Result.Valid).routine.trigger)
    }

    @Test fun `run without asking only for routines whose every step is simple`() {
        val simple = Routine("r", "Morning news", listOf(step("next_alarm"), step("media_control", "command" to "pause")), weekly(safe = true))
        assertEquals(true, (RoutineRules.validate(simple, emptyList(), saving) as RoutineRules.Result.Valid).routine.trigger!!.runSafeSteps)
        assertEquals(RoutineRules.NOT_SIMPLE, triggerProblems(goodMorning.copy(trigger = weekly(safe = true))).single().message)
    }

    @Test fun `a place trigger needs a remembered place with its location set`() {
        fun place(name: String) = goodMorning.copy(trigger = RoutineTrigger(TriggerEvent.Place(name, arriving = true)))
        assertTrue(triggerProblems(place("gym")).single().message.contains("doesn't know a place called gym"))
        assertTrue(triggerProblems(place("work")).single().message.contains("where work is"))
        assertEquals("home", (RoutineRules.validate(place("Home"), emptyList(), saving) as RoutineRules.Result.Valid).routine.trigger!!.event.let { (it as TriggerEvent.Place).place })
    }

    @Test fun `command words can't be a routine's whole name`() {
        for (name in listOf("music", "Play music", "call", "stop", "cancel", "set alarm", "Nova")) {
            assertTrue(name, problems(goodMorning.copy(name = name), e = saving).any { it.step == null && it.message == RoutineRules.COMMAND_NAME })
        }
        valid(goodMorning.copy(name = "Good night music"))
        assertTrue(RoutineRules.validate(goodMorning.copy(name = "Night music"), emptyList(), saving) is RoutineRules.Result.Valid)
    }

    @Test fun `on load a routine keeps a once trigger that has passed, and a bad trigger is cleared, not the routine`() {
        val past = goodMorning.copy(trigger = RoutineTrigger(TriggerEvent.Once(java.time.LocalDate.of(2020, 1, 1), java.time.LocalTime.of(7, 0))))
        assertEquals(past, (RoutineRules.validate(past, emptyList(), RoutineEnv.STRUCTURE_ONLY) as RoutineRules.Result.Valid).routine)
        val noDays = goodMorning.copy(trigger = weekly(days = emptySet()))
        assertEquals(null, (RoutineRules.validate(noDays, emptyList(), RoutineEnv.STRUCTURE_ONLY) as RoutineRules.Result.Valid).routine.trigger)
        val optIn = goodMorning.copy(trigger = weekly(safe = true))
        assertEquals(weekly(safe = false), (RoutineRules.validate(optIn, emptyList(), RoutineEnv.STRUCTURE_ONLY) as RoutineRules.Result.Valid).routine.trigger)
        // An old routine called "music" still loads; the command-word rule is for new names.
        assertTrue(RoutineRules.validate(goodMorning.copy(name = "music"), emptyList(), RoutineEnv.STRUCTURE_ONLY) is RoutineRules.Result.Valid)
    }

    @Test fun `saving keeps the trigger`() {
        val r = goodMorning.copy(trigger = weekly())
        assertEquals(weekly(), (RoutineRules.validate(r, emptyList(), saving) as RoutineRules.Result.Valid).routine.trigger)
    }
}
