package com.vision.kiosk.util

/**
 * Monitör sekmesindeki liste / sunucu ayrıntısı görünürlük ve geri dönüş kuralları.
 */
object MonitorNavState {

    data class Visibility(
        val showList: Boolean,
        val showBackStrip: Boolean
    )

    data class BackResult(
        val consumed: Boolean,
        val showServerDetail: Boolean
    )

    fun visibility(
        hasPairedPcs: Boolean,
        hasServer: Boolean,
        showServerDetail: Boolean
    ): Visibility {
        val showList = if (!hasPairedPcs) !hasServer else !showServerDetail
        val showBackStrip = !showList && showServerDetail && hasPairedPcs
        return Visibility(showList = showList, showBackStrip = showBackStrip)
    }

    fun onBackPressed(
        isDashboardMode: Boolean,
        showServerDetail: Boolean,
        hasPairedPcs: Boolean
    ): BackResult {
        if (isDashboardMode && showServerDetail && hasPairedPcs) {
            return BackResult(consumed = true, showServerDetail = false)
        }
        return BackResult(consumed = false, showServerDetail = showServerDetail)
    }

    fun onBackButtonClicked(
        showServerDetail: Boolean,
        hasPairedPcs: Boolean
    ): Boolean {
        return if (showServerDetail && hasPairedPcs) false else showServerDetail
    }

    fun onDashboardTabTapped(
        alreadyInDashboard: Boolean,
        showServerDetail: Boolean
    ): Boolean {
        return if (alreadyInDashboard && showServerDetail) false else showServerDetail
    }
}
