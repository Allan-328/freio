package dev.freio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RulesTest {
    private val rules = Rules(backgroundMs = 60_000, inactiveMs = 60_000)
    private val used = State(seenForeground = true)
    private val bg = Facts(running = true)

    private fun at(time: Long, f: Facts = bg, r: Rules = rules, s: State = used.copy(leftAt = 0)) =
        decide(time, r, f, s).first

    @Test fun standbyThenStop() {
        assertEquals(Action.NONE, at(59_000))
        val (action, state) = decide(60_000, rules, bg, used.copy(leftAt = 0))
        assertEquals(Action.STANDBY, action)
        assertEquals(Action.NONE, at(70_000, s = state))
        assertEquals(Action.STOP, at(120_000, s = state))
    }

    @Test fun methods() {
        assertEquals(Action.STOP, at(60_000, r = rules.copy(method = Method.STOP_ONLY)))
        assertEquals(Action.STANDBY, at(999_000, r = rules.copy(method = Method.STANDBY_ONLY)))
        assertEquals(Action.NONE, at(999_000, r = rules.copy(backgroundMs = NEVER)))
    }

    @Test fun foregroundAndMusicAreSafe() {
        assertEquals(Action.NONE, at(999_000, bg.copy(foreground = true)))
        assertEquals(Action.NONE, at(999_000, bg.copy(playing = true)))
        // pausado com notificação: pode ir para standby, mas não é encerrado
        val paused = bg.copy(mediaSession = true, notification = true)
        assertEquals(Action.STANDBY, at(999_000, paused))
    }

    @Test fun serviceWithNotificationUnlessAggressive() {
        val f = bg.copy(foregroundService = true, notification = true)
        assertEquals(Action.NONE, at(999_000, f))
        assertEquals(Action.STOP, at(999_000, f.copy(aggressive = true)))
        assertEquals(Action.STOP, at(999_000, f, rules.copy(autoAggressive = true)))
    }

    @Test fun allowSync() {
        val f = bg.copy(allowSync = true, notification = true)
        assertEquals(Action.NONE, at(999_000, f))
        assertEquals(Action.STOP, at(999_000, f.copy(notification = false)))
    }

    @Test fun swipedAndNoActivity() {
        assertEquals(Action.STOP, at(1, bg.copy(swiped = true)))
        val woke = bg.copy(hasActivity = false)
        assertEquals(Action.STOP, at(30_000, woke, s = State(leftAt = 0)))
        assertEquals(Action.NONE, at(30_000, woke))
    }

    @Test fun doesNotInsistAfterStop() {
        val r = rules.copy(method = Method.STOP_ONLY)
        val (action, state) = decide(60_000, r, bg, used.copy(leftAt = 0))
        assertEquals(Action.STOP, action)
        assertEquals(Action.NONE, decide(90_000, r, bg.copy(hasActivity = false), state).first)
    }

    @Test fun veryLongNeverStops() {
        val r = rules.copy(backgroundMs = NEVER)
        assertEquals(Action.NONE, at(999_000, bg.copy(swiped = true), r))
    }

    @Test fun pictureInPictureAndOtherUsers() {
        val dump = """
            * Task{1 #5 type=standard A=10:com.pip U=0 visible=true mode=pinned}
              * Hist #0: ActivityRecord{2b u0 com.pip/.Main t5}
            * Task{3 #6 type=standard A=11:com.clone U=999 visible=false mode=fullscreen}
              * Hist #0: ActivityRecord{4c u999 com.clone/.Main t6}
        """
        assertEquals(setOf("com.pip") to setOf("com.pip"), Parse.activities(dump))
    }

    @Test fun oomAdj() {
        assertEquals(
            mapOf(12 to 900, 13 to -800),
            Parse.adj("/proc/12/oom_score_adj:900\n/proc/13/oom_score_adj:-800\nerro")
        )
    }

    @Test fun statusAndTime() {
        assertEquals(3_723_000L, etimeMs("01:02:03"))
        assertEquals(90_000_000L, etimeMs("1-01:00:00"))
        assertEquals(Status("Standby em", 60_000), explain(10_000, rules, bg, used.copy(leftAt = 0)))
        assertEquals(
            Status("Fecha em", 120_000),
            explain(70_000, rules, bg, used.copy(leftAt = 0, idled = true))
        )
    }

    @Test fun staleResumedIsNotForeground() {
        val dump = """
              mLastFocusedResumedActivity: ActivityRecord{1a u0 com.old/.Main t1}
              ResumedActivity: ActivityRecord{2b u0 com.now/.Main t2}
        """
        assertEquals(setOf("com.now"), Parse.activities(dump)!!.first)
    }

    @Test fun parsers() {
        val dump = """
              topResumedActivity=ActivityRecord{1a u0 com.a/.Main t1}
              * Hist #0: ActivityRecord{2b u0 com.b/.Main t2}
        """
        assertEquals(setOf("com.a") to setOf("com.a", "com.b"), Parse.activities(dump))
        assertNull(Parse.activities("Permission Denial"))
        assertEquals(
            setOf("com.m"),
            Parse.media("  package=com.m\n  state=PlaybackState {state=PLAYING(3), x}").first
        )
        assertEquals(
            setOf<String>(),
            Parse.media("  package=com.m\n  state=PlaybackState {state=2, x}").first
        )
        assertEquals(setOf("com.n"), Parse.notifications("0|com.n|1|null|10001"))
        assertEquals(
            setOf("com.s"),
            Parse.foregroundServices("* ServiceRecord{9 u0 com.s/.S}\n  isForeground=true")
        )
        assertEquals(
            "com.p",
            Parse.processes(
                "PID UID ELAPSED RSS NAME\n 12 10001 01:02 300 com.p:push\n" +
                    " 13 99910001 01:02 300 com.clone"
            ).single().pkg
        )
    }

    @Test fun sections() {
        assertEquals(Section.LIST_OPEN, sectionOf(false, false, true, 905, false))
        assertEquals(Section.LIST_CLOSED, sectionOf(false, false, true, null, true))
        assertEquals(Section.STOPPED, sectionOf(false, false, false, null, true))
        assertEquals(Section.CLOSED, sectionOf(false, false, false, null, false))
        assertEquals(Section.ALWAYS, sectionOf(false, false, false, -800, false))
        assertEquals(Section.CACHED, sectionOf(false, false, false, 900, false))
        assertEquals(Section.IN_USE, sectionOf(false, true, true, 0, false))
        assertEquals(Section.DISABLED, sectionOf(true, false, true, null, false))
    }

    @Test fun orientationHistoryIsNotAnActivity() {
        val dump = """
            source=ActivityRecord{1 u0 com.old.game/.Main t3} SCREEN_ORIENTATION_PORTRAIT
            * Task{2 #4 mode=fullscreen visible=true}
              * Hist #0: ActivityRecord{3 u0 com.app/.Main t4}
        """.trimIndent()
        assertEquals(setOf("com.app"), Parse.activities(dump)!!.second)
    }

    @Test fun finishedActivitiesDoNotCount() {
        val dump = """
            * Task{1 #2 mode=freeform visible=true}
              mLastPausedActivity: ActivityRecord{1 u0 com.picker/.Pick t-1 f}}
              * Hist #0: ActivityRecord{2 u0 com.app/.Main t2}
        """.trimIndent()
        assertEquals(setOf("com.app") to setOf("com.app"), Parse.activities(dump))
    }

    @Test fun history() {
        var text = ""
        repeat(COMEBACK_LIMIT) {
            text = History.add(text, Event(1_000L + it, "a", Action.STOP, true))
        }
        text = History.add(text, Event(2_000, "a", Action.STOP, false))
        text = History.add(text, Event(3_000, "a", Action.STANDBY, true))
        val events = History.parse(text)
        assertEquals(3_000L, events.first().at)
        assertEquals(COMEBACK_LIMIT, History.comebacks(events, "a", 4_000))
        assertEquals(0, History.comebacks(events, "a", 2 * HOUR))
        assertEquals(listOf(AppStats("a", 5, 4, 2_000)), History.stats(events, 0))
        // O que tem mais de uma semana sai do histórico
        val later = History.add(text, Event(8 * 24 * HOUR, "b", Action.STOP, false))
        assertEquals(1, History.parse(later).size)
    }

    @Test fun standbyList() {
        val out = "com.a Idle=true\ncom.b Idle=false\ncom.c Error: unknown\n"
        assertEquals(setOf("com.a"), Parse.idle(out))
    }
}
