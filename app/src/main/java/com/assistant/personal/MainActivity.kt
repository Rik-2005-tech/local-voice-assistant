package com.assistant.personal

import android.Manifest
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity(), SensorEventListener {
    private lateinit var repo: PhoneSyncRepository
    private lateinit var memory: AssistantMemoryStore
    private lateinit var deviceActions: CalendarAndDeviceActions
    private lateinit var health: HealthCareManager
    private var tts: TextToSpeech? = null
    private var sensorManager: SensorManager? = null
    private var stepCountState = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = PhoneSyncRepository(this)
        memory = AssistantMemoryStore(this)
        deviceActions = CalendarAndDeviceActions(this)
        health = HealthCareManager(this)
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) tts?.language = Locale.US
        }
        sensorManager = getSystemService(SensorManager::class.java)

        val requiredPermissions = buildList {
            add(Manifest.permission.READ_CONTACTS)
            add(Manifest.permission.WRITE_CONTACTS)
            add(Manifest.permission.READ_SMS)
            add(Manifest.permission.RECEIVE_SMS)
            add(Manifest.permission.SEND_SMS)
            add(Manifest.permission.CALL_PHONE)
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.READ_CALENDAR)
            add(Manifest.permission.WRITE_CALENDAR)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(Manifest.permission.ACTIVITY_RECOGNITION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
                add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }.toTypedArray()

        setContent {
            MaterialTheme {
                AssistantApp(
                    repo = repo,
                    memory = memory,
                    deviceActions = deviceActions,
                    health = health,
                    stepsToday = stepCountState.intValue,
                    requiredPermissions = requiredPermissions,
                    onSpeak = { text -> tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, null) }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val stepSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
        if (stepSensor != null) {
            sensorManager?.registerListener(this, stepSensor, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onPause() {
        sensorManager?.unregisterListener(this)
        super.onPause()
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val total = event?.values?.firstOrNull()?.toInt() ?: return
        stepCountState.intValue = total
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onDestroy() {
        tts?.shutdown()
        super.onDestroy()
    }
}

private fun startOrStopMonitor(context: Context, enable: Boolean) {
    val intent = Intent(context, AssistantMonitorService::class.java)
    if (enable) {
        ContextCompat.startForegroundService(context, intent)
    } else {
        context.stopService(intent)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantApp(
    repo: PhoneSyncRepository,
    memory: AssistantMemoryStore,
    deviceActions: CalendarAndDeviceActions,
    health: HealthCareManager,
    stepsToday: Int,
    requiredPermissions: Array<String>,
    onSpeak: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedTab by remember { mutableIntStateOf(0) }
    var contacts by remember { mutableStateOf<List<ContactItem>>(emptyList()) }
    var messages by remember { mutableStateOf<List<ScoredSms>>(emptyList()) }
    var emails by remember { mutableStateOf<List<ScoredEmail>>(emptyList()) }
    var events by remember { mutableStateOf<List<CalendarEventItem>>(emptyList()) }
    var tasks by remember { mutableStateOf(memory.loadTasks()) }
    var notes by remember { mutableStateOf(memory.loadNotes()) }
    var waterGlasses by remember { mutableIntStateOf(health.getWaterGlasses()) }
    var medications by remember { mutableStateOf(health.loadMedications()) }
    var vitals by remember { mutableStateOf(health.loadVitals()) }
    var emergencyPair by remember { mutableStateOf(health.getEmergencyContact()) }
    var monitorOn by remember { mutableStateOf(memory.isMonitorEnabled()) }
    var storageGranted by remember { mutableStateOf(repo.hasAllFilesAccess()) }
    var currentDir by remember { mutableStateOf(repo.getStorageRoot()) }
    var files by remember { mutableStateOf<List<StorageFileItem>>(emptyList()) }
    var statusLog by remember { mutableStateOf("Requesting phone permissions...") }
    var commandInput by remember { mutableStateOf("") }
    var geminiKey by remember { mutableStateOf(memory.getGeminiApiKey()) }
    val savedGmail = remember { memory.getGmailCredentials() }
    var gmailAddress by remember { mutableStateOf(savedGmail.first) }
    var gmailAppPassword by remember { mutableStateOf(savedGmail.second) }

    fun syncEmails() {
        if (gmailAddress.isBlank() || gmailAppPassword.isBlank()) return
        scope.launch {
            val res = GmailClient.fetchInbox(gmailAddress, gmailAppPassword)
            res.onSuccess { list ->
                emails = list
                val imp = list.count { it.score >= 40 }
                statusLog = "Synced ${list.size} emails ($imp important)."
            }.onFailure { err ->
                statusLog = "Mail sync error: ${err.message}"
            }
        }
    }

    fun syncAll() {
        val syncedContacts = repo.syncContacts()
        val syncedMessages = repo.syncMessages(syncedContacts)
        val syncedEvents = deviceActions.getUpcomingEvents(hoursAhead = 48)
        contacts = syncedContacts
        messages = syncedMessages
        events = syncedEvents
        storageGranted = repo.hasAllFilesAccess()
        if (storageGranted) files = repo.listStorageFiles(currentDir)
        syncEmails()
        val urgentCount = syncedMessages.count { it.score >= 40 }
        statusLog = "Synced ${syncedContacts.size} contacts, ${syncedMessages.size} SMS ($urgentCount important), ${syncedEvents.size} events."
    }

    fun buildBriefingSummary(): String {
        val urgentSms = messages.filter { it.score >= 40 }.size
        val urgentMail = emails.filter { it.score >= 40 }.size
        val openTasks = tasks.filter { !it.done }
        val nextEvent = events.firstOrNull()
        val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())
        return buildString {
            append("You have $urgentMail important email(s) and $urgentSms important SMS")
            if (nextEvent != null) {
                append(", next event '${nextEvent.title}' at ${timeFmt.format(Date(nextEvent.startMillis))}")
            }
            append(", ${openTasks.size} open task(s), and ${health.buildHealthSummary(stepsToday)}")
        }
    }

    fun handleCommand(raw: String) {
        if (raw.isBlank()) return
        statusLog = "Processing: $raw..."
        scope.launch {
            val action = VoiceCommandEngine.parseSmart(
                rawText = raw,
                geminiApiKey = geminiKey,
                contactNames = contacts.map { it.name },
                medNames = medications.map { it.name }
            )
            when (action) {
                is ParsedVoiceAction.CheckImportantEmails -> {
                    selectedTab = 1
                    if (gmailAddress.isBlank() || gmailAppPassword.isBlank()) {
                        statusLog = "Connect your Gmail in the Mail tab first."
                    } else {
                        val res = GmailClient.fetchInbox(gmailAddress, gmailAppPassword)
                        res.onSuccess { list ->
                            emails = list
                            val top = list.filter { it.score >= 40 }.take(3)
                            statusLog = if (top.isEmpty()) "No important emails found."
                            else "You have ${top.size} important emails. Top: '${top.first().email.subject}' from ${top.first().email.from}."
                        }.onFailure { statusLog = "Mail error: ${it.message}" }
                    }
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.EmailsFrom -> {
                    selectedTab = 1
                    val matched = emails.filter { it.email.from.contains(action.sender, true) }
                    statusLog = if (matched.isEmpty()) "No recent emails found from ${action.sender}."
                    else "Found ${matched.size} email(s) from ${action.sender}: ${matched.first().email.subject}"
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.LogWater -> {
                    waterGlasses = health.addWaterGlass(1)
                    selectedTab = 6
                    statusLog = "Logged 1 glass of water ($waterGlasses/${health.getWaterGoal()} today)."
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.AddMedication -> {
                    medications = health.addMedication(action.name, "", action.timeLabel)
                    selectedTab = 6
                    statusLog = "Added medication reminder: ${action.name} at ${action.timeLabel}."
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.MarkMedicationTaken -> {
                    val (updated, medName) = health.markMedicationTakenByName(action.name)
                    medications = updated
                    selectedTab = 6
                    statusLog = if (medName != null) "Marked $medName as taken today." else "No pending medication matched '${action.name}'."
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.LogVitals -> {
                    vitals = health.addVital(action.summary)
                    selectedTab = 6
                    statusLog = "Logged vital: ${action.summary}"
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.CheckHealth -> {
                    selectedTab = 6
                    statusLog = health.buildHealthSummary(stepsToday)
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.EmergencyCall -> {
                    val (eName, ePhone) = emergencyPair
                    if (ePhone.isBlank()) {
                        selectedTab = 6
                        statusLog = "No emergency contact saved yet. Add one in the Health tab."
                    } else {
                        repo.placeCall(ePhone)
                        statusLog = "Calling emergency contact $eName ($ePhone)..."
                    }
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.DailyBriefing -> {
                    syncAll()
                    selectedTab = 0
                    statusLog = buildBriefingSummary()
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.CheckImportantMessages -> {
                    syncAll()
                    selectedTab = 2
                    val top = messages.filter { it.score >= 40 }.take(3)
                    statusLog = if (top.isEmpty()) "No important SMS messages found."
                    else "Top important SMS from ${top.first().sms.senderName}: ${top.first().sms.body}"
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.CheckCalendar -> {
                    events = deviceActions.getUpcomingEvents(48)
                    selectedTab = 0
                    statusLog = if (events.isEmpty()) "No upcoming calendar events in the next 48 hours."
                    else "Next event: ${events.first().title} (${events.size} total upcoming)."
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.ScheduleEvent -> {
                    val startMs = deviceActions.nextHourTimestamp(action.hour24, action.minute, action.tomorrow)
                    val ok = deviceActions.createQuickEvent(action.title, startMs)
                    if (ok) events = deviceActions.getUpcomingEvents(48)
                    selectedTab = 0
                    statusLog = if (ok) "Scheduled '${action.title}'." else "Calendar write permission required."
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.AddTask -> {
                    tasks = memory.addTask(action.title)
                    selectedTab = 0
                    statusLog = "Added task: ${action.title}"
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.CompleteTask -> {
                    val (updated, completedTitle) = memory.completeTaskByTitle(action.title)
                    tasks = updated
                    selectedTab = 0
                    statusLog = if (completedTitle != null) "Completed task: $completedTitle" else "No open task matched '${action.title}'."
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.RememberNote -> {
                    notes = memory.addNote(action.text)
                    selectedTab = 0
                    statusLog = "Saved to memory: ${action.text}"
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.SetAlarm -> {
                    val ok = deviceActions.setAlarm(action.hour24, action.minute)
                    statusLog = if (ok) "Alarm set for ${action.hour24}:${"%02d".format(action.minute)}" else "Could not open alarm app."
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.SetTimer -> {
                    val ok = deviceActions.setTimer(action.seconds)
                    statusLog = if (ok) "Timer started for ${action.seconds} seconds." else "Could not start timer."
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.OpenApp -> {
                    val ok = deviceActions.openAppByName(action.appName)
                    statusLog = if (ok) "Opening ${action.appName}." else "App '${action.appName}' not found."
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.SearchContacts -> {
                    selectedTab = 3
                    val hits = contacts.filter { it.name.contains(action.query, true) || it.phone.contains(action.query) }
                    statusLog = if (hits.isEmpty()) "No contact matched ${action.query}." else "Found ${hits.first().name}: ${hits.first().phone}"
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.CallTarget -> {
                    val match = contacts.firstOrNull { it.name.contains(action.target, true) }
                    val phone = match?.phone ?: action.target
                    repo.placeCall(phone)
                    statusLog = "Calling ${match?.name ?: phone}"
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.SendSmsTo -> {
                    val match = contacts.firstOrNull { it.name.contains(action.recipient, true) }
                    if (match == null || match.phone.isBlank()) {
                        statusLog = "No phone number found for ${action.recipient}"
                    } else {
                        val draft = MessageComposer.generate(match.name, action.description, "SMS", "Friendly", geminiKey)
                        val ok = repo.sendSms(match.phone, draft.body)
                        statusLog = if (ok) "Sent SMS to ${match.name}: ${draft.body}" else "SMS permission required."
                    }
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.SendEmailTo -> {
                    val match = contacts.firstOrNull { it.name.contains(action.recipient, true) }
                    val toEmail = match?.email.orEmpty().ifBlank { action.recipient }
                    val draft = MessageComposer.generate(match?.name ?: toEmail, action.description, "Email", "Professional", geminiKey)
                    if (gmailAddress.isNotBlank() && gmailAppPassword.isNotBlank() && toEmail.contains("@")) {
                        val res = GmailClient.sendEmail(gmailAddress, gmailAppPassword, toEmail, draft.subject, draft.body)
                        statusLog = res.getOrElse { "SMTP send failed: ${it.message}" }
                        onSpeak(statusLog)
                    } else {
                        repo.launchEmailIntent(toEmail, draft.subject, draft.body)
                        statusLog = "Opened email draft to $toEmail"
                    }
                }
                is ParsedVoiceAction.SearchFiles -> {
                    val found = if (action.query.isBlank()) repo.listStorageFiles(currentDir) else repo.searchStorageFiles(action.query)
                    files = found
                    selectedTab = 5
                    statusLog = "Found ${found.size} file(s) matching '${action.query}'."
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.ReadFile -> {
                    val match = repo.searchStorageFiles(action.fileName, limit = 1).firstOrNull()
                    selectedTab = 5
                    statusLog = if (match != null) repo.readStorageFile(match.path, 500) else "File not found."
                    onSpeak(statusLog.take(200))
                }
                is ParsedVoiceAction.WriteFile -> {
                    val saved = repo.writeStorageFile(action.fileName, action.content)
                    selectedTab = 5
                    if (saved != null) {
                        files = repo.listStorageFiles(currentDir)
                        statusLog = "Saved file: ${saved.absolutePath}"
                    } else {
                        statusLog = "Grant All Files Access first."
                    }
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.DeleteFile -> {
                    val match = repo.searchStorageFiles(action.fileName, limit = 1).firstOrNull()
                    val ok = match != null && repo.deleteStorageFile(match.path)
                    selectedTab = 5
                    if (ok) files = repo.listStorageFiles(currentDir)
                    statusLog = if (ok) "Deleted ${match?.name}" else "Could not delete ${action.fileName}"
                    onSpeak(statusLog)
                }
                is ParsedVoiceAction.AskAssistant -> {
                    val ctx = buildString {
                        appendLine(buildBriefingSummary())
                        appendLine("Open tasks: ${tasks.filter { !it.done }.joinToString { it.title }}")
                        appendLine("Notes: ${notes.joinToString { it.text }}")
                        appendLine("Important emails: ${emails.take(3).joinToString(" | ") { "${it.email.from}: ${it.email.subject}" }}")
                        appendLine("Important SMS: ${messages.take(3).joinToString(" | ") { "${it.sms.senderName}: ${it.sms.body}" }}")
                    }
                    val answer = MessageComposer.askGeminiWithContext(action.query, ctx, geminiKey)
                    statusLog = answer
                    onSpeak(answer.take(220))
                }
            }
        }
    }

    val storageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        syncAll()
    }

    fun requestStorageAccess() {
        repo.buildAllFilesAccessIntent()?.let { storageLauncher.launch(it) }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        syncAll()
        if (monitorOn) startOrStopMonitor(context, true)
        if (!repo.hasAllFilesAccess()) requestStorageAccess()
    }

    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!spoken.isNullOrBlank()) {
            commandInput = spoken
            handleCommand(spoken)
        }
    }

    LaunchedEffect(Unit) {
        permissionLauncher.launch(requiredPermissions)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Living Assistant") },
                actions = {
                    TextButton(onClick = {
                        monitorOn = !monitorOn
                        memory.setMonitorEnabled(monitorOn)
                        startOrStopMonitor(context, monitorOn)
                        statusLog = if (monitorOn) "24/7 background monitor enabled." else "Background monitor paused."
                    }) { Text(if (monitorOn) "24/7 ON" else "24/7 OFF") }
                    TextButton(onClick = { syncAll() }) { Text("Sync") }
                    TextButton(onClick = {
                        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak a command or question...")
                        }
                        voiceLauncher.launch(intent)
                    }) { Text("Voice") }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize().padding(12.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = commandInput,
                    onValueChange = { commandInput = it },
                    label = { Text("Ask anything or give a command...") },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                Button(onClick = {
                    val cmd = commandInput
                    commandInput = ""
                    handleCommand(cmd)
                }) { Text("Run") }
            }

            Text(statusLog, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp))

            ScrollableTabRow(selectedTabIndex = selectedTab, edgePadding = 0.dp) {
                Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Briefing") })
                Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Mail") })
                Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("Messages") })
                Tab(selected = selectedTab == 3, onClick = { selectedTab = 3 }, text = { Text("Contacts") })
                Tab(selected = selectedTab == 4, onClick = { selectedTab = 4 }, text = { Text("Compose") })
                Tab(selected = selectedTab == 5, onClick = { selectedTab = 5 }, text = { Text("Files") })
                Tab(selected = selectedTab == 6, onClick = { selectedTab = 6 }, text = { Text("Health") })
            }

            Spacer(Modifier.height(8.dp))

            when (selectedTab) {
                0 -> BriefingTab(
                    briefing = buildBriefingSummary(),
                    events = events,
                    tasks = tasks,
                    notes = notes,
                    onSpeakBriefing = { onSpeak(buildBriefingSummary()) },
                    onAddTask = { tasks = memory.addTask(it) },
                    onToggleTask = { tasks = memory.toggleTask(it) },
                    onDeleteTask = { tasks = memory.deleteTask(it) },
                    onAddNote = { notes = memory.addNote(it) }
                )
                1 -> MailTab(
                    gmailAddress = gmailAddress,
                    gmailAppPassword = gmailAppPassword,
                    emails = emails,
                    onConnectAndSync = { email, pw ->
                        gmailAddress = email
                        gmailAppPassword = pw
                        memory.saveGmailCredentials(email, pw)
                        syncEmails()
                    }
                )
                2 -> MessagesTab(messages)
                3 -> ContactsTab(
                    contacts = contacts,
                    onCall = { repo.placeCall(it.phone) },
                    onSaveContact = { name, phone, email ->
                        if (repo.savePhoneContact(name, phone, email)) syncAll()
                    }
                )
                4 -> ComposeTab(
                    geminiKey = geminiKey,
                    onGeminiKeyChange = {
                        geminiKey = it
                        memory.saveGeminiApiKey(it)
                    },
                    contacts = contacts,
                    onSendSms = { phone, body ->
                        statusLog = if (repo.sendSms(phone, body)) "SMS sent to $phone" else "SMS failed"
                    },
                    onSendEmail = { to, subj, body ->
                        if (gmailAddress.isNotBlank() && gmailAppPassword.isNotBlank()) {
                            scope.launch {
                                val res = GmailClient.sendEmail(gmailAddress, gmailAppPassword, to, subj, body)
                                statusLog = res.getOrElse { "SMTP error: ${it.message}" }
                            }
                        } else {
                            repo.launchEmailIntent(to, subj, body)
                        }
                    }
                )
                5 -> FilesTab(
                    storageGranted = storageGranted,
                    currentDir = currentDir,
                    files = files,
                    onRequestAccess = { requestStorageAccess() },
                    onOpenDir = { dir ->
                        currentDir = dir
                        files = repo.listStorageFiles(dir)
                    },
                    onSearch = { q ->
                        files = if (q.isBlank()) repo.listStorageFiles(currentDir) else repo.searchStorageFiles(q)
                    },
                    onReadFile = { path -> repo.readStorageFile(path) },
                    onCreateFile = { name, text ->
                        val created = repo.writeStorageFile(File(currentDir, name).absolutePath, text)
                        if (created != null) {
                            files = repo.listStorageFiles(currentDir)
                            statusLog = "Created ${created.name}"
                        }
                    },
                    onDeleteFile = { path ->
                        if (repo.deleteStorageFile(path)) {
                            files = repo.listStorageFiles(currentDir)
                            statusLog = "Deleted file."
                        }
                    }
                )
                6 -> HealthTab(
                    waterGlasses = waterGlasses,
                    waterGoal = health.getWaterGoal(),
                    stepsToday = stepsToday,
                    medications = medications,
                    vitals = vitals,
                    emergencyContact = emergencyPair,
                    onAddWater = { waterGlasses = health.addWaterGlass(1) },
                    onAddMedication = { name, dose, time -> medications = health.addMedication(name, dose, time) },
                    onToggleMedication = { medications = health.toggleMedicationTaken(it) },
                    onDeleteMedication = { medications = health.deleteMedication(it) },
                    onAddVital = { vitals = health.addVital(it) },
                    onSaveEmergency = { name, phone ->
                        health.saveEmergencyContact(name, phone)
                        emergencyPair = health.getEmergencyContact()
                    },
                    onCallEmergency = {
                        if (emergencyPair.second.isNotBlank()) repo.placeCall(emergencyPair.second)
                    }
                )
            }
        }
    }
}

@Composable
fun MailTab(
    gmailAddress: String,
    gmailAppPassword: String,
    emails: List<ScoredEmail>,
    onConnectAndSync: (String, String) -> Unit
) {
    var emailInput by remember { mutableStateOf(gmailAddress) }
    var pwInput by remember { mutableStateOf(gmailAppPassword) }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = emailInput, onValueChange = { emailInput = it }, label = { Text("Gmail Address") }, modifier = Modifier.weight(1f), singleLine = true)
            OutlinedTextField(value = pwInput, onValueChange = { pwInput = it }, label = { Text("16-char App Password") }, modifier = Modifier.weight(1f), singleLine = true)
        }
        Button(onClick = { onConnectAndSync(emailInput, pwInput) }) { Text("Sync Gmail Inbox") }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(emails) { item ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("[${item.priority} ${item.score}/100] ${item.email.subject}", style = MaterialTheme.typography.titleSmall)
                        Text("From: ${item.email.from}", style = MaterialTheme.typography.bodySmall)
                        if (item.email.preview.isNotBlank()) {
                            Text(item.email.preview, style = MaterialTheme.typography.bodyMedium, maxLines = 3)
                        }
                        if (item.reasons.isNotEmpty()) {
                            Text(item.reasons.joinToString(" • "), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun HealthTab(
    waterGlasses: Int,
    waterGoal: Int,
    stepsToday: Int,
    medications: List<MedicationItem>,
    vitals: List<VitalEntry>,
    emergencyContact: Pair<String, String>,
    onAddWater: () -> Unit,
    onAddMedication: (String, String, String) -> Unit,
    onToggleMedication: (String) -> Unit,
    onDeleteMedication: (String) -> Unit,
    onAddVital: (String) -> Unit,
    onSaveEmergency: (String, String) -> Unit,
    onCallEmergency: () -> Unit
) {
    var medName by remember { mutableStateOf("") }
    var medTime by remember { mutableStateOf("09:00") }
    var vitalInput by remember { mutableStateOf("") }
    var emName by remember { mutableStateOf(emergencyContact.first) }
    var emPhone by remember { mutableStateOf(emergencyContact.second) }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Hydration & Steps", style = MaterialTheme.typography.titleMedium)
                    Text("Water: $waterGlasses / $waterGoal glasses   •   Steps: $stepsToday", style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(
                        progress = { (waterGlasses.toFloat() / waterGoal.coerceAtLeast(1)).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(onClick = onAddWater) { Text("+1 Glass Water (250ml)") }
                }
            }
        }
        item {
            Text("Medications & Supplements", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = medName, onValueChange = { medName = it }, label = { Text("Medicine name") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(value = medTime, onValueChange = { medTime = it }, label = { Text("HH:mm") }, modifier = Modifier.width(95.dp), singleLine = true)
                Button(onClick = {
                    if (medName.isNotBlank()) { onAddMedication(medName, "", medTime); medName = "" }
                }) { Text("Add") }
            }
        }
        items(medications) { med ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.padding(8.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = med.takenToday, onCheckedChange = { onToggleMedication(med.id) })
                    Text("${med.name} (${med.timeLabel})", modifier = Modifier.weight(1f))
                    TextButton(onClick = { onDeleteMedication(med.id) }) { Text("Delete") }
                }
            }
        }
        item {
            Text("Vitals & Wellness Log", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = vitalInput, onValueChange = { vitalInput = it }, label = { Text("e.g. BP 120/80, HR 72, Sleep 7.5h") }, modifier = Modifier.weight(1f), singleLine = true)
                Button(onClick = {
                    if (vitalInput.isNotBlank()) { onAddVital(vitalInput); vitalInput = "" }
                }) { Text("Log") }
            }
        }
        items(vitals.take(5)) { v ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(v.summary, modifier = Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Emergency Contact (SOS)", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(value = emName, onValueChange = { emName = it }, label = { Text("Name") }, modifier = Modifier.weight(1f), singleLine = true)
                        OutlinedTextField(value = emPhone, onValueChange = { emPhone = it }, label = { Text("Phone") }, modifier = Modifier.weight(1f), singleLine = true)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onSaveEmergency(emName, emPhone) }) { Text("Save SOS") }
                        Button(onClick = onCallEmergency) { Text("Call SOS Now") }
                    }
                    Text("Note: Wellness tracking only — not medical advice.", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
fun BriefingTab(
    briefing: String,
    events: List<CalendarEventItem>,
    tasks: List<TaskItem>,
    notes: List<MemoryNote>,
    onSpeakBriefing: () -> Unit,
    onAddTask: (String) -> Unit,
    onToggleTask: (String) -> Unit,
    onDeleteTask: (String) -> Unit,
    onAddNote: (String) -> Unit
) {
    var taskText by remember { mutableStateOf("") }
    var noteText by remember { mutableStateOf("") }
    val fmt = remember { SimpleDateFormat("EEE, MMM d h:mm a", Locale.getDefault()) }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Daily Briefing", style = MaterialTheme.typography.titleMedium)
                    Text(briefing, style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = onSpeakBriefing) { Text("Speak Briefing") }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = taskText, onValueChange = { taskText = it }, label = { Text("New task or reminder") }, modifier = Modifier.weight(1f), singleLine = true)
                Button(onClick = {
                    if (taskText.isNotBlank()) { onAddTask(taskText); taskText = "" }
                }) { Text("Add") }
            }
        }
        items(tasks) { task ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.padding(8.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = task.done, onCheckedChange = { onToggleTask(task.id) })
                    Text(task.title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { onDeleteTask(task.id) }) { Text("Delete") }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = noteText, onValueChange = { noteText = it }, label = { Text("Remember note...") }, modifier = Modifier.weight(1f), singleLine = true)
                Button(onClick = {
                    if (noteText.isNotBlank()) { onAddNote(noteText); noteText = "" }
                }) { Text("Save") }
            }
        }
        items(notes) { note ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(note.text, modifier = Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
        items(events) { ev ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(ev.title, style = MaterialTheme.typography.titleSmall)
                    Text("${fmt.format(Date(ev.startMillis))} ${ev.location}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
fun MessagesTab(messages: List<ScoredSms>) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(messages) { item ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text("[${item.priority} ${item.score}/100] ${item.sms.senderName}", style = MaterialTheme.typography.titleSmall)
                    Text(item.sms.body, style = MaterialTheme.typography.bodyMedium)
                    if (item.reasons.isNotEmpty()) {
                        Text(item.reasons.joinToString(" • "), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
fun ContactsTab(
    contacts: List<ContactItem>,
    onCall: (ContactItem) -> Unit,
    onSaveContact: (String, String, String) -> Unit
) {
    var search by remember { mutableStateOf("") }
    var newName by remember { mutableStateOf("") }
    var newPhone by remember { mutableStateOf("") }
    var newEmail by remember { mutableStateOf("") }

    Column(modifier = Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            label = { Text("Search contacts") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = newName, onValueChange = { newName = it }, label = { Text("Name") }, modifier = Modifier.weight(1f), singleLine = true)
            OutlinedTextField(value = newPhone, onValueChange = { newPhone = it }, label = { Text("Phone") }, modifier = Modifier.weight(1f), singleLine = true)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
            OutlinedTextField(value = newEmail, onValueChange = { newEmail = it }, label = { Text("Email") }, modifier = Modifier.weight(1f), singleLine = true)
            Button(onClick = {
                if (newName.isNotBlank()) {
                    onSaveContact(newName, newPhone, newEmail)
                    newName = ""; newPhone = ""; newEmail = ""
                }
            }) { Text("Save") }
        }
        Spacer(Modifier.height(8.dp))
        val filtered = contacts.filter {
            search.isBlank() || it.name.contains(search, true) || it.phone.contains(search)
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(filtered) { contact ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.padding(10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(contact.name, style = MaterialTheme.typography.titleSmall)
                            Text("${contact.phone}  ${contact.email}", style = MaterialTheme.typography.bodySmall)
                        }
                        Button(onClick = { onCall(contact) }) { Text("Call") }
                    }
                }
            }
        }
    }
}

@Composable
fun ComposeTab(
    geminiKey: String,
    onGeminiKeyChange: (String) -> Unit,
    contacts: List<ContactItem>,
    onSendSms: (String, String) -> Unit,
    onSendEmail: (String, String, String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var channel by remember { mutableStateOf("SMS") }
    var recipient by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var subject by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = geminiKey,
            onValueChange = onGeminiKeyChange,
            label = { Text("Gemini API Key (saved automatically)") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = channel == "SMS", onClick = { channel = "SMS" }, label = { Text("SMS") })
            FilterChip(selected = channel == "Email", onClick = { channel = "Email" }, label = { Text("Email") })
        }
        OutlinedTextField(
            value = recipient,
            onValueChange = { recipient = it },
            label = { Text("Recipient Name, Phone, or Email") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        OutlinedTextField(
            value = description,
            onValueChange = { description = it },
            label = { Text("Describe what to write") },
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                scope.launch {
                    val draft = MessageComposer.generate(recipient, description, channel, "Friendly", geminiKey)
                    subject = draft.subject
                    body = draft.body
                }
            }) { Text("Generate") }
            Button(onClick = {
                val match = contacts.firstOrNull { it.name.contains(recipient, true) }
                if (channel == "SMS") onSendSms(match?.phone ?: recipient, body)
                else onSendEmail(match?.email?.ifBlank { recipient } ?: recipient, subject, body)
            }) { Text("Send") }
        }
        if (channel == "Email") {
            OutlinedTextField(value = subject, onValueChange = { subject = it }, label = { Text("Subject") }, modifier = Modifier.fillMaxWidth())
        }
        OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("Draft Body") }, modifier = Modifier.fillMaxWidth().height(120.dp))
    }
}

@Composable
fun FilesTab(
    storageGranted: Boolean,
    currentDir: File,
    files: List<StorageFileItem>,
    onRequestAccess: () -> Unit,
    onOpenDir: (File) -> Unit,
    onSearch: (String) -> Unit,
    onReadFile: (String) -> String,
    onCreateFile: (String, String) -> Unit,
    onDeleteFile: (String) -> Unit
) {
    var search by remember { mutableStateOf("") }
    var newFileName by remember { mutableStateOf("") }
    var newFileContent by remember { mutableStateOf("") }
    var previewContent by remember { mutableStateOf<String?>(null) }

    if (!storageGranted) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Grant 'All Files Access' so the assistant can read, search, create, and delete files in internal storage.")
            Button(onClick = onRequestAccess) { Text("Grant Internal Storage Access") }
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = { currentDir.parentFile?.let(onOpenDir) }) { Text("Up") }
            OutlinedTextField(
                value = search,
                onValueChange = {
                    search = it
                    onSearch(it)
                },
                label = { Text("Search internal storage") },
                modifier = Modifier.weight(1f),
                singleLine = true
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = newFileName, onValueChange = { newFileName = it }, label = { Text("New file.txt") }, modifier = Modifier.weight(1f), singleLine = true)
            OutlinedTextField(value = newFileContent, onValueChange = { newFileContent = it }, label = { Text("Content") }, modifier = Modifier.weight(1f), singleLine = true)
            Button(onClick = {
                if (newFileName.isNotBlank()) {
                    onCreateFile(newFileName, newFileContent)
                    newFileName = ""; newFileContent = ""
                }
            }) { Text("Create") }
        }
        if (previewContent != null) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(8.dp)) {
                    Text(previewContent.orEmpty(), style = MaterialTheme.typography.bodySmall, maxLines = 6)
                    TextButton(onClick = { previewContent = null }) { Text("Close Preview") }
                }
            }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(files) { item ->
                Card(
                    modifier = Modifier.fillMaxWidth().clickable {
                        if (item.isDirectory) onOpenDir(File(item.path)) else previewContent = onReadFile(item.path)
                    }
                ) {
                    Row(modifier = Modifier.padding(10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(if (item.isDirectory) "[DIR] ${item.name}" else item.name, style = MaterialTheme.typography.titleSmall)
                            Text(item.path, style = MaterialTheme.typography.labelSmall)
                        }
                        if (!item.isDirectory) {
                            TextButton(onClick = { onDeleteFile(item.path) }) { Text("Delete") }
                        }
                    }
                }
            }
        }
    }
}
