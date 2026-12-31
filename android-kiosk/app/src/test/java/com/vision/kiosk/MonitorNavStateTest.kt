package com.vision.kiosk

import com.vision.kiosk.util.MonitorNavState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorNavStateTest {

    @Test
    fun pairedPcs_listThenDetail_backKeyAndTabTapReturnToList() {
        val listVis = MonitorNavState.visibility(
            hasPairedPcs = true,
            hasServer = true,
            showServerDetail = false
        )
        assertTrue(listVis.showList)
        assertFalse(listVis.showBackStrip)

        val detailVis = MonitorNavState.visibility(
            hasPairedPcs = true,
            hasServer = true,
            showServerDetail = true
        )
        assertFalse(detailVis.showList)
        assertTrue(detailVis.showBackStrip)

        val backKey = MonitorNavState.onBackPressed(
            isDashboardMode = true,
            showServerDetail = true,
            hasPairedPcs = true
        )
        assertTrue(backKey.consumed)
        assertFalse(backKey.showServerDetail)

        val afterTabRetap = MonitorNavState.onDashboardTabTapped(
            alreadyInDashboard = true,
            showServerDetail = true
        )
        assertFalse(afterTabRetap)

        val afterBackButton = MonitorNavState.onBackButtonClicked(
            showServerDetail = true,
            hasPairedPcs = true
        )
        assertFalse(afterBackButton)
    }

    @Test
    fun noPairedPcs_withServer_opensDetailDirectlyAndHidesBackStrip() {
        val vis = MonitorNavState.visibility(
            hasPairedPcs = false,
            hasServer = true,
            showServerDetail = false
        )
        assertFalse(vis.showList)
        assertFalse(vis.showBackStrip)

        val visEvenIfFlagTrue = MonitorNavState.visibility(
            hasPairedPcs = false,
            hasServer = true,
            showServerDetail = true
        )
        assertFalse(visEvenIfFlagTrue.showList)
        assertFalse(visEvenIfFlagTrue.showBackStrip)

        val backKey = MonitorNavState.onBackPressed(
            isDashboardMode = true,
            showServerDetail = true,
            hasPairedPcs = false
        )
        assertFalse(backKey.consumed)
        assertTrue(backKey.showServerDetail)
    }

    @Test
    fun noPairedPcs_withoutServer_showsListAndHidesBackStrip() {
        val vis = MonitorNavState.visibility(
            hasPairedPcs = false,
            hasServer = false,
            showServerDetail = false
        )
        assertTrue(vis.showList)
        assertFalse(vis.showBackStrip)
    }

    @Test
    fun offlineServerDetail_withPairedPcs_allowsBackNavigationToList() {
        // Çevrimdışı sunucu ayrıntısında da (hasServer = true, host = null) geri şeridi görünür
        // ve hem geri düğmesi hem sistem Geri tuşu listeye döndürür.
        val vis = MonitorNavState.visibility(
            hasPairedPcs = true,
            hasServer = true,
            showServerDetail = true
        )
        assertEquals(MonitorNavState.Visibility(showList = false, showBackStrip = true), vis)

        val afterBackBtn = MonitorNavState.onBackButtonClicked(
            showServerDetail = true,
            hasPairedPcs = true
        )
        assertFalse(afterBackBtn)

        val afterBackKey = MonitorNavState.onBackPressed(
            isDashboardMode = true,
            showServerDetail = true,
            hasPairedPcs = true
        )
        assertEquals(MonitorNavState.BackResult(consumed = true, showServerDetail = false), afterBackKey)
    }

    @Test
    fun nonDashboardMode_doesNotConsumeBackKey() {
        val backKey = MonitorNavState.onBackPressed(
            isDashboardMode = false,
            showServerDetail = true,
            hasPairedPcs = true
        )
        assertFalse(backKey.consumed)
        assertTrue(backKey.showServerDetail)

        val switchingIntoDashboard = MonitorNavState.onDashboardTabTapped(
            alreadyInDashboard = false,
            showServerDetail = true
        )
        assertTrue(switchingIntoDashboard)
    }
}
