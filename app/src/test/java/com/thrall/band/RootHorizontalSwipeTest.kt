package com.thrall.band

import com.thrall.band.ui.RootHorizontalSwipeAction
import com.thrall.band.ui.resolveRootHorizontalSwipe
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class RootHorizontalSwipeTest {
    private val today = LocalDate.of(2026, 12, 11)
    private val yesterday = LocalDate.of(2026, 12, 10)
    private val earliest = LocalDate.of(2026, 12, 9)

    @Test
    fun homeRightSwipeStepsThroughHistoryUntilEarliestDayThenOpensDrawer() {
        assertEquals(
            RootHorizontalSwipeAction.PREVIOUS_DAY,
            resolveRootHorizontalSwipe(
                selectedTab = 0,
                hasParent = false,
                swipeRight = true,
                selectedDate = today,
                today = today,
                earliestDate = earliest
            )
        )
        assertEquals(
            RootHorizontalSwipeAction.PREVIOUS_DAY,
            resolveRootHorizontalSwipe(
                selectedTab = 0,
                hasParent = false,
                swipeRight = true,
                selectedDate = yesterday,
                today = today,
                earliestDate = earliest
            )
        )
        assertEquals(
            RootHorizontalSwipeAction.OPEN_DRAWER,
            resolveRootHorizontalSwipe(
                selectedTab = 0,
                hasParent = false,
                swipeRight = true,
                selectedDate = earliest,
                today = today,
                earliestDate = earliest
            )
        )
        assertEquals(
            RootHorizontalSwipeAction.OPEN_DRAWER,
            resolveRootHorizontalSwipe(
                selectedTab = 0,
                hasParent = false,
                swipeRight = true,
                selectedDate = today,
                today = today,
                earliestDate = null
            )
        )
    }

    @Test
    fun homeLeftSwipeAdvancesDayUntilTodayThenSwitchesToDeviceTab() {
        assertEquals(
            RootHorizontalSwipeAction.NEXT_DAY,
            resolveRootHorizontalSwipe(
                selectedTab = 0,
                hasParent = false,
                swipeRight = false,
                selectedDate = earliest,
                today = today,
                earliestDate = earliest
            )
        )
        assertEquals(
            RootHorizontalSwipeAction.SWITCH_TO_DEVICE_TAB,
            resolveRootHorizontalSwipe(
                selectedTab = 0,
                hasParent = false,
                swipeRight = false,
                selectedDate = today,
                today = today,
                earliestDate = earliest
            )
        )
    }

    @Test
    fun deviceRightSwipeReturnsToHomeAndChildPagesIgnoreRootSwipes() {
        assertEquals(
            RootHorizontalSwipeAction.SWITCH_TO_HOME_TAB,
            resolveRootHorizontalSwipe(
                selectedTab = 2,
                hasParent = false,
                swipeRight = true,
                selectedDate = today,
                today = today,
                earliestDate = earliest
            )
        )
        assertEquals(
            RootHorizontalSwipeAction.NONE,
            resolveRootHorizontalSwipe(
                selectedTab = 2,
                hasParent = false,
                swipeRight = false,
                selectedDate = today,
                today = today,
                earliestDate = earliest
            )
        )
        assertEquals(
            RootHorizontalSwipeAction.NONE,
            resolveRootHorizontalSwipe(
                selectedTab = 0,
                hasParent = true,
                swipeRight = true,
                selectedDate = today,
                today = today,
                earliestDate = earliest
            )
        )
        assertEquals(
            RootHorizontalSwipeAction.NONE,
            resolveRootHorizontalSwipe(
                selectedTab = 2,
                hasParent = true,
                swipeRight = true,
                selectedDate = today,
                today = today,
                earliestDate = earliest
            )
        )
    }
}
