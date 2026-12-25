package tachiyomi.domain.merge

/**
 * Runtime mirror of [dev.errnolink.tsuzuki.data.merge.store.MergeStoreSwitch.ENABLED] for modules
 * below `app`. Defaults to false so no migration-60 table is read or written while conversion is off.
 */
object MergeUseSwitch {
    @Volatile
    var enabled: Boolean = false
        private set

    fun setEnabled(value: Boolean) {
        enabled = value
    }

    inline fun <T> withEnabled(value: Boolean, block: () -> T): T {
        val previous = enabled
        setEnabled(value)
        return try {
            block()
        } finally {
            setEnabled(previous)
        }
    }
}
