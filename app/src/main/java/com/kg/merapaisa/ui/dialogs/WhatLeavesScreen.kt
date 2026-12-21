package com.kg.merapaisa.ui.dialogs

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.kg.merapaisa.LocalAppTheme
import com.kg.merapaisa.ui.Paragraph
import com.kg.merapaisa.ui.ScreenFrame
import com.kg.merapaisa.ui.theme.Spacing

/** Settings, "What leaves this phone". Everything that does, and nothing that doesn't. */
@Composable
fun WhatLeavesScreen(onClose: () -> Unit) {
    val theme = LocalAppTheme.current
    ScreenFrame(title = "What leaves this phone", onBack = onClose) {
        // Each paragraph names what it is about in its first words, so the page needs no headings.
        WhatLeaves.paragraphs.forEachIndexed { index, words ->
            item {
                if (index > 0) Spacer(Modifier.height(Spacing.md))
                Paragraph(words, colour = theme.textPrimary)
            }
        }
    }
}

internal object WhatLeaves {
    val paragraphs = listOf(
        "No account, no sign-up, no phone number. Until you connect with someone, Mera Paisa sends nothing about your ledger anywhere.",
        "When you connect with someone, what you share with them passes through Mera Paisa's relay, run by the developer on " +
            "Cloudflare. It is encrypted on your phone so only their phone can read it, and deleted within a day once both phones " +
            "have it, or after 30 days at most. A sealed copy can stay in Cloudflare's own backups for up to 7 days after that.",
        "The relay can see that two phones are connected, when they exchange updates, and roughly how big each one is. It never " +
            "sees names, amounts, notes or currencies. It also sees your phone's internet address, as any website does, and uses " +
            "it only to stop misuse. It doesn't keep it.",
        "Google's Firebase Cloud Messaging wakes the phone. Google sees that a notification was sent, never what it says.",
        "Reminders, summaries, update links, backups and exports go where you send them, when you send them. Weekly backups, if " +
            "you've turned them on, go to the folder you picked.",
        "Android copies your ledger to your Google account, if backup is on in your phone's settings. You can turn it off there.",
        "Mera Paisa asks Frankfurter for the rate between two currencies, and GitHub whether there is a newer version. Neither is " +
            "told a name, an amount or anything else from your ledger."
    )
}
