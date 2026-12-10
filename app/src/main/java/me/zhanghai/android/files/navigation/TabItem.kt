/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.navigation

import android.os.Parcelable
import java8.nio.file.Path
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import me.zhanghai.android.files.filelist.name
import me.zhanghai.android.files.util.ParcelableParceler
import java.util.Random

@Parcelize
data class TabItem internal constructor(
    val id: Long,
    val path: @WriteWith<ParcelableParceler> Path
) : Parcelable {
    constructor(path: Path) : this(Random().nextLong(), path)

    val title: String
        get() = path.name.ifEmpty { path.toString() }
}
