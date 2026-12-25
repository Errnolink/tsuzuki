package tachiyomi.data.category

import tachiyomi.domain.category.model.Category

object CategoryMapper {
    fun mapCategory(
        id: Long,
        name: String,
        order: Long,
        flags: Long,
        // KMK -->
        hidden: Long,
        // KMK <--
        uid: Long,
        version: Long,
        lastModifiedAt: Long,
        icon: String?,
    ): Category {
        return Category(
            id = id,
            name = name,
            order = order,
            flags = flags,
            // KMK -->
            hidden = hidden == 1L,
            // KMK <--
            uid = uid,
            version = version,
            lastModifiedAt = lastModifiedAt,
            icon = icon,
        )
    }
}
