package org.iurl.litegallery

import android.content.Context

internal fun Context.sortOrderLabel(sortOrder: String): String {
    return when (sortOrder) {
        "date_desc" -> getString(R.string.folder_sort_chip_date_desc)
        "date_asc" -> getString(R.string.folder_sort_chip_date_asc)
        "name_asc" -> getString(R.string.folder_sort_chip_name_asc)
        "name_desc" -> getString(R.string.folder_sort_chip_name_desc)
        "size_desc" -> getString(R.string.folder_sort_chip_size_desc)
        "size_asc" -> getString(R.string.folder_sort_chip_size_asc)
        else -> getString(R.string.folder_sort_chip_date_desc)
    }
}

internal fun Context.groupByLabel(groupBy: FolderGroupBy): String {
    return when (groupBy) {
        FolderGroupBy.NONE -> getString(R.string.group_none)
        FolderGroupBy.DATE -> getString(R.string.group_date)
        FolderGroupBy.NAME -> getString(R.string.group_name)
        FolderGroupBy.SIZE -> getString(R.string.group_size)
        FolderGroupBy.TYPE -> getString(R.string.group_type)
    }
}
