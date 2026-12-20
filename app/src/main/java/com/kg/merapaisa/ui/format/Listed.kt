package com.kg.merapaisa.ui.format

/** "A", "A and B", "A, B and C". Past [most], "A, B and 2 more", so a sentence stays readable at any length. */
internal fun listed(items: List<String>, most: Int = Int.MAX_VALUE): String {
    val shown = if (items.size <= most) items else items.take(most - 1) + "${items.size - most + 1} more"
    return if (shown.size <= 1) shown.firstOrNull().orEmpty() else shown.dropLast(1).joinToString(", ") + " and " + shown.last()
}
