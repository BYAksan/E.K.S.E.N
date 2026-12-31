package com.vision.kiosk.ui

/**
 * Paket adından kurulum durumuna eşleyen bellek içi önbellek.
 * Ana iş parçacığında her karo kurulumunda tekrarlanan `PackageManager.getPackageInfo`
 * Binder IPC çağrılarını önler.
 */
class PackageInstallCache(
    private val lookup: (String) -> Boolean
) {
    private val entries = HashMap<String, Boolean>()

    fun isInstalled(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        return entries.getOrPut(packageName) { lookup(packageName) }
    }

    fun invalidate() {
        entries.clear()
    }

    fun invalidatePackage(packageName: String) {
        entries.remove(packageName)
    }

    fun size(): Int = entries.size
}

/**
 * Uygulamalar sekmesinin tembel karo çizim karar mantığı (saf Kotlin).
 * Sekme gizliyken gelen veri/tema/paket değişiklikleri yalnızca `cardsDirty`
 * bayrağını işaretler; sekme görünür olduğunda tek seferde çizilir.
 */
class AppsCardRenderState {

    var isTabVisible: Boolean = false
        private set

    var cardsDirty: Boolean = true
        private set

    var lastRenderedGridCols: Int = -1
        private set

    /**
     * Kartların yenilenmesi gerektiğinde çağrılır.
     * Sekme görünürse hemen çizilmesi için `true` döner; gizliyse `cardsDirty = true`
     * yapıp `false` döner.
     */
    fun requestRebuild(): Boolean {
        return if (isTabVisible) {
            true
        } else {
            cardsDirty = true
            false
        }
    }

    /**
     * Sekme görünür olduğunda çağrılır.
     * Yalnızca `cardsDirty` açıksa, yapılandırma değiştiyse veya ızgara sütun sayısı
     * değiştiyse `true` döner.
     */
    fun onTabShown(gridCols: Int, configChanged: Boolean): Boolean {
        isTabVisible = true
        return cardsDirty || configChanged || gridCols != lastRenderedGridCols
    }

    fun onTabHidden() {
        isTabVisible = false
    }

    fun onCardsRebuilt(gridCols: Int) {
        cardsDirty = false
        lastRenderedGridCols = gridCols
    }
}
