package com.kg.merapaisa.ui

import android.Manifest
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.kg.merapaisa.data.canOfferPayQr
import com.kg.merapaisa.data.canShowPayQr
import com.kg.merapaisa.data.normaliseCurrency
import com.kg.merapaisa.data.upiPayLink
import com.kg.merapaisa.sync.SyncGraph
import com.kg.merapaisa.sync.rules.tied
import com.kg.merapaisa.ui.connect.ConnectedPeopleScreen
import com.kg.merapaisa.ui.connect.ConnectedWords
import com.kg.merapaisa.ui.connect.NamingScreen
import com.kg.merapaisa.ui.connect.NotifySheet
import com.kg.merapaisa.ui.connect.whyNotCurrency
import com.kg.merapaisa.ui.connect.whyNotCurrencyWhileConnecting
import com.kg.merapaisa.ui.dialogs.OwnUpiSheet
import com.kg.merapaisa.ui.dialogs.WhatLeavesScreen
import com.kg.merapaisa.ui.dialogs.ownUpiPrompt
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalConfiguration
import com.kg.merapaisa.ui.pay.PayQrSheet
import kotlinx.coroutines.delay
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kg.merapaisa.LocalAppTheme
import com.kg.merapaisa.ui.format.amountString
import com.kg.merapaisa.data.parseAmountToMinor
import com.kg.merapaisa.ui.dialogs.AddPersonDialog
import com.kg.merapaisa.ui.dialogs.EditPersonDialog
import com.kg.merapaisa.ui.dialogs.MoveDebtDialog
import com.kg.merapaisa.ui.dialogs.ReminderDialog
import com.kg.merapaisa.CurrencyStore
import com.kg.merapaisa.ui.dialogs.CreateGroupDialog
import com.kg.merapaisa.ui.dialogs.SettingsScreen
import com.kg.merapaisa.ui.groups.AddExpenseDialog
import com.kg.merapaisa.ui.groups.GroupDetailScreen
import com.kg.merapaisa.ui.groups.EditGroupSheet
import com.kg.merapaisa.ui.groups.SettleUpSheet
import com.kg.merapaisa.ui.groups.GroupsEmptyState
import com.kg.merapaisa.ui.groups.GroupsList
import com.kg.merapaisa.ui.groups.MoveToLedgerSheet
import com.kg.merapaisa.ui.dialogs.EntryHistoryScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.kg.merapaisa.data.isShareLink
import com.kg.merapaisa.ui.connect.ConnectSheet
import com.kg.merapaisa.ui.connect.ConnectStep
import com.kg.merapaisa.ui.connect.RefusedSheet
import com.kg.merapaisa.ui.connect.ConnectViewModel
import com.kg.merapaisa.ui.connect.ConnectWords
import com.kg.merapaisa.ui.connect.OpenLinkScreen
import com.kg.merapaisa.ui.connect.OpeningState
import com.kg.merapaisa.ui.connect.lookEveryMs
import com.kg.merapaisa.ui.share.ImportLedgerDialog
import com.kg.merapaisa.ui.share.ShareLedgerSheet
import com.kg.merapaisa.ui.backup.BackupDialog
import com.kg.merapaisa.ui.update.UpdateScreen
import com.kg.merapaisa.BuildConfig
import com.kg.merapaisa.update.UpdateInstaller
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Intent
import com.kg.merapaisa.data.backupFileName
import com.kg.merapaisa.backup.BackupWriter
import kotlinx.coroutines.launch
import com.kg.merapaisa.SecurityStore
import com.kg.merapaisa.TotalViewStore
import com.kg.merapaisa.ThemeStore
import com.kg.merapaisa.data.netTotalsByCurrency
import com.kg.merapaisa.data.sidesByCurrency
import androidx.compose.material.icons.filled.Share
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.outlined.Settings
import com.kg.merapaisa.ui.theme.MeraPaisaType
import com.kg.merapaisa.ui.theme.Motion
import com.kg.merapaisa.ui.theme.Spacing
import com.kg.merapaisa.ui.RowDivider
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.PaddingValues
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewModelScope
import com.kg.merapaisa.widget.WidgetLedgerNotifier
import com.kg.merapaisa.BackupStore
import com.kg.merapaisa.ui.walkthrough.WalkthroughScreen
import com.kg.merapaisa.ui.walkthrough.WalkthroughSetUp
import com.kg.merapaisa.ui.walkthrough.WalkthroughThemes
import com.kg.merapaisa.ui.whatsnew.WhatsNewSheet

@Composable
fun MainScreen(viewModel: MainViewModel, connecting: ConnectViewModel) {
    val context = LocalContext.current
    // The activity's own lock: the same instance MainActivity holds.
    val lock: AppLockViewModel = viewModel()
    val myUpiId by viewModel.myUpiId.collectAsState()
    var showOwnUpi by rememberSaveable { mutableStateOf(false) }
    var showConnectedPeople by rememberSaveable { mutableStateOf(false) }
    var showWhatLeaves by rememberSaveable { mutableStateOf(false) }
    // Show QR asked for before there was a UPI ID (v3.7.1): whose QR to show once it is saved.
    var qrAfterOwnUpiFor by rememberSaveable { mutableStateOf<Long?>(null) }
    // A change to your own UPI ID waiting on a confirm, on a phone with no screen lock to ask with.
    var ownUpiUnlockedChange by remember { mutableStateOf<Pair<String?, String?>?>(null) }
    val theme = LocalAppTheme.current
    val scope = rememberCoroutineScope()
    val persons by viewModel.persons.collectAsState()
    val groups by viewModel.groups.collectAsState()
    val archivedGroups by viewModel.archivedGroups.collectAsState()
    // The Archived section starts closed, and stays as it was across a turn of the phone.
    var showArchivedGroups by rememberSaveable { mutableStateOf(false) }
    val ui by viewModel.uiState.collectAsState()
    val ledgerReady by viewModel.ledgerReady.collectAsState()
    val connected by connecting.connected.collectAsState()
    val sharedPhone by connecting.phone.collectAsState()
    val connectSheet by connecting.sheet.collectAsState()
    val openingLink by connecting.opening.collectAsState()
    val attention by connecting.attention.collectAsState()
    val refused by connecting.refused.collectAsState()
    val connections by connecting.connections.collectAsState()
    val naming by connecting.naming.collectAsState()
    val connectingWith by connecting.connectingWith.collectAsState()
    // Landscape on a phone. The keypad alone is taller than the screen there, so while someone is
    // picked it gets the whole screen and scrolls; it used to be cut off with its keys unreachable.
    // Large type as well: at 1.5x the keypad's Settle up fell below the bottom of the screen.
    val shortScreen = LocalConfiguration.current.screenHeightDp < SHORT_SCREEN_DP ||
        LocalConfiguration.current.fontScale >= 1.3f
    // Asked before Settle up writes anything: it records a closing entry, which stays in the
    // history even if they owe again later.
    var confirmSettle by remember { mutableStateOf<com.kg.merapaisa.data.PersonWithBalance?>(null) }

    // The split flow is part of this tree rather than a Dialog, so back has to be handled
    // here. Otherwise it would fall through and close the app mid-split.
    BackHandler(enabled = ui.split != null) {
        val split = ui.split
        if (split != null && split.step > 0) {
            viewModel.updateSplit { it.copy(step = it.step - 1) }
        } else {
            viewModel.cancelSplit()
        }
    }
    BackHandler(enabled = ui.split == null && ui.selectedId != null) { viewModel.clearSelection() }

    // The balance decides the tab: Even is everyone at exactly zero, Active everyone else.
    val activePersons = persons.filter { !it.isEven }
    val evenPersons = persons.filter { it.isEven }
    val list = if (ui.tab == Tab.Active) activePersons else evenPersons
    val peopleListState = rememberLazyListState()
    // The keypad takes the bottom of the screen when someone is picked, and the list shrinks to
    // make room. A row low in the list then sat half under the keypad, the name cut off at the
    // very moment you are typing an amount for it. Once the keypad is in, bring the row into view.
    // Keyed on whether the row exists yet too: someone just added is picked before the list has
    // them, and the first run found nothing to scroll to.
    val selectedIndex = list.indexOfFirst { it.id == ui.selectedId }
    // And again when the note field opens or closes, which moves the keypad's top edge.
    LaunchedEffect(ui.selectedId, selectedIndex >= 0, ui.showNote) {
        val index = selectedIndex
        if (ui.selectedId == null || index < 0) return@LaunchedEffect
        delay(Motion.quick.toLong() + 50)
        val info = peopleListState.layoutInfo
        val row = info.visibleItemsInfo.firstOrNull { it.index == index }
        if (row == null) {
            peopleListState.animateScrollToItem(index)
        } else {
            val hidden = row.offset + row.size - (info.viewportEndOffset - info.afterContentPadding)
            if (hidden > 0) peopleListState.animateScrollBy(hidden.toFloat())
        }
    }
    val selectedPerson = persons.find { it.id == ui.selectedId }
    // Records an entry from the keypad, which then closes as it always has, and moves to the tab
    // the person is about to be on: an amount for someone on Even takes you to Active with them, and
    // a payment that squares someone takes you to Even. Left where it was, the row vanished from
    // under you and the tab you were on could be empty.
    fun recordAndFollow(person: com.kg.merapaisa.data.PersonWithBalance, amountMinor: Long) {
        viewModel.recordAmount(person.id, amountMinor, ui.note)
        viewModel.clearSelection()
        viewModel.followToTab(if (person.isEvenAfter(amountMinor)) Tab.Even else Tab.Active)
    }

    // The tab follows the person whose keypad is open. An amount recorded for someone on Even takes
    // them to Active, and a payment that squares someone takes them to Even; without this their row
    // left the list from under the keypad, and the keypad went on naming someone you could no
    // longer see.
    val selectedPersonTab = selectedPerson?.let { if (it.isEven) Tab.Even else Tab.Active }
    LaunchedEffect(selectedPersonTab) {
        if (selectedPersonTab != null && ui.split == null && ui.tab != Tab.Groups && ui.tab != selectedPersonTab) {
            viewModel.followToTab(selectedPersonTab)
        }
    }
    val editingPerson = persons.find { it.id == ui.editingPersonId }
    val historyPerson = persons.find { it.id == ui.historyPersonId }
    val pendingDelete = persons.find { it.id == ui.pendingDeleteId }
    val pendingGroupDelete = (groups + archivedGroups).find { it.group.id == ui.pendingGroupDeleteId }
    val pendingReminder = persons.find { it.id == ui.pendingReminderId }

    // The folder weekly backups go to: chosen from Backup and restore, or the walkthrough's last page.
    val pickFolderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            // Without taking the permission persistably, the weekly job loses access to the folder
            // the moment this process dies, which is exactly when it needs it.
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        viewModel.setBackupFolder(uri?.toString())
    }

    // Using a theme: from Settings' Theme sheet, or a first run's first page. Saved where the app reads
    // it, so everything changes at once, and the widget told, since it wears the theme too and
    // otherwise kept the old one until the ledger next changed.
    val applyTheme: (String) -> Unit = { selectedTheme ->
        scope.launch {
            ThemeStore.setTheme(context, selectedTheme)
            WidgetLedgerNotifier(context.applicationContext).onLedgerChanged()
        }
    }

    // Turning the app lock on or off, asked first. Settings and the walkthrough's last page share it.
    val changeLock: (Boolean) -> Unit = { enabled ->
        changeAppLock(
            enabled,
            ask = { title, subtitle, onConfirmed ->
                lock.onAskStarted()
                // Shown over the activity, which BiometricPrompt needs as a FragmentActivity.
                askForCredential(
                    context as FragmentActivity, title, subtitle,
                    onConfirmed = onConfirmed,
                    onEnded = lock::onAskEnded
                )
            },
            // In the lock's own scope, which outlives this screen: the prompt's answer
            // can arrive after the activity was recreated under it (turned sideways
            // mid-prompt), when this screen's scope is already gone and the change
            // would quietly not be written.
            store = { on ->
                val appContext = context.applicationContext
                lock.viewModelScope.launch {
                    SecurityStore.setAppLockEnabled(appContext, on)
                    // The widget reads the lock too. Without this it kept showing names
                    // and amounts on the home screen after the lock went on, until the
                    // next entry.
                    WidgetLedgerNotifier(appContext).onLedgerChanged()
                    // And what is in the notification shade names people and amounts.
                    if (on) SyncGraph.get(appContext).notifications.clear()
                }
            }
        )
    }

    // In front and unlocked, so whatever was only counted can be read here.
    val notifications = remember { SyncGraph.get(context).notifications }
    var notificationsOff by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        notifications.inFront = true
        notificationsOff = !notifications.areAllowed
        onPauseOrDispose { notifications.inFront = false }
    }
    val askToNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notificationsOff = !it }

    // True while a full screen is laid over the ledger. The ledger stays composed underneath, so
    // its scroll position survives, but TalkBack must not read or reach it: it was still offering
    // the tabs and Settings from behind a person's history.
    val covered = historyPerson != null || ui.showSettingsDialog || ui.openGroupId != null ||
        ui.split != null || ui.backup != null || ui.import != null || ui.update != null ||
        ui.walkthrough != null || openingLink != null

    Box(modifier = Modifier.fillMaxSize()) {
    // A link opens over whatever screen it found.
    val underLink = ui.import != null || openingLink != null

    Box(modifier = Modifier.fillMaxSize().background(theme.background)) {
        Column(
            modifier = Modifier.fillMaxSize()
                .then(if (covered) Modifier.clearAndSetSemantics { } else Modifier)
        ) {
            // The tabs, with Settings at the end of them. It had a row of its own below the tabs, holding
            // nothing but the gear, which left an empty band across the top of every tab.
            // Exporting a CSV used to sit beside it as an unlabelled share icon; that is a filing
            // job, not something you reach for while looking at a balance, so it lives in Settings.
            Row(
                modifier = Modifier.windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LedgerTabs(
                    selected = ui.tab,
                    onSelect = viewModel::selectTab,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = { viewModel.showSettingsDialog(true) },
                    modifier = Modifier.padding(end = Spacing.xs)
                ) {
                    Icon(
                        Icons.Outlined.Settings,
                        contentDescription = "Settings",
                        tint = theme.textSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.height(Spacing.lg))

            val keypadTakesScreen = shortScreen && ui.selectedId != null && ui.tab != Tab.Groups
            // Hidden while the keypad is up: the amount being typed is for one person, and with two
            // currencies the header left the list less than a row high, the chosen row cut in half.
            if (ui.tab == Tab.Active && ledgerReady && ui.selectedId == null) {
                val bothSides by TotalViewStore.showsBothSides(context).collectAsState(initial = false)
                NetPosition(
                    totals = netTotalsByCurrency(list),
                    sides = sidesByCurrency(list),
                    bothSides = bothSides,
                    onToggle = { scope.launch { TotalViewStore.setShowsBothSides(context, !bothSides) } },
                    modifier = Modifier.windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
                    )
                )
            }

            Spacer(modifier = Modifier.height(Spacing.md))

            // Groups get their own list; Active and Even share the people list. Nothing at all
            // until the ledger has been read, rather than an empty state that is not true.
            if (!ledgerReady || keypadTakesScreen) {
                if (!keypadTakesScreen) Spacer(Modifier.weight(1f))
            } else if (ui.tab == Tab.Groups) {
                if (groups.isEmpty() && archivedGroups.isEmpty()) {
                    GroupsEmptyState(
                        modifier = Modifier
                            .weight(1f)
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                        onCreateGroup = { viewModel.showCreateGroupDialog(true) }
                    )
                } else {
                    GroupsList(
                        groups = groups,
                        archived = archivedGroups,
                        showArchived = showArchivedGroups,
                        onToggleArchived = { showArchivedGroups = !showArchivedGroups },
                        onOpen = { viewModel.openGroup(it) },
                        onDelete = { viewModel.confirmDeleteGroup(it) },
                        onArchive = { id, archive -> viewModel.setGroupArchived(id, archive) },
                        onCreateGroup = { viewModel.showCreateGroupDialog(true) },
                        modifier = Modifier
                            .weight(1f)
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    )
                }
            } else if (list.isEmpty()) {
                EmptyState(
                    tab = ui.tab,
                    modifier = Modifier
                        .weight(1f)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                    everyoneEven = persons.isNotEmpty(),
                    onAddPerson = { viewModel.showAddDialog(true) }
                )
            } else LazyColumn(
                state = peopleListState,
                modifier = Modifier
                    .weight(1f)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                // No room kept for the corner buttons while the keypad is up: they are hidden then.
                contentPadding = PaddingValues(bottom = if (ui.selectedId == null) ListClearance else 0.dp)
            ) {
                itemsIndexed(list, key = { _, it -> it.id }) { index, person ->
                    if (index > 0) RowDivider()
                    PersonRow(
                        person = person,
                        isSelected = ui.selectedId == person.id,
                        onClick = { viewModel.togglePerson(person.id) },
                        onDelete = { viewModel.confirmDelete(person.id) },
                        onSendReminder = { viewModel.composeReminder(person.id) },
                        onEditClick = { viewModel.editPerson(person.id) },
                        onHistoryClick = { viewModel.showHistory(person.id) },
                        onSettleUp = { confirmSettle = person },
                        onShareSummary = {
                            viewModel.personSummary(person) { text ->
                                shareText(context, text, "Share summary via")
                            }
                        },
                        onShareLedger = { viewModel.openShareSheet(person.id) },
                        onMoveDebt = { viewModel.openMoveDebt(person.id) },
                        // For anyone who owes you rupees (v3.7.1). With no UPI ID yet it asks for
                        // one first, then shows the QR.
                        onShowQr = if (canOfferPayQr(person.currency, person.balanceMinor)) {
                            {
                                if (canShowPayQr(person.currency, person.balanceMinor, myUpiId)) {
                                    viewModel.openPayQr(person.id)
                                } else {
                                    qrAfterOwnUpiFor = person.id
                                    showOwnUpi = true
                                }
                            }
                        } else null,
                        qrOnlyInRupees = myUpiId != null && person.balanceMinor > 0 &&
                            normaliseCurrency(person.currency) != "INR",
                        onConnect = { connecting.openFor(person.id) },
                        isConnected = person.id in connected,
                        attention = attention[person.id]
                    )
                }
            }

            // Numpad
            if (selectedPerson != null && ui.split == null && ui.tab != Tab.Groups) {
                NumPad(
                    person = selectedPerson,
                    input = ui.input,
                    onSettleUp = { confirmSettle = selectedPerson },
                    note = ui.note,
                    onNoteChange = viewModel::setNote,
                    showNote = ui.showNote,
                    onToggleNote = viewModel::toggleNoteField,
                    onKey = viewModel::onKeyPress,
                    modifier = if (keypadTakesScreen) {
                        Modifier.weight(1f).verticalScroll(rememberScrollState())
                    } else Modifier,
                    onAdd = {
                        val amount = parseAmountToMinor(ui.input) ?: return@NumPad
                        recordAndFollow(selectedPerson, amount)
                    },
                    onSubtract = {
                        val amount = parseAmountToMinor(ui.input) ?: return@NumPad
                        recordAndFollow(selectedPerson, -amount)
                    }
                )
            }
        }
        // Add a person (a new group on the Groups tab), and Split beside it on the people tabs.
        //
        // Named buttons, each with its words on it. They were icon squares at the bottom right
        // for a while; the words came back because an icon alone left you guessing which did what.
        AnimatedVisibility(
            visible = ui.selectedId == null,
            enter = fadeIn(tween(Motion.quick)),
            exit = fadeOut(tween(Motion.quick)),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Row(
                modifier = Modifier.height(IntrinsicSize.Min)
                    .fillMaxWidth()
                    // Hidden from TalkBack with the ledger they belong to. They sit outside it in
                    // the layout, so "New group" was still offered from behind a group's screen.
                    .then(if (covered) Modifier.clearAndSetSemantics { } else Modifier)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PrimaryAction(if (ui.tab == Tab.Groups) "New group" else "Add a person", enabled = true) {
                    if (ui.tab == Tab.Groups) viewModel.showCreateGroupDialog(true)
                    else viewModel.showAddDialog(true)
                }

                if (ui.tab != Tab.Groups) {
                    // Filled with the background so a row scrolled beneath it does not show
                    // through the outline.
                    SecondaryAction("Split an expense", enabled = true, fill = theme.background) {
                        viewModel.startSplit()
                    }
                }
            }
        }

        if (ui.showCreateGroupDialog) {
            val lastCurrency by CurrencyStore.getLastCurrency(context).collectAsState(initial = "INR")
            CreateGroupDialog(
                people = persons,
                defaultCurrency = lastCurrency,
                onDismiss = { viewModel.showCreateGroupDialog(false) },
                onCreate = viewModel::createGroup,
                onCreatePerson = viewModel::addPerson
            )
        }
        if (ui.showAddDialog) {
            AddPersonDialog(
                existingNames = persons.map { it.name },
                existingColours = persons.map { it.person.pfpColor },
                onDismiss = { viewModel.showAddDialog(false) },
                onAdd = { name, pfpType, pfpValue, pfpColor, currency ->
                    viewModel.addPerson(name, pfpType, pfpValue, pfpColor, currency) { newId ->
                        viewModel.showAddDialog(false)
                        // Someone new owes nothing yet, so they start on Even, picked with the
                        // keypad open. Their first amount takes them, and the tab, to Active.
                        viewModel.selectTab(Tab.Even)
                        viewModel.togglePerson(newId)
                    }
                }
            )
        }
        if (editingPerson != null) {
            val converting by viewModel.converting.collectAsState()
            val conversionError by viewModel.conversionError.collectAsState()
            EditPersonDialog(
                person = editingPerson.person,
                otherNames = persons.filter { it.id != editingPerson.id }.map { it.name },
                converting = converting,
                conversionError = conversionError,
                onDismiss = {
                    viewModel.dismissConversionError()
                    viewModel.editPerson(null)
                },
                onSave = { name, pfpType, pfpValue, pfpColor, currency, shouldConvert ->
                    viewModel.savePersonEdit(
                        snapshot = editingPerson,
                        name = name,
                        pfpType = pfpType,
                        pfpValue = pfpValue,
                        pfpColor = pfpColor,
                        currency = currency,
                        convertBalance = shouldConvert
                    ) { viewModel.editPerson(null) }
                },
                currencyFixed = sharedPhone?.tied(editingPerson.id)?.let { whyNotCurrency(it, editingPerson.name, normaliseCurrency(editingPerson.currency)) }
                    ?: connectingWith[editingPerson.id]?.takeIf { it > System.currentTimeMillis() }
                        ?.let { whyNotCurrencyWhileConnecting(editingPerson.name, normaliseCurrency(editingPerson.currency)) }
            )
        }
        if (historyPerson != null) {
            Underneath(underLink) {
                EntryHistoryScreen(
                    person = historyPerson,
                    viewModel = viewModel,
                    connecting = connecting,
                    onBack = { viewModel.showHistory(null) }
                )
            }
        }
        if (ui.showSettingsDialog) {
            val appLockEnabled by SecurityStore.isAppLockEnabled(context).collectAsState(initial = false)
            // Settings stays open under Backup, Update and Import, which are opened from it, and
            // TalkBack could still reach its controls from behind them, as it once could the ledger.
            val settingsCovered = ui.backup != null || ui.update != null || ui.walkthrough != null || underLink ||
                showConnectedPeople || showWhatLeaves
            Underneath(settingsCovered) {
            SettingsScreen(
                people = activePersons,
                appLockEnabled = appLockEnabled,
                appLockAvailable = remember { canAuthenticate(context) },
                onImportLink = viewModel::openPasteImport,
                canExport = persons.isNotEmpty(),
                onExportCsv = {
                    viewModel.exportLedgerCsv { csv ->
                        scope.launch { shareCsv(context, writeExportToCache(context, csv)) }
                    }
                },
                onBackupRestore = viewModel::openBackupScreen,
                onCheckUpdates = viewModel::checkForUpdatesNow,
                appVersion = BuildConfig.VERSION_NAME,
                onAppLockChange = changeLock,
                myUpiId = myUpiId,
                onMyUpiId = { showOwnUpi = true },
                onHowItWorks = { viewModel.openWalkthrough(WalkthroughOrigin.Settings) },
                onConnectLink = connecting::paste,
                connected = connections.takeIf { !it.isEmpty }?.let { ConnectedWords.summary(it) },
                onConnectedPeople = { showConnectedPeople = true },
                onWhatLeaves = { showWhatLeaves = true },
                onDismiss = { viewModel.showSettingsDialog(false) },
                // Settings stays open, now in the theme just chosen, so you see it at once on a
                // screen you know and can try another without finding your way back.
                onApply = applyTheme
            )
            }
            if (showWhatLeaves) Underneath(underLink) { WhatLeavesScreen(onClose = { showWhatLeaves = false }) }
            // Under the two histories, when those are gone through from here.
            if (showConnectedPeople) naming?.let {
                NamingScreen(
                    state = it,
                    persons = persons.filter { person -> person.id !in connected },
                    onPerson = connecting::nameAs,
                    onNewName = connecting::nameAsNew,
                    onConnect = connecting::connectNamed,
                    onRemove = connecting::removeNameless,
                    onClose = connecting::closeNaming
                )
            } ?: ConnectedPeopleScreen(
                state = connections,
                onPerson = { connecting.openFor(it) },
                onNameless = connecting::openNaming,
                onClose = { showConnectedPeople = false }
            )
        }
    }
    // The walkthrough: a first run, once unlocked, or again from Settings or What's new. A share
    // link that brought someone here is read first, and the walkthrough follows it.
    val walkthrough = ui.walkthrough
    if (walkthrough != null && ui.import == null && openingLink == null && connectSheet == null) {
        val lockOn by SecurityStore.isAppLockEnabled(context).collectAsState(initial = false)
        val folder by BackupStore.folderUri(context).collectAsState(initial = null)
        WalkthroughScreen(
            finishLabel = when (walkthrough) {
                WalkthroughOrigin.FirstRun -> "Start"
                WalkthroughOrigin.Settings -> "Back to Settings"
                WalkthroughOrigin.WhatsNew -> "Back to your ledger"
            },
            onFinish = viewModel::closeWalkthrough,
            chooseTheme = if (walkthrough.offersThemes) {
                { WalkthroughThemes(inUse = theme, onChoose = applyTheme) }
            } else null,
            setUp = {
                WalkthroughSetUp(
                    appLockEnabled = lockOn,
                    appLockAvailable = remember { canAuthenticate(context) },
                    onAppLockChange = changeLock,
                    myUpiId = myUpiId,
                    onMyUpiId = { showOwnUpi = true },
                    backupFolder = folder?.let(::backupFolderLabel),
                    onPickFolder = { pickFolderLauncher.launch(null) }
                )
            }
        )
    }
    // What changed, the first time an update is opened. After a link being read, never over it.
    ui.whatsNew?.takeIf { ui.import == null && ui.walkthrough == null && openingLink == null && connectSheet == null }?.let { news ->
        WhatsNewSheet(
            whatsNew = news,
            onClose = { viewModel.closeWhatsNew(showWalkthrough = false) },
            onShowWalkthrough = { viewModel.closeWhatsNew(showWalkthrough = true) }
        )
    }
    ui.payQrPersonId?.let { id ->
        val payer = persons.find { it.id == id }
        val upi = myUpiId
        if (payer == null || upi == null || !canShowPayQr(payer.currency, payer.balanceMinor, upi)) {
            LaunchedEffect(id) { if (payer != null) viewModel.closePayQr(payer, paid = false) }
        } else {
            val yourName by produceState<String?>(null) { value = viewModel.myNameForUpi() }
            PayQrSheet(
                personName = payer.name,
                amountMinor = payer.balanceMinor,
                link = upiPayLink(upi, yourName, payer.balanceMinor),
                myUpiId = upi,
                onNotYet = { viewModel.closePayQr(payer, paid = false) },
                onPaid = { viewModel.closePayQr(payer, paid = true) }
            )
        }
    }
    // The UPI ID is saved through DataStore, so the QR opens once the saved ID has come back, not
    // at the moment of saving, when the sheet would still see none and close itself.
    val pendingQr = qrAfterOwnUpiFor
    if (pendingQr != null && !showOwnUpi && ownUpiUnlockedChange == null) {
        LaunchedEffect(pendingQr, myUpiId) {
            val payer = persons.find { it.id == pendingQr }
            if (payer != null && canShowPayQr(payer.currency, payer.balanceMinor, myUpiId)) {
                viewModel.openPayQr(pendingQr)
                qrAfterOwnUpiFor = null
            }
        }
    }
    if (showOwnUpi) {
        val yourName by produceState<String?>(null) { value = viewModel.myNameForUpi() }
        OwnUpiSheet(
            current = myUpiId,
            yourName = yourName,
            onDismiss = {
                showOwnUpi = false
                qrAfterOwnUpiFor = null
            },
            onSave = { wanted ->
                val current = myUpiId
                if (canAuthenticate(context)) {
                    // Always asked, app lock or not (Parth, 14 Nov 2026): someone who set this
                    // before you would collect the money your reminders and your QR ask for.
                    val (title, subtitle) = ownUpiPrompt(current, wanted)
                    lock.onAskStarted()
                    askForCredential(
                        context as FragmentActivity, title, subtitle,
                        onConfirmed = {
                            viewModel.setMyUpiId(wanted)
                            showOwnUpi = false
                        },
                        onEnded = lock::onAskEnded
                    )
                } else {
                    ownUpiUnlockedChange = current to wanted
                }
            }
        )
    }
    ownUpiUnlockedChange?.let { (current, wanted) ->
        // Nothing to ask with: say what changes, and that a screen lock would guard it.
        DecisionDialog(
            title = if (wanted == null) "Remove your UPI ID?" else if (current == null) "Set your UPI ID?" else "Change your UPI ID?",
            body = when {
                wanted == null -> "Reminders will go without your QR, and Show QR goes away."
                current == null -> "Friends who scan your QR will pay $wanted."
                else -> "From $current to $wanted. Friends who scan your QR will pay the new one."
            },
            warning = "This phone has no screen lock, so anyone holding it could change this. " +
                "With one, Mera Paisa asks for it first.",
            confirmLabel = if (wanted == null) "Remove it" else "Save it",
            dismissLabel = "Keep it as it was",
            onConfirm = {
                viewModel.setMyUpiId(wanted)
                ownUpiUnlockedChange = null
                showOwnUpi = false
            },
            // Back to the sheet, still open: whose QR waits on the ID stays, as it does when the
            // fingerprint is cancelled, so a second Save still opens it. Closing the sheet clears it.
            onDismiss = { ownUpiUnlockedChange = null }
        )
    }
    val openGroupId = ui.openGroupId
    if (openGroupId != null) {
        val detail by viewModel.openGroup.collectAsState()
        val selfId by viewModel.selfId.collectAsState()
        // An archived group opens and edits like any other.
        val summary = (groups + archivedGroups).firstOrNull { it.group.id == openGroupId }
        var editingGroup by remember(openGroupId) { mutableStateOf(false) }
        var editingExpenseId by remember(openGroupId) { mutableStateOf<Long?>(null) }

        BackHandler(enabled = true) { viewModel.openGroup(null) }

        if (summary != null && detail != null) {
            val loaded = detail!!
            Underneath(underLink) {
                GroupDetailScreen(
                    group = summary.group,
                    members = loaded.members,
                    expenses = loaded.expenses,
                    balances = loaded.balances,
                    transfers = loaded.transfers,
                    simplifyDebts = loaded.simplifyDebts,
                    onBack = { viewModel.openGroup(null) },
                    onAddExpense = { viewModel.showAddExpenseDialog(true) },
                    onSettleUp = { viewModel.showSettleUp(true) },
                    onDeleteExpense = viewModel::deleteExpense,
                    onSimplifyChange = viewModel::setSimplifyDebts,
                    onEdit = { editingGroup = true },
                    onEditExpense = { editingExpenseId = it.id },
                    shares = loaded.shares,
                    onMoveToLedger = viewModel::openMoveToLedger,
                    lastMove = ui.lastMove?.takeIf { it.groupId == openGroupId },
                    onUndoMove = viewModel::undoLastMove,
                    onMoveNoticeGone = viewModel::forgetLastMove
                )
            }
            ui.moveToLedger?.takeIf { it.groupId == openGroupId }?.let { flow ->
                MoveToLedgerSheet(
                    groupName = summary.group.name,
                    groupCurrency = summary.group.currency,
                    flow = flow,
                    onRetry = viewModel::retryMoveRates,
                    onDismiss = viewModel::closeMoveToLedger,
                    onMove = { viewModel.confirmMoveToLedger(summary.group.name) }
                )
            }

            if (editingGroup) {
                EditGroupSheet(
                    group = summary.group,
                    members = loaded.members,
                    people = persons,
                    onDismiss = { editingGroup = false },
                    onSave = { name, added, removed ->
                        editingGroup = false
                        viewModel.editGroup(summary.group.id, name, added, removed)
                    },
                    onCreatePerson = viewModel::addPerson,
                    expenses = loaded.expenses,
                    shares = loaded.shares,
                    selfId = selfId
                )
            }

            if (ui.showAddExpenseDialog) {
                AddExpenseDialog(
                    members = loaded.members,
                    currency = summary.group.currency,
                    selfId = selfId,
                    onDismiss = { viewModel.showAddExpenseDialog(false) },
                    onSave = viewModel::addExpense
                )
            }
            editingExpenseId?.let { expenseId ->
                val expense = loaded.expenses.firstOrNull { it.id == expenseId && !it.isSettlement }
                if (expense == null) {
                    // Deleted or restored away while the sheet was open.
                    LaunchedEffect(expenseId) { editingExpenseId = null }
                } else {
                    AddExpenseDialog(
                        members = loaded.members,
                        currency = summary.group.currency,
                        selfId = selfId,
                        onDismiss = { editingExpenseId = null },
                        onSave = { description, amountMinor, paidBy, shares ->
                            editingExpenseId = null
                            viewModel.editExpense(expenseId, description, amountMinor, paidBy, shares)
                        },
                        editing = com.kg.merapaisa.ui.groups.ExpenseDraft(
                            description = expense.description,
                            amountMinor = expense.amountMinor,
                            paidByPersonId = expense.paidByPersonId,
                            shares = loaded.shares.filter { it.expenseId == expenseId }
                                .associate { it.personId to it.shareMinor }
                        )
                    )
                }
            }
            if (ui.showSettleUp) {
                SettleUpSheet(
                    transfers = loaded.transfers,
                    members = loaded.members,
                    balances = loaded.balances,
                    currency = summary.group.currency,
                    onRecord = { t -> viewModel.recordTransfer(t.fromPersonId, t.toPersonId, t.amountMinor) },
                    onDismiss = { viewModel.showSettleUp(false) }
                )
            }
        }
    }

    ui.split?.let { split ->
        Underneath(underLink) {
        when (split.step) {
            0 -> SplitAmountScreen(
                amount = split.amount,
                currency = split.currency,
                onCurrencyChange = { code -> viewModel.updateSplit { it.copy(currency = code) } },
                onAmountChange = { entry -> viewModel.updateSplit { it.copy(amount = entry) } },
                onCancel = viewModel::cancelSplit,
                onNext = { viewModel.updateSplit { it.copy(step = 1) } }
            )
            1 -> SplitPickerScreen(
                allPersons = persons,
                selectedIds = split.selectedIds,
                includeMe = split.includeMe,
                onToggleMe = { viewModel.updateSplit { it.copy(includeMe = !it.includeMe) } },
                onTogglePerson = { id ->
                    viewModel.updateSplit {
                        val next = if (id in it.selectedIds) it.selectedIds - id else it.selectedIds + id
                        it.copy(selectedIds = next)
                    }
                },
                onAddPerson = { viewModel.showAddDialog(true) },
                onBack = { viewModel.updateSplit { it.copy(step = 0) } },
                onCancel = viewModel::cancelSplit,
                onNext = { viewModel.updateSplit { it.copy(step = 2) } }
            )
            else -> SplitAdjustmentsScreen(
                viewModel = viewModel,
                amountMinor = parseAmountToMinor(split.amount) ?: 0L,
                sourceCurrency = split.currency,
                selectedPersons = persons.filter { it.id in split.selectedIds },
                includeMe = split.includeMe,
                note = split.note,
                onNoteChange = { entry -> viewModel.updateSplit { it.copy(note = entry) } },
                onBack = { viewModel.updateSplit { it.copy(step = 1) } },
                onCancel = viewModel::cancelSplit,
                onConfirm = { perPersonAmounts ->
                    // person id -> amount in that person's own currency, as minor units
                    viewModel.recordSplit(perPersonAmounts, split.note.ifBlank { "Split" })
                    viewModel.cancelSplit()
                    // A split started from Even moves the people in it to Active, so go with them
                    // rather than coming back to an Even tab they have just left, or an empty one.
                    val leavesEven = perPersonAmounts.any { (id, amount) ->
                        amount != 0L && persons.find { it.id == id }?.isEvenAfter(amount) == false
                    }
                    if (ui.tab == Tab.Even && leavesEven) viewModel.followToTab(Tab.Active)
                }
            )
        }
        }
    }
    }

    pendingReminder?.let { target ->
        ReminderDialog(
            person = target,
            viewModel = viewModel,
            onDismiss = { viewModel.composeReminder(null) },
            // "Your UPI ID" opens over the reminder, which stays as written underneath.
            onAddUpiId = { showOwnUpi = true }
        )
    }
    confirmSettle?.let { target ->
        val live = persons.find { it.id == target.id } ?: target
        if (live.balanceMinor == 0L) {
            // Squared some other way since the button was pressed: nothing is left to record.
            LaunchedEffect(live.id) { confirmSettle = null }
        } else {
            val figure = amountString(kotlin.math.abs(live.balanceMinor), live.currency)
            val what = if (live.balanceMinor > 0) {
                "Records ${live.name} paying you $figure, which squares you, and moves them to Even."
            } else {
                "Records you paying ${live.name} $figure, which squares you, and moves them to Even."
            }
            val typed = if (ui.selectedId == live.id && ui.input.isNotEmpty()) {
                " The amount you typed isn't added."
            } else ""
            DecisionDialog(
                title = "Settle up with ${live.name}?",
                body = what + (if (live.id in connected) " ${live.name} is told, and can dispute it." else "") + typed,
                confirmLabel = "Settle up",
                dismissLabel = "Not yet",
                onConfirm = { viewModel.settlePerson(live); confirmSettle = null },
                onDismiss = { confirmSettle = null }
            )
        }
    }

    pendingDelete?.let { target ->
        val transactionCount by viewModel.getTransactionCount(target.id).collectAsState(initial = 0)
        val groupExpenseCount by viewModel.getGroupExpenseCount(target.id).collectAsState(initial = 0)
        val groupSharedCount by viewModel.getGroupSharedCount(target.id).collectAsState(initial = 0)
        val entries = if (transactionCount == 1) "1 entry" else "$transactionCount entries"
        // Deleting a person cascades away the group expenses they fronted, which moves what every
        // other member of those groups owes. That is too large a consequence to leave out of the
        // sentence asking for confirmation.
        val groupNote = when (groupExpenseCount) {
            0 -> ""
            // Repayments count too: to the group they are money paid out, like an expense.
            1 -> " It also removes 1 group expense or repayment they paid, changing what the " +
                "other members of that group owe."
            else -> " It also removes $groupExpenseCount group expenses and repayments they paid, " +
                "changing what the other members of those groups owe."
        }
        // The other half of the same consequence: expenses they merely shared stay, and their part
        // of them passes to whoever paid, who then absorbs what can no longer be collected.
        // Silently moving what a third person is owed is exactly as large a consequence as
        // removing an expense outright.
        val sharedNote = when (groupSharedCount) {
            0 -> ""
            // "Someone else" read wrong when the one who paid was you.
            1 -> " Their share of 1 group expense passes to whoever paid for it."
            else -> " Their share of $groupSharedCount group expenses passes to whoever paid " +
                "for each."
        }
        val connectionNote = if (target.id in connected) " Your connection with them ends, and their own ledger stays as it is." else ""
        // An even balance is nothing to lose, so it is not named as a loss: "Removes their ₹0
        // balance and 0 entries" read as though something were at stake.
        //
        // The figure goes in unsigned, with the direction in words: "Removes their − ₹40 balance"
        // read as arithmetic, where "the ₹40 you owe them" says what is at stake.
        val figure = amountString(kotlin.math.abs(target.balanceMinor), target.currency)
        val owed = when {
            target.balanceMinor > 0 -> "the $figure they owe you"
            target.balanceMinor < 0 -> "the $figure you owe them"
            else -> null
        }
        val lead = when {
            owed != null && transactionCount > 0 -> "Removes $owed and their $entries."
            owed != null -> "Removes $owed."
            transactionCount > 0 -> "They're even. Removes their $entries."
            else -> "They're even and have no entries."
        }
        DecisionDialog(
            title = "Delete ${target.name}?",
            body = "$lead$groupNote$sharedNote$connectionNote This can't be undone.",
            confirmLabel = "Delete",
            dismissLabel = "Keep ${target.name}",
            destructive = true,
            onConfirm = {
                viewModel.deletePerson(target.person)
                viewModel.confirmDelete(null)
            },
            onDismiss = { viewModel.confirmDelete(null) }
        )
    }

    // Deleting a group cascades away its expenses and payments. It went straight through from the
    // long-press menu, with nothing to catch a mis-tap, which was the one destructive action in
    // the app left unasked.
    pendingGroupDelete?.let { target ->
        DecisionDialog(
            title = "Delete ${target.group.name}?",
            // Only the group: balances on Active and Even never included it.
            body = "Removes every expense and payment in it, and what its members owe each " +
                "other there. Balances on Active and Even don't change. This can't be undone.",
            confirmLabel = "Delete",
            dismissLabel = "Keep the group",
            destructive = true,
            onConfirm = {
                viewModel.deleteGroup(target.group.id)
                viewModel.confirmDeleteGroup(null)
            },
            onDismiss = { viewModel.confirmDeleteGroup(null) }
        )
    }

    // The outgoing half of the two-sided ledger. Building the message advances the share
    // watermark, so the Context work stays here and the ViewModel only hands back a String.
    ui.share?.let { share ->
        ShareLedgerSheet(
            state = share,
            onSenderNameChange = viewModel::setShareSenderName,
            onFullHistoryChange = viewModel::setShareFullHistory,
            onShare = {
                viewModel.prepareShareMessage { message ->
                    shareText(context, message, "Send the update link via")
                }
            },
            onDismiss = viewModel::closeShareSheet
        )
    }

    // The incoming half. Rendered here rather than as its own screen so it sits above whatever
    // the user was already doing, and behind the app lock like everything else.
    // System file pickers. They have to live in the composable (a ViewModel cannot launch one),
    // so each hands the chosen uri straight back and does no work of its own.
    val saveBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> viewModel.writeBackupTo(uri?.toString()) }

    val openRestoreLauncher = rememberLauncherForActivityResult(
        // Both shapes, because a restore accepts a full backup or a ledger CSV. Some file
        // providers report JSON as octet-stream, so that is accepted rather than hiding the file
        // the user is looking straight at.
        ActivityResultContracts.OpenDocument()
    ) { uri -> viewModel.readRestoreFrom(uri?.toString()) }


    // The quiet once-a-day check. Runs once per launch, and stays silent unless there is genuinely
    // a newer release. An app that interrupts you to say nothing has changed is worse than one
    // that never looks. It waits until the walkthrough or What's new has closed, so an offer to
    // update never lands on top of either.
    LaunchedEffect(ui.firstOpenDone) { if (ui.firstOpenDone) viewModel.checkForUpdatesQuietly() }

    ui.moveDebt?.let { move ->
        MoveDebtDialog(
            state = move,
            people = persons,
            onKey = viewModel::onMoveDebtKey,
            onTargetChange = viewModel::setMoveDebtTarget,
            onNoteChange = viewModel::setMoveDebtNote,
            onConfirm = { viewModel.confirmMoveDebt(connected) },
            onDismiss = viewModel::closeMoveDebt,
            onRetryRate = viewModel::retryMoveDebtRate,
            connected = connected,
            onSaysChange = viewModel::setMoveDebtSays
        )
    }

    // Backup, update links and updates open from Settings and go back to it, so their way out says
    // so. Reached any other way (a tapped link, the daily update check) they go back to the ledger.
    val backLabel = if (ui.showSettingsDialog) "Back to Settings" else "Back to your ledger"

    ui.update?.let { updateState ->
        UpdateScreen(
            state = updateState,
            onDownload = viewModel::downloadUpdate,
            onInstall = viewModel::installDownloadedUpdate,
            onGrantPermission = {
                context.startActivity(UpdateInstaller.installPermissionIntent(context))
                viewModel.closeUpdate()
            },
            onDismiss = viewModel::dismissUpdate,
            onClose = viewModel::closeUpdate,
            backLabel = backLabel
        )
    }

    ui.backup?.let { backupState ->
        BackupDialog(
            state = backupState,
            onSaveBackup = {
                saveBackupLauncher.launch(backupFileName(BackupWriter.stamp(System.currentTimeMillis())))
            },
            onRestore = {
                openRestoreLauncher.launch(arrayOf("application/json", "text/csv", "text/comma-separated-values", "text/plain", "application/octet-stream"))
            },
            onPickFolder = { pickFolderLauncher.launch(null) },
            onTurnOffAuto = viewModel::turnOffAutomaticBackups,
            onBackUpNow = viewModel::backUpNow,
            onModeChange = viewModel::setRestoreMode,
            onApply = viewModel::applyRestore,
            onDismiss = viewModel::closeBackupScreen,
            backLabel = backLabel
        )
    }

    openingLink?.let { opening ->
        OpenLinkScreen(
            state = opening,
            persons = persons,
            onText = connecting::setPasted,
            onOpenText = {
                val pasted = (opening as? OpeningState.Pasting)?.text.orEmpty()
                if (isShareLink(pasted)) {
                    connecting.closeOpening()
                    viewModel.onShareLinkReceived(pasted)
                } else connecting.openPasted()
            },
            onPerson = connecting::choosePerson,
            onNewName = connecting::chooseNew,
            onYourName = connecting::setYourNameHere,
            onConnect = connecting::connect,
            onClose = connecting::closeOpening,
            backLabel = if (ui.showSettingsDialog) "Back to Settings" else "Back to your ledger"
        )
    }
    var removing by remember(connectSheet?.personId) { mutableStateOf(false) }
    connectSheet?.takeIf { openingLink == null }?.let { sheet ->
        val owner = LocalLifecycleOwner.current
        val lookEveryMs = sheet.step.lookEveryMs
        if (lookEveryMs != null) LaunchedEffect(owner, lookEveryMs) {
            // Only while it is in front of someone, not with the phone in a pocket.
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { connecting.keepLooking(lookEveryMs) }
        }
        LifecycleResumeEffect(sheet.personId) {
            connecting.reading(sheet.personId, true)
            onPauseOrDispose { connecting.reading(sheet.personId, false) }
        }
        val send: (String) -> Unit = { shareText(context, it, "Send the link with") }
        ConnectSheet(
            state = sheet,
            onYourName = connecting::setYourName,
            onMake = { connecting.make(it, send) },
            onSendAgain = { connecting.sendAgain(send) },
            onStopShowing = connecting::stopShowing,
            onAnswer = connecting::answer,
            onStopWaiting = connecting::stopWaiting,
            onReadOver = connecting::readOver,
            onCompare = connecting::compareAgain,
            onAgain = connecting::connectAgain,
            onRemove = { removing = true },
            onNotify = connecting::notify,
            onPhoneSettings = {
                context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
            },
            onClose = connecting::closeSheet,
            notificationsOff = notificationsOff,
            backLabel = if (ui.showSettingsDialog) "Back to Settings" else "Back to your ledger"
        )
        if (removing) DecisionDialog(
            title = "Remove the connection with ${sheet.personName}?",
            body = ConnectWords.removing(sheet.personName, (sheet.step as? ConnectStep.Connected)?.disputed ?: 0),
            confirmLabel = "Remove connection",
            dismissLabel = "Stay connected",
            destructive = true,
            onConfirm = { removing = false; connecting.remove() },
            onDismiss = { removing = false }
        )
    }
    val asksToNotify by connecting.asksToNotify.collectAsState()
    asksToNotify?.takeIf { !covered && ui.firstOpenDone && ui.walkthrough == null && ui.selectedId == null }?.let { name ->
        val lockOn by SecurityStore.isAppLockEnabled(context).collectAsState(initial = false)
        NotifySheet(name, lockOn, onTurnOn = { if (Build.VERSION.SDK_INT >= 33) askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS) }, onClose = connecting::askedToNotify)
    }
    refused?.let { (why, name) -> RefusedSheet(why, name, onClose = connecting::readRefusal) }
    ui.import?.let { incoming ->
        ImportLedgerDialog(
            state = incoming,
            persons = persons,
            onTargetChange = viewModel::setImportTarget,
            onNewPersonNameChange = viewModel::setImportNewPersonName,
            onToggleItem = viewModel::toggleReconcileItem,
            onApply = viewModel::applyImport,
            onPasteChange = viewModel::setPasteText,
            onPasteSubmit = {
                // The other kind of link, pasted here: it opens where it belongs.
                val pasted = (incoming as? ImportFlowState.Pasting)?.text.orEmpty()
                if (connecting.opens(pasted)) viewModel.dismissImport() else viewModel.submitPaste()
            },
            onDismiss = viewModel::dismissImport,
            backLabel = backLabel
        )
    }
}

/** A whole screen that TalkBack can't reach while another is open over it. */
@Composable
private fun Underneath(covered: Boolean, screen: @Composable () -> Unit) =
    Box(Modifier.fillMaxSize().then(if (covered) Modifier.clearAndSetSemantics { } else Modifier)) { screen() }

/**
 * Room under the last row for the bottom-right buttons: 56dp tall with padding either side. A
 * list that stopped short of this put its last row's amount and history button behind them.
 */
internal val ListClearance = 56.dp + Spacing.md * 2 + Spacing.sm

/** Below this height the screen is a phone on its side. */
private const val SHORT_SCREEN_DP = 480
