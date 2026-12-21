package com.kg.merapaisa

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import android.graphics.Color
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kg.merapaisa.sync.SyncGraph
import com.kg.merapaisa.ui.AppLockViewModel
import com.kg.merapaisa.ui.LockedScreen
import com.kg.merapaisa.ui.MainScreen
import com.kg.merapaisa.ui.MainViewModel
import com.kg.merapaisa.ui.connect.ConnectViewModel
import com.kg.merapaisa.ui.hasScreenLock
import com.kg.merapaisa.ui.openScreenLockSettings
import com.kg.merapaisa.ui.promptToUnlock
import com.kg.merapaisa.ui.theme.MeraPaisaTheme

/**
 * A FragmentActivity rather than a plain ComponentActivity because BiometricPrompt needs one.
 */
class MainActivity : FragmentActivity() {

    /**
     * Lock state lives in a ViewModel, not in a field here: an Activity field is rebuilt on
     * every rotation, which re-prompted for a fingerprint the user had just given.
     */
    private val lock: AppLockViewModel by viewModels()

    /**
     * A share link that arrived from outside the app, held until the ledger is actually on screen.
     *
     * It cannot be handed straight to the ViewModel: that would show an import dialog over the lock
     * screen, so tapping a link would reveal who you owe money to without a fingerprint. The
     * delivery happens inside the unlocked branch of [setContent] below, which is what makes the
     * lock apply to imports as well.
     */
    private var pendingShareLink by mutableStateOf<String?>(null)

    /** Whose history a tapped notification opens, held back by the app lock in the same way. */
    private var pendingPerson by mutableStateOf<Long?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        // The system splash window covers startup on its own; no artificial delay on top.
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        // Bar styling is applied from the chosen theme once it is known, in the effect below.
        // A bare enableEdgeToEdge() here would take SystemBarStyle.auto, which reads the phone's
        // dark mode rather than the app's theme: a light theme on a phone set to dark drew white
        // icons on a white page, and a dark one on a phone set to light drew dark icons on near black.
        enableEdgeToEdge()

        // Only on a fresh start. A rotation, a theme or a locale change recreates the activity
        // with the same intent, and reading it again reopened an import the user had already
        // finished or dismissed, and dropped the person they were choosing mid-flow. Reopening
        // from Recents replays the launch intent too.
        val fromHistory = (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        pendingShareLink = when {
            // A link still waiting, typically for the fingerprint, survives the recreation.
            savedInstanceState != null -> savedInstanceState.getString(PENDING_LINK_KEY)
            fromHistory -> null
            else -> shareLinkFrom(intent)
        }
        pendingPerson = when {
            savedInstanceState != null -> savedInstanceState.getLong(PERSON, 0).takeIf { it > 0 }
            fromHistory -> null
            else -> personFrom(intent)
        }

        // Start secure and relax later. The lock setting is read from disk, so for the first
        // frames we do not yet know whether this ledger is meant to be private; assuming it is
        // not would put it in the recents thumbnail of everyone who turned the lock on.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        setContent {
            val context = this
            // null until DataStore answers. Starting from a default drew one theme for a moment
            // and then switched to the chosen one, a flash on every launch.
            val themeName by ThemeStore.getTheme(context).collectAsState(initial = null)
            val currentTheme = getThemeByName(themeName ?: "Diya")
            // null while DataStore is still answering. Neither enabled nor disabled yet.
            val lockEnabled by SecurityStore.isAppLockEnabled(context).collectAsState(initial = null)
            val known = lockEnabled != null
            val showLock = lockEnabled == true && lock.locked

            // Hold the splash rather than show a ledger that may be meant to be behind a lock.
            splash.setKeepOnScreenCondition { !known || themeName == null }

            LaunchedEffect(lockEnabled) {
                // Both ways: turning the lock on mid-session has to hide the ledger from screenshots
                // and the recents preview straight away, not from the next launch.
                when (lockEnabled) {
                    // With the lock off, the ledger is open. Marking it unlocked here is what stops
                    // switching the lock on in Settings from locking you out on the spot, mid-task,
                    // with a fingerprint prompt over the screen you just used. It takes effect the
                    // next time the app has been away long enough, like any other re-lock.
                    false -> {
                        lock.onUnlocked()
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    }
                    true -> window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    null -> Unit
                }
            }

            // Re-applied on every theme change, not once at startup. The theme is not known in
            // onCreate, since it arrives from DataStore, and switching theme in Settings used to
            // repaint the whole app while leaving the system bars as they were at process start.
            LaunchedEffect(currentTheme) {
                val bars = if (currentTheme.isDark) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }

            // Read again on every return, so someone back from setting one in the phone's settings is asked at once.
            var screenLock by remember { mutableStateOf(hasScreenLock(context)) }
            LifecycleResumeEffect(Unit) {
                screenLock = hasScreenLock(context)
                onPauseOrDispose {}
            }

            // Ask as soon as we are locked, so the prompt appears without the user tapping. Not while the phone has
            // no screen lock: the prompt would fail at once, and the locked screen says what to do instead.
            LaunchedEffect(showLock, screenLock) {
                if (showLock && screenLock) promptToUnlock(this@MainActivity) { lock.onUnlocked() }
            }

            MeraPaisaTheme(theme = currentTheme) {
                CompositionLocalProvider(LocalAppTheme provides currentTheme) {
                    when {
                        !known || themeName == null -> Unit
                        showLock -> LockedScreen(
                            onUnlock = { promptToUnlock(this@MainActivity) { lock.onUnlocked() } },
                            noScreenLock = !screenLock,
                            onSetScreenLock = { openScreenLockSettings(context) }
                        )
                        else -> {
                            val viewModel: MainViewModel = viewModel()
                            val connecting: ConnectViewModel = viewModel()

                            // Reached only once unlocked, so an incoming link waits for the
                            // fingerprint like everything else. Cleared once handed over.
                            LaunchedEffect(pendingShareLink) {
                                pendingShareLink?.let { link ->
                                    pendingShareLink = null
                                    if (!connecting.opens(link)) viewModel.onShareLinkReceived(link)
                                }
                            }

                            LaunchedEffect(pendingPerson) {
                                pendingPerson?.let { person ->
                                    pendingPerson = null
                                    viewModel.openFromNotification(person)
                                }
                            }

                            MainScreen(viewModel = viewModel, connecting = connecting)
                        }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingShareLink?.let { outState.putString(PENDING_LINK_KEY, it) }
        pendingPerson?.let { outState.putLong(PERSON, it) }
    }

    /**
     * The activity is `singleTask`, so a link tapped while the app is already open arrives here
     * rather than starting a second copy. Without this the link would be silently ignored.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Only a link replaces the one waiting. The widget or the launcher icon arrives here too,
        // and clearing it then dropped a link held for the fingerprint without a word.
        shareLinkFrom(intent)?.let { pendingShareLink = it }
        personFrom(intent)?.let { pendingPerson = it }
    }

    /** Any app can send this, and all it does is open a history, once the ledger is open. */
    private fun personFrom(intent: Intent?): Long? = intent?.getLongExtra(PERSON, 0)?.takeIf { it > 0 }

    /**
     * The link text, or null if this intent is not one. The whole URI is passed on, fragment
     * included: the payload lives in the fragment, so dropping it would leave an empty link.
     */
    private fun shareLinkFrom(intent: Intent?): String? =
        if (intent?.action == Intent.ACTION_VIEW) intent.data?.toString()?.let { com.kg.merapaisa.data.heldLink(it) } else null

    override fun onStop() {
        super.onStop()
        lock.onStopped()
    }

    override fun onStart() {
        super.onStart()
        lock.onStarted()
        // What people you are connected with did meanwhile. With nobody connected this asks nobody.
        SyncGraph.get(this).onStart()
    }

    companion object {
        private const val PENDING_LINK_KEY = "pending_share_link"
        private const val PERSON = "person"

        /** The app as a notification opens it, at [personId]'s history or where it was. */
        fun opening(context: Context, personId: Long?): Intent =
            Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN).apply { if (personId != null) putExtra(PERSON, personId) }
    }
}
