package com.kg.merapaisa.ui.backup

import com.kg.merapaisa.data.RestoreMode
import com.kg.merapaisa.ui.format.listed

/** What a restore means for the people connected with this phone, said before it is done. Null for nobody. */
internal fun beforeRestore(mode: RestoreMode, names: List<String>): String? = when {
    names.isEmpty() -> null
    mode == RestoreMode.Replace ->
        "You're connected with ${listed(names)}. Once this is done, your phones compare, and anything only one of you has waits for a yes."
    else -> "You're connected with ${listed(names)}, so they're asked about the entries this adds."
}

/** The same once it is done. [alone] are the connections that nobody in the new ledger belongs to. */
internal fun afterRestore(mode: RestoreMode, names: List<String>, alone: List<String>): String = listOfNotNull(
    when {
        names.isEmpty() -> null
        mode == RestoreMode.Replace -> "Your phone now compares with ${listed(names.map { "$it's" })}, and anything only one of you has waits for a yes."
        else -> "${listed(names)} ${if (names.size == 1) "is" else "are"} asked about the new entries."
    },
    when (alone.size) {
        0 -> null
        1 -> "This file has nobody for your connection with ${alone.single()}. Choose who they are in Settings, under Connected people."
        else -> "This file has nobody for your connections with ${listed(alone)}. Choose who they are in Settings, under Connected people."
    }
).joinToString(" ")

/** What a backup doesn't have in it, or nothing. */
internal fun notInTheBackup(disputed: Int): String = when (disputed) {
    0 -> ""
    1 -> " 1 disputed entry isn't in it, because it doesn't count."
    else -> " $disputed disputed entries aren't in it, because they don't count."
}
