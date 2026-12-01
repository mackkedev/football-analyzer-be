package com.footballanalyzer.scheduler;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.*;

/** Which scheduled time a catch-up refers to after the computer slept through it. */
class AgentCatchUpTest {

    private static ZonedDateTime at(int day, int hour, int minute) {
        return ZonedDateTime.of(2026, 11, day, hour, minute, 0, 0, StryktipsetAgentScheduler.STOCKHOLM);
    }

    @Test
    void lastDueIsTheLatestFireWithinTheWindow() {
        Duration window = StryktipsetAgentScheduler.CATCH_UP_WINDOW;
        // Asleep 03:27–11:29 on Sunday 29 Nov: the Sunday 10:00 settlement was due
        assertEquals(at(29, 10, 0), StryktipsetAgentScheduler.lastDue("0 0 10 * * SUN", at(29, 11, 37), window));
        // Exactly at the fire time it counts as due (the cron method itself goes through the same check)
        assertEquals(at(29, 11, 0), StryktipsetAgentScheduler.lastDue("0 0 11 * * SUN", at(29, 11, 0), window));
        // Before this week's time: last week's is outside the window, so nothing to catch up
        assertNull(StryktipsetAgentScheduler.lastDue("0 0 21 * * FRI", at(27, 20, 0), window));
        // Friday 21:00 missed, woke Saturday 09:00: still caught up
        assertEquals(at(27, 21, 0), StryktipsetAgentScheduler.lastDue("0 0 21 * * FRI", at(28, 9, 0), window));
        assertNull(StryktipsetAgentScheduler.lastDue("inte en cron", at(28, 9, 0), window));
    }
}
