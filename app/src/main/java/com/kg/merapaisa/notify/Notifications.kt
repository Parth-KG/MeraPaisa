package com.kg.merapaisa.notify

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import androidx.core.os.bundleOf
import com.kg.merapaisa.MainActivity
import com.kg.merapaisa.R
import com.kg.merapaisa.SecurityStore
import com.kg.merapaisa.data.AppDatabase
import com.kg.merapaisa.data.Person
import com.kg.merapaisa.sync.Gate
import com.kg.merapaisa.sync.Outcome
import com.kg.merapaisa.sync.rules.Dispute
import com.kg.merapaisa.sync.rules.News
import com.kg.merapaisa.sync.rules.Refusal
import com.kg.merapaisa.sync.rules.Told
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/**
 * Tells this person what somebody they are connected with has done.
 *
 * Each entry has one notification, which a later change to it replaces. They name people and amounts, so with the
 * app lock on there is only a count, and a phone that hides such things on its lock screen shows that there too.
 */
class Notifications(
    private val context: Context,
    private val db: AppDatabase,
    /** The app lock is on, whether or not the app is open just now. */
    private val lockOn: suspend () -> Boolean = { SecurityStore.isAppLockEnabled(context).first() }
) {

    private val manager = NotificationManagerCompat.from(context)

    /** Whose history, or connection, is in front of this person, once for each of the two. They show all of this. */
    private val reading = MutableStateFlow(emptyList<Long>())

    fun reading(personId: Long, on: Boolean) {
        reading.update { if (on) it + personId else it - personId }
        if (on) read(personId)
    }

    /** The ledger is open in front of this person. Somebody who wants to connect is asked about there. */
    @Volatile
    var inFront = false
        set(now) {
            field = now
            if (now) manager.cancel(COUNTED)
        }

    val areAllowed: Boolean get() = manager.areNotificationsEnabled()

    private val kept = context.getSharedPreferences("mera_paisa_notifications", Context.MODE_PRIVATE)
    private val _unasked = MutableStateFlow(needsAsking && !areAllowed && !kept.getBoolean(ASKED, false))

    /** From Android 13 an app has to ask, and this one hasn't. A new phone is asked anew: no backup has this. */
    val unasked = _unasked.asStateFlow()

    fun asked() {
        kept.edit { putBoolean(ASKED, true) }
        _unasked.value = false
    }

    suspend fun tell(news: List<News>) {
        if (!areAllowed) return
        val quiet = db.syncDao().channels().filter { !it.notify }.mapNotNull { it.personId }.toSet()
        val told = news.filter {
            it.personId !in reading.value && !(inFront && it.what == Told.Asking) &&
                (it.personId !in quiet || it.what.isDispute || it.what.isAboutConnection)
        }
        if (told.isEmpty()) return
        makeChannels()
        if (lockOn()) return count(told)
        for ((personId, theirs) in told.groupBy { it.personId }) tell(db.personDao().getPersonNow(personId) ?: continue, theirs)
    }

    private fun tell(person: Person, news: List<News>) {
        val words = NewsWords(person.name, person.currency)
        val (entries, rest) = news.partition { !it.what.isDispute && !it.what.isAboutConnection }
        val about = entries.map { it.uid }.distinct().size
        if (about > MOST) {
            show(tag(person.id, ""), ENTRY, plain(ENTRIES, person.name, words.many(about, entries.last().balance), opens(person.id)).of(person.id))
            rest.forEach { tell(person, it, words) }
        } else news.forEach { tell(person, it, words) }
        show(null, person.id.toInt() + SUMMARIES, plain(ENTRIES, person.name, "", opens(person.id)).of(person.id).setGroupSummary(true))
    }

    private fun tell(person: Person, news: News, words: NewsWords) {
        // Opening the app is enough for that: the question is the first thing there.
        val tap = opens(person.id.takeIf { news.what != Told.Asking })
        val builder = plain(channelOf(news), person.name, words.of(news), tap).of(person.id)
        news.disputes?.let {
            builder.addAction(Offer(person.id, news.uid, news.seq, it, deleted = news.what == Told.Deleted || news.what == Told.Same).button())
        }
        show(tag(person.id, news.uid), ENTRY, builder)
    }

    /**
     * The Dispute button. It disputes what the notification showed and nothing else, and then says in the same place
     * what came of it. [send] is true once the other phone's person can hear of it.
     */
    internal suspend fun dispute(offer: Offer, gate: Gate, phoneIsLocked: Boolean, send: suspend () -> Boolean) {
        // The lock went on after this was shown, and nobody disputes what they can't see.
        if (lockOn()) return clear()
        val person = db.personDao().getPersonNow(offer.personId) ?: return read(offer.personId)
        if (phoneIsLocked) return answer(person, offer.uid, NewsWords.UNLOCK_FIRST, offer)
        when (val outcome = gate.disputeSeen(offer.personId, offer.uid, offer.how == Dispute.Entry, offer.seq)) {
            is Outcome.Refused -> when (outcome.why) {
                // A second tap, before the first had taken the button away.
                Refusal.Disputed -> Unit
                Refusal.Comparing -> answer(person, offer.uid, NewsWords.COMPARING)
                else -> answer(person, offer.uid, NewsWords.CHANGED_SINCE)
            }
            Outcome.Done -> answer(person, offer.uid, NewsWords(person.name, person.currency).disputed(offer.how, offer.deleted, send()))
        }
    }

    /** What came of a tap on Dispute, where the entry was. [offer] again if it can be tried again. */
    private fun answer(person: Person, uid: String, text: String, offer: Offer? = null) {
        val builder = plain(ENTRIES, person.name, text, opens(person.id)).of(person.id).setSilent(true)
        offer?.let { builder.addAction(it.button()) }
        show(tag(person.id, uid), ENTRY, builder)
    }

    /** With the app lock on, only that there is something. */
    private fun count(told: List<News>) {
        val channel = channelOf(told.firstOrNull { it.what.isDispute } ?: told.firstOrNull { it.what.isAboutConnection } ?: told.first())
        val count = told.size + (shown().firstOrNull { it.id == COUNTED }?.notification?.extras?.getInt(COUNT) ?: 0)
        show(null, COUNTED, plain(channel, NewsWords.APP, NewsWords.updates(count), opens(null)).addExtras(bundleOf(COUNT to count)))
    }

    /** Everything about [personId] has been seen, or they are gone. */
    private fun read(personId: Long) = shown().filter { it.notification.group == groupOf(personId) }.forEach { manager.cancel(it.tag, it.id) }

    /** The app lock has been turned on, and what is there names people and amounts. */
    fun clear() = manager.cancelAll()

    private fun shown(): List<StatusBarNotification> =
        context.getSystemService(NotificationManager::class.java).activeNotifications.toList()

    // --- Making them ---------------------------------------------------------------------------

    private fun plain(channel: String, title: String, text: String, tap: PendingIntent) = NotificationCompat.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(title)
        .setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setContentIntent(tap)
        .setAutoCancel(true)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setPublicVersion(
            NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(NewsWords.APP).setContentText(NewsWords.updates(1)).build()
        )

    private fun NotificationCompat.Builder.of(personId: Long) =
        setGroup(groupOf(personId)).setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)

    /** Opens someone's history, behind the app lock like everything else. */
    private fun opens(personId: Long?): PendingIntent = PendingIntent.getActivity(
        context, personId?.toInt() ?: 0, MainActivity.opening(context, personId), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun Offer.button(): NotificationCompat.Action {
        val intent = PendingIntent.getBroadcast(context, 0, intent(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // A locked phone asks to be unlocked first. Before Android 12 the receiver sees to that.
        return NotificationCompat.Action.Builder(0, NewsWords.DISPUTE, intent).setAuthenticationRequired(true).build()
    }

    // Asked for in the screens. Without it nothing is shown, and [areAllowed] has said so before anything got here.
    @SuppressLint("MissingPermission")
    private fun show(tag: String?, id: Int, builder: NotificationCompat.Builder) = manager.notify(tag, id, builder.build())

    /** What Android before 12 shows while the app fetches something it was woken for. */
    fun checking(): Notification {
        manager.createNotificationChannel(channel(CHECKING, NewsWords.CHECKING, NotificationManagerCompat.IMPORTANCE_MIN))
        return NotificationCompat.Builder(context, CHECKING).setSmallIcon(R.drawable.ic_notification).setContentTitle(NewsWords.CHECKING).build()
    }

    private fun makeChannels() = manager.createNotificationChannelsCompat(
        listOf(
            channel(ENTRIES, "Entries from others", NotificationManagerCompat.IMPORTANCE_DEFAULT),
            channel(DISPUTES, "Disputes", NotificationManagerCompat.IMPORTANCE_HIGH),
            channel(CONNECTIONS, "Connections", NotificationManagerCompat.IMPORTANCE_HIGH)
        )
    )

    private fun channel(id: String, name: String, importance: Int) = NotificationChannelCompat.Builder(id, importance).setName(name).build()

    private fun channelOf(news: News): String =
        if (news.what.isDispute) DISPUTES else if (news.what.isAboutConnection) CONNECTIONS else ENTRIES

    private fun tag(personId: Long, uid: String) = "$personId/$uid"
    private fun groupOf(personId: Long) = "person-$personId"

    internal companion object {
        const val FETCHING = 3
        private const val ENTRY = 1
        private const val COUNTED = 2
        /** Added to a person's number, so it never meets the others. */
        private const val SUMMARIES = 1_000

        private const val ENTRIES = "entries"
        private const val DISPUTES = "disputes"
        private const val CONNECTIONS = "connections"
        private const val CHECKING = "checking"
        private const val COUNT = "mera-paisa-count"
        private const val ASKED = "asked"
        private val needsAsking = Build.VERSION.SDK_INT >= 33

        /** More than this at once from one person is said in one line. Disputes never are. */
        private const val MOST = 5
    }
}

/** A Dispute button: one entry of [personId]'s, as message [seq] had left it. */
internal data class Offer(val personId: Long, val uid: String, val seq: Long, val how: Dispute, val deleted: Boolean) {

    fun intent(context: Context): Intent = Intent(context, DisputeReceiver::class.java)
        // What tells one button from another. Extras don't.
        .setData(Uri.Builder().scheme("dispute").authority(personId.toString()).appendPath(uid).build())
        .putExtra(PERSON, personId).putExtra(UID, uid).putExtra(SEQ, seq).putExtra(WHOLE, how == Dispute.Entry).putExtra(DELETED, deleted)

    companion object {
        private const val PERSON = "person"
        private const val UID = "uid"
        private const val SEQ = "seq"
        private const val WHOLE = "whole"
        private const val DELETED = "deleted"

        fun read(intent: Intent): Offer? = intent.getStringExtra(UID)?.let {
            Offer(
                intent.getLongExtra(PERSON, 0), it, intent.getLongExtra(SEQ, 0),
                if (intent.getBooleanExtra(WHOLE, true)) Dispute.Entry else Dispute.Change, intent.getBooleanExtra(DELETED, false)
            )
        }
    }
}
