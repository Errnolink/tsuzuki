package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import tachiyomi.domain.category.model.Category

@Serializable
class BackupCategory(
    @ProtoNumber(1) var name: String = "",
    @ProtoNumber(2) var order: Long = 0,
    @ProtoNumber(3) var id: Long = 0,
    // @ProtoNumber(3) val updateInterval: Int = 0, 1.x value not used in 0.x
    @ProtoNumber(100) var flags: Long = 0,
    @ProtoNumber(601) var version: Long = 0,
    @ProtoNumber(602) var uid: Long = 0,
    @ProtoNumber(603) var lastModifiedAt: Long = 0,
    // KMK -->
    @ProtoNumber(900) var hidden: Boolean = false,
    // KMK <--
    /**
     * The name of the category's icon, [Category.TAG_ICON] for the tag. Null only where the writer knows no icons: an
     * older version, or another app. A number far from those the forks use; they skip it.
     */
    @ProtoNumber(7310) var icon: String? = null,
    // SY specific values
    /*@ProtoNumber(600) var mangaOrder: List<Long> = emptyList(),*/
) {
    fun toCategory(id: Long) = Category(
        id = id,
        name = this@BackupCategory.name,
        flags = this@BackupCategory.flags,
        order = this@BackupCategory.order,
        uid = uid,
        version = version,
        lastModifiedAt = lastModifiedAt,
        // KMK -->
        hidden = this@BackupCategory.hidden,
        // KMK <--
        icon = storedIcon,
        /*mangaOrder = this@BackupCategory.mangaOrder*/
    )

    /** The icon as the database keeps it, where the tag is null. */
    val storedIcon: String? get() = icon?.takeUnless { it.isBlank() || it == Category.TAG_ICON }
}

val backupCategoryMapper = { category: Category ->
    BackupCategory(
        id = category.id,
        name = category.name,
        order = category.order,
        flags = category.flags,
        uid = category.uid,
        version = category.version,
        lastModifiedAt = category.lastModifiedAt,
        // KMK -->
        hidden = category.hidden,
        // KMK <--
        icon = category.icon ?: Category.TAG_ICON,
    )
}
