package tachiyomi.domain.category.model

import java.io.Serializable

data class Category(
    val id: Long,
    val name: String,
    val order: Long,
    val flags: Long,
    // KMK -->
    val hidden: Boolean,
    // KMK <--
    val uid: Long = 0,
    val version: Long = 0,
    val lastModifiedAt: Long = 0,
    /** The name of the chosen icon, kept as it came even if this version has no such icon. Null is the tag. */
    val icon: String? = null,
) : Serializable {

    val isSystemCategory: Boolean = id == UNCATEGORIZED_ID

    companion object {
        const val UNCATEGORIZED_ID = 0L

        /** What the tag is called where null cannot stand for it: in the picker, in backups and in sync. */
        const val TAG_ICON = "sell"
    }
}
