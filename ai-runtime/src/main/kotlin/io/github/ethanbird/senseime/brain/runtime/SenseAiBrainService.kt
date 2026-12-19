package io.github.ethanbird.senseime.brain.runtime

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.PowerManager
import android.os.RemoteException
import io.github.ethanbird.senseime.ai.protocol.AiEvent
import io.github.ethanbird.senseime.ai.protocol.HarnessCancelReason
import io.github.ethanbird.senseime.ai.protocol.HarnessErrorCode
import io.github.ethanbird.senseime.ai.protocol.isTerminal
import io.github.ethanbird.senseime.brain.AiBrainEngine
import io.github.ethanbird.senseime.brain.BrainRequestMode
import io.github.ethanbird.senseime.brain.api.AgentSkillCatalog
import io.github.ethanbird.senseime.brain.api.AgentSkillDefinition
import io.github.ethanbird.senseime.brain.api.AgentSkillMutation
import io.github.ethanbird.senseime.brain.api.AgentRecallCoverage
import io.github.ethanbird.senseime.brain.api.AgentRecallEvidence
import io.github.ethanbird.senseime.brain.api.AgentRecallFrame
import io.github.ethanbird.senseime.brain.api.AgentToolId
import io.github.ethanbird.senseime.brain.api.BrainTraceEvent
import io.github.ethanbird.senseime.brain.api.BrainRunSpec
import io.github.ethanbird.senseime.brain.api.ProviderCompatibility
import io.github.ethanbird.senseime.brain.api.toSummary
import io.github.ethanbird.senseime.brain.memory.AgentEventJournal
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

/**
 * Non-exported process host for Provider networking and model response parsing.
 *
 * It receives only immutable protocol values. InputConnection, keyboard View, editor Binder and
 * application package metadata never enter :brain.
 */
class SenseAiBrainService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val messenger = Messenger(IncomingHandler())
    private val activeLock = Any()
    private lateinit var transport: HttpUrlConnectionProviderTransport
    private lateinit var engine: AiBrainEngine
    private lateinit var settings: ProviderSettingsStore
    private lateinit var toolSettings: AgentToolSettingsStore
    private lateinit var skillStore: AgentSkillStore
    private lateinit var durableRunStore: AgentDurableRunStore
    private lateinit var memorySource: JournalAgentMemorySearchSource
    /*
     * Shared across Service instances in this :brain process. Android may construct a replacement
     * Service immediately after onDestroy() returns, while the old instance is still draining a
     * blocking admission. A process-wide FIFO makes the old journal/transport close happen before
     * the replacement attempts to acquire the journal writer lock.
     */
    private val admissionExecutor = PROCESS_ADMISSION_EXECUTOR
    private lateinit var admissionLane: BrainAdmissionSerialLane<StartAdmission>
    @Volatile
    private var journal: AgentEventJournal? = null
    @Volatile
    private var journalOpenFailure: Throwable? = null
    private var active: ActiveRun? = null
    private var durableRunPromoted = false
    private var promotedIdentity: Pair<String, Long>? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val outboundDeliveries =
        BrainIpcSerialDeliveryQueue<OutboundDelivery>()
    private val deliverOutboundEvents = Runnable {
        while (true) {
            val delivery = outboundDeliveries.poll() ?: return@Runnable
            sendEventsNow(delivery)
        }
    }

    override fun onCreate() {
        super.onCreate()
        durableRunStore = AgentDurableRunStore(applicationContext)
        transport = HttpUrlConnectionProviderTransport()
        val application = applicationContext
        admissionExecutor.execute {
            settings = ProviderSettingsStore(application)
            toolSettings = AgentToolSettingsStore(application)
            skillStore = AgentSkillStore(application)
            runCatching {
                AgentEventJournal.open(File(application.filesDir, AGENT_HISTORY_DIRECTORY))
            }.onSuccess {
                journal = it
            }.onFailure {
                journalOpenFailure = it
            }
        }
        val actionHistoryStore = ActionHistoryStore(application)
        memorySource = JournalAgentMemorySearchSource(
            journal = { journal },
            actionHistory = { actionHistoryStore },
        )
        localReader = this
        val skillSource = object : AgentSkillToolSource {
            override fun read(skillId: String, revision: Long): AgentSkillDefinition? =
                skillStore.readRevision(skillId, revision).getOrThrow()

            override fun apply(mutation: AgentSkillMutation): AgentSkillCatalog =
                skillStore.apply(mutation).getOrThrow()
        }
        engine = AiBrainEngine(
            transport = transport,
            toolExecutor = DefaultAgentToolExecutor(
                memorySource = memorySource,
                skillSource = skillSource,
                liveTerminal = { call, args ->
                    AgentRuntimeComponents.terminal(application).liveTool(call.sessionId, args) { tail ->
                        SenseAgentHubRuntime.preview(call, tail, "")
                    }
                },
                liveBrowser = { call, args ->
                    AgentRuntimeComponents.browser(application).liveTool(call.sessionId, args) { host, layout ->
                        SenseAgentHubRuntime.preview(call, host, layout)
                    }
                },
            ),
        )
        admissionLane = BrainAdmissionSerialLane(
            executor = admissionExecutor,
            admit = ::admitStart,
        )
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PROMOTE_DURABLE_RUN -> {
                promotedIdentity = intent.getStringExtra("requestId")?.let { it to intent.getLongExtra("generation", -1L) }
                promoteDurableRun()
            }
            ACTION_STOP_DURABLE_RUN -> {
                val identity = intent.getStringExtra("requestId")?.let { it to intent.getLongExtra("generation", -1L) }
                if (identity != null && identity == promotedIdentity) stopDurableRunFromNotification(identity)
                else if (!durableRunPromoted) stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (localReader === this) localReader = null
        val previous = synchronized(activeLock) {
            active.also {
                active = null
                it?.let { current ->
                    current.admissionCancellation = HarnessCancelReason.BRAIN_DIED
                    cancelTickerLocked(current)
                    cancelVisibleFlushLocked(current)
                }
            }
        }
        mainHandler.removeCallbacks(deliverOutboundEvents)
        outboundDeliveries.clear()
        previous?.retentionGate?.currentHandle()?.cancel(HarnessCancelReason.BRAIN_DIED)
        releaseWakeLock()
        if (::admissionLane.isInitialized) {
            admissionLane.closeAfterDraining {
                /*
                 * A START that was already inside a blocking config/catalog read observes the
                 * revoked ActiveRun before engine.start. Keeping transport/journal cleanup behind
                 * that admission also prevents either dependency from closing underneath it.
                 */
                transport.close()
                val closing = journal
                runCatching { closing?.flush() }
                runCatching { closing?.close() }
                journal = null
            }
        } else {
            transport.close()
        }
        super.onDestroy()
    }

    private fun handleStart(message: Message) {
        val request = runCatching { BrainMessageCodec.decodeRequest(message.data) }.getOrNull()
        val reply = message.replyTo
        if (request == null || reply == null) return
        val identity = request.requestId to request.runGeneration
        val previous = synchronized(activeLock) {
            active?.also {
                it.admissionCancellation = HarnessCancelReason.CALLER_REQUESTED
            }
        }
        // Cancellation emits the previous terminal event synchronously. Keep its ActiveRun
        // installed until that callback is captured for its original Messenger; replacing it
        // first would make emit() drop the cancellation as stale and strand the old client's UI.
        previous?.retentionGate?.currentHandle()?.cancel(HarnessCancelReason.CALLER_REQUESTED)
        val current = ActiveRun(identity = identity, initialReply = reply)
        synchronized(activeLock) {
            // A previous run with no installed handle cannot emit its own
            // terminal event. Its pending fragments still must not leak into
            // this run, and a stale frame callback must not target the new one.
            active?.let { remaining ->
                cancelTickerLocked(remaining)
                cancelVisibleFlushLocked(remaining)
                remaining.ipcEvents.clear()
            }
            active = current
        }

        val enqueued = admissionLane.submit(StartAdmission(current, request))
        if (!enqueued) {
            emit(
                current,
                AiEvent.Failed(
                    request.requestId,
                    request.runGeneration,
                    HarnessErrorCode.INTERNAL_FAILURE,
                    retryable = false,
                ),
            )
        }
    }

    private fun admitStart(admission: StartAdmission) {
        val current = admission.run
        val request = admission.request
        val activeJournal = journal
        if (activeJournal == null || journalOpenFailure != null) {
            emit(
                current,
                AiEvent.Failed(
                    request.requestId,
                    request.runGeneration,
                    HarnessErrorCode.INTERNAL_FAILURE,
                    retryable = false,
                ),
            )
            return
        }
        val recorder = runCatching {
            AgentRunRecorder.begin(activeJournal, request).also { recorder ->
                val recallQuery = latestRecallQuery(request)
                recorder.recordExperienceEvent(
                    type = AgentExperienceEventType.RUN_ACCEPTED,
                    summary = if (recallQuery.isBlank()) {
                        "Agent run accepted: ${request.skill.wireValue}"
                    } else {
                        "User task: $recallQuery"
                    },
                    sourceRecordSequences = listOf(recorder.inputRecordSequence),
                    facts = mapOf(
                        "skill" to request.skill.wireValue,
                        "result_mode" to request.resultMode.wireValue,
                    ),
                )
            }
        }.getOrElse {
            emit(
                current,
                AiEvent.Failed(
                    request.requestId,
                    request.runGeneration,
                    HarnessErrorCode.INTERNAL_FAILURE,
                    retryable = false,
                ),
            )
            return
        }
        synchronized(activeLock) {
            current.recorder = recorder
        }
        if (finishCancelledAdmission(current)) return

        val configResult = settings.load()
        if (finishCancelledAdmission(current)) return
        if (configResult.isFailure) {
            emit(
                current,
                AiEvent.Failed(
                    request.requestId,
                    request.runGeneration,
                    HarnessErrorCode.INTERNAL_FAILURE,
                    retryable = false,
                ),
            )
            return
        }
        val config = configResult.getOrNull()
        if (config == null) {
            emit(
                current,
                AiEvent.Failed(
                    request.requestId,
                    request.runGeneration,
                    HarnessErrorCode.PROVIDER_NOT_CONFIGURED,
                    retryable = false,
                ),
            )
            return
        }
        if (ProviderCompatibility.issues(config.profile).isNotEmpty()) {
            emit(
                current,
                AiEvent.Failed(
                    request.requestId,
                    request.runGeneration,
                    HarnessErrorCode.PROVIDER_CONFIGURATION,
                    retryable = false,
                ),
            )
            return
        }

        val admittedToolSettings = toolSettings.load().getOrElse {
            emit(
                current,
                AiEvent.Failed(
                    request.requestId,
                    request.runGeneration,
                    HarnessErrorCode.INTERNAL_FAILURE,
                    retryable = false,
                ),
            )
            return
        }
        val enabledTools = AgentToolRunAdmission.freeze(admittedToolSettings)
        if (finishCancelledAdmission(current)) return

        val requestedSkillGeneration = request.skillCatalogGeneration
        val skillCatalogResult = if (requestedSkillGeneration == null) {
            skillStore.loadCatalog()
        } else {
            skillStore.readCatalogGeneration(requestedSkillGeneration).mapCatching { catalog ->
                requireNotNull(catalog) {
                    "Frozen Skill catalog generation is unavailable"
                }
            }
        }
        val skillCatalog = skillCatalogResult.getOrElse {
            emit(
                current,
                AiEvent.Failed(
                    request.requestId,
                    request.runGeneration,
                    HarnessErrorCode.INTERNAL_FAILURE,
                    retryable = false,
                ),
            )
            return
        }
        if (finishCancelledAdmission(current)) return
        runCatching {
            AgentSkillRunAdmission.requireConsistent(request, skillCatalog)
        }.getOrElse {
            emit(
                current,
                AiEvent.Failed(
                    request.requestId,
                    request.runGeneration,
                    HarnessErrorCode.INTERNAL_FAILURE,
                    retryable = false,
                ),
            )
            return
        }
        if (finishCancelledAdmission(current)) return

        val handle = runCatching {
            val requestMode = if (ProviderConnectionTestProtocol.isProbe(request)) {
                BrainRequestMode.CONNECTIVITY_TEST
            } else {
                BrainRequestMode.NORMAL
            }
            engine.start(
                BrainRunSpec(
                    harnessRequest = request,
                    provider = config.profile,
                    credential = config.credential,
                    skillCatalog = skillCatalog.definitions.map { it.toSummary() },
                    skillCatalogGeneration = skillCatalog.generation,
                    enabledTools = enabledTools,
                    recallFrame = if (AgentToolId.MEMORY_SEARCH in enabledTools) {
                        assembleRecallFrame(request)
                    } else {
                        AgentRecallFrame.EMPTY
                    },
                    traceSink = { trace -> recordTrace(current, trace) },
                ),
                sink = { event -> emit(current, event) },
                requestMode = requestMode,
            )
        }.getOrElse {
            emit(
                current,
                AiEvent.Failed(
                    request.requestId,
                    request.runGeneration,
                    HarnessErrorCode.INTERNAL_FAILURE,
                ),
            )
            return
        }
        val keep = synchronized(activeLock) {
            active === current && current.retentionGate.install(handle)
        }
        if (keep && !handle.isTerminal) {
            scheduleTicker(current)
        } else {
            handle.cancel(HarnessCancelReason.CALLER_REQUESTED)
        }
    }

    private fun handleCancel(message: Message) {
        val (requestId, generation, reason) = runCatching {
            BrainMessageCodec.decodeCancel(message.data)
        }.getOrNull() ?: return
        val identity = requestId to generation
        val current = synchronized(activeLock) {
            active?.takeIf { it.identity == identity }?.also {
                active = null
                it.admissionCancellation = reason
                cancelTickerLocked(it)
                cancelVisibleFlushLocked(it)
                it.ipcEvents.clear()
            }
        } ?: return
        current.retentionGate.currentHandle()?.cancel(reason)
        finishDurableRun(null)
    }

    private fun handleAttach(message: Message) {
        val identity = runCatching { BrainMessageCodec.decodeIdentity(message.data) }.getOrNull()
            ?: return
        val reply = message.replyTo ?: return
        val replay = synchronized(activeLock) {
            active?.takeIf { it.identity == identity }?.let { current ->
                if (reply !in current.replies && current.replies.size >= MAX_RUN_SUBSCRIBERS) {
                    current.replies.remove(current.replies.first())
                }
                current.replies += reply
                cancelVisibleFlushLocked(current)
                current.ipcEvents.clear()
                outboundDeliveries.removeAll { it.run === current }
                current.replay.snapshot()
            }
        }
        val attached = replay != null
        try {
            reply.send(
                Message.obtain(null, BrainMessageProtocol.ATTACH_RESULT).apply {
                    data = BrainMessageCodec.encodeAttachResult(
                        requestId = identity.first,
                        generation = identity.second,
                        attached = attached,
                    )
                },
            )
        } catch (_: RemoteException) {
            synchronized(activeLock) {
                active?.takeIf { it.identity == identity }?.replies?.remove(reply)
            }
            return
        }
        if (replay.isNullOrEmpty()) return
        val schedule = synchronized(activeLock) {
            active?.takeIf { it.identity == identity && reply in it.replies }
                ?.let {
                    outboundDeliveries.enqueue(
                        OutboundDelivery(it, replay, recipients = listOf(reply)),
                    )
                }
                ?: false
        }
        scheduleOutboundDrain(schedule)
    }

    /**
     * Returns true when this admission lost authority before a Brain handle was installed.
     *
     * The request was already durably begun, so the cancellation is retained exactly once even
     * though it is no longer eligible for a Binder callback.
     */
    private fun finishCancelledAdmission(current: ActiveRun): Boolean {
        val reason = synchronized(activeLock) {
            val lostAuthority = active !== current || current.admissionCancellation != null
            if (!lostAuthority || current.admissionTerminalRecorded) {
                null
            } else {
                current.admissionTerminalRecorded = true
                current.admissionCancellation ?: HarnessCancelReason.CALLER_REQUESTED
            }
        } ?: return false
        runCatching {
            current.recorder?.let { recorder ->
                recordPublicEvent(
                    recorder,
                    AiEvent.Cancelled(
                        current.identity.first,
                        current.identity.second,
                        reason,
                    ),
                )
            }
        }
        return true
    }

    private fun emit(expectedRun: ActiveRun, event: AiEvent) {
        if ((event.requestId to event.runGeneration) != expectedRun.identity) return
        val retained = expectedRun.recorder?.let { recorder ->
            runCatching { recordPublicEvent(recorder, event) }.isSuccess
        } ?: false
        if (!retained) {
            expectedRun.retentionGate.markFailed()?.let { handle ->
                mainHandler.post { handle.cancel(HarnessCancelReason.BRAIN_DIED) }
            }
        }
        synchronized(activeLock) {
            expectedRun.replay.accept(event)
        }
        val terminal = event.isTerminal
        if (terminal) {
            runCatching { durableRunStore.complete(event) }
        } else {
            updateDurableNotification(event)
        }

        if (event is AiEvent.PreviewDelta || event is AiEvent.DescriptionDelta) {
            synchronized(activeLock) {
                if (active !== expectedRun) return@synchronized
                val thresholdReached = expectedRun.ipcEvents.append(event)
                when {
                    thresholdReached && !expectedRun.ipcFlushUrgent -> {
                        cancelVisibleFlushLocked(expectedRun)
                        scheduleVisibleFlushLocked(expectedRun, delayMillis = 0L)
                    }
                    !expectedRun.ipcFlushScheduled -> {
                        scheduleVisibleFlushLocked(
                            expectedRun,
                            delayMillis = IPC_FRAME_INTERVAL_MS,
                        )
                    }
                }
            }
            return
        }

        val scheduleDrain = synchronized(activeLock) {
            if (active !== expectedRun) return@synchronized false
            cancelVisibleFlushLocked(expectedRun)
            val outbound = expectedRun.ipcEvents.drainBefore(event)
            // A terminal event revokes the run before any cross-process callback.
            // Synchronous engine completion and late provider callbacks therefore
            // cannot race a newly-started request back into authority.
            if (terminal) {
                active = null
                cancelTickerLocked(expectedRun)
            }
            enqueueDeliveryLocked(expectedRun, outbound)
        }
        scheduleOutboundDrain(scheduleDrain)
        if (terminal) mainHandler.post { finishDurableRun(event) }
    }

    private fun promoteDurableRun() {
        durableRunPromoted = true
        ensureNotificationChannel()
        val notification = runningNotification("Agent 正在准备任务…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                RUNNING_NOTIFICATION_ID,
                notification,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                } else {
                    0
                },
            )
        } else {
            startForeground(RUNNING_NOTIFICATION_ID, notification)
        }
        val manager = getSystemService(PowerManager::class.java)
        releaseWakeLock()
        wakeLock = manager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "$packageName:sense-agent-run",
        ).apply {
            setReferenceCounted(false)
            acquire(MAX_WAKE_LOCK_MS)
        }
    }

    private fun stopDurableRunFromNotification(identity: Pair<String, Long>) {
        val current = synchronized(activeLock) {
            if (active != null && active?.identity != identity) return
            active?.also {
                it.admissionCancellation = HarnessCancelReason.CALLER_REQUESTED
            }
        }
        if (current == null) {
            finishDurableRun(null)
            return
        }
        val handle = current.retentionGate.currentHandle()
        if (handle != null) {
            handle.cancel(HarnessCancelReason.CALLER_REQUESTED)
        } else {
            synchronized(activeLock) {
                current.admissionTerminalRecorded = true
            }
            emit(
                current,
                AiEvent.Cancelled(
                    current.identity.first,
                    current.identity.second,
                    HarnessCancelReason.CALLER_REQUESTED,
                ),
            )
        }
    }

    private fun finishDurableRun(event: AiEvent?) {
        if (!durableRunPromoted) return
        if (event != null && promotedIdentity != (event.requestId to event.runGeneration)) return
        durableRunPromoted = false
        promotedIdentity = null
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        val completedText = when (event) {
            is AiEvent.FinalAnswer -> event.text.lineSequence().firstOrNull().orEmpty().take(120)
            is AiEvent.FinalPatch -> "编辑提案已经准备好"
            is AiEvent.Failed -> "任务结束，可打开 Agent 查看详情"
            is AiEvent.Cancelled, null -> "任务已停止"
            else -> "任务结束"
        }
        if (
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            ensureNotificationChannel()
            getSystemService(NotificationManager::class.java).notify(
                COMPLETED_NOTIFICATION_ID,
                completedNotification(completedText),
            )
        }
        stopSelf()
    }

    private fun updateDurableNotification(event: AiEvent) {
        val status = when (event) {
            is AiEvent.Started -> "Agent 正在理解任务…"
            is AiEvent.Status -> event.label.replace('_', ' ')
            is AiEvent.AgentProgress -> event.title
            else -> null
        }?.take(120) ?: return
        mainHandler.post {
            if (!durableRunPromoted || promotedIdentity != (event.requestId to event.runGeneration)) return@post
            getSystemService(NotificationManager::class.java).notify(
                RUNNING_NOTIFICATION_ID,
                runningNotification(status),
            )
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf(PowerManager.WakeLock::isHeld)?.release()
        wakeLock = null
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                "Sense Agent",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Agent 后台任务、终端和浏览器运行状态"
            },
        )
    }

    private fun runningNotification(status: String): Notification =
        Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(applicationInfo.icon)
            .setContentTitle("Sense Agent 正在运行")
            .setContentText(status)
            .setContentIntent(openHubPendingIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "停止",
                    PendingIntent.getService(
                        this,
                        2,
                        Intent(this, SenseAiBrainService::class.java)
                            .setAction(ACTION_STOP_DURABLE_RUN)
                            .setData(android.net.Uri.Builder().scheme("sense-stop").authority("run")
                                .appendPath(promotedIdentity?.first.orEmpty()).appendPath(promotedIdentity?.second.toString()).build())
                            .putExtra("requestId", promotedIdentity?.first)
                            .putExtra("generation", promotedIdentity?.second ?: -1L),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                ).build(),
            )
            .build()

    private fun completedNotification(status: String): Notification =
        Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(applicationInfo.icon)
            .setContentTitle("Sense Agent")
            .setContentText(status)
            .setContentIntent(openHubPendingIntent())
            .setAutoCancel(true)
            .build()

    private fun openHubPendingIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        1,
        Intent().setClassName(packageName, AGENT_HUB_ACTIVITY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun recordTrace(expectedRun: ActiveRun, trace: BrainTraceEvent) {
        require((trace.requestId to trace.runGeneration) == expectedRun.identity)
        val recorder = checkNotNull(expectedRun.recorder) {
            "Agent trace arrived before its complete-history recorder"
        }
        when (trace) {
            is BrainTraceEvent.ProviderInput -> recorder.recordProviderInput(
                rawBytes = trace.body.toByteArray(StandardCharsets.UTF_8),
                attributes = mapOf(
                    "attempt" to trace.attempt.toString(),
                    "endpoint" to trace.endpoint,
                ),
            )
            is BrainTraceEvent.ProviderOutput -> recorder.recordProviderOutput(
                rawBytes = trace.bytes,
                contentType = "application/octet-stream",
                attributes = mapOf("attempt" to trace.attempt.toString()),
            )
            is BrainTraceEvent.ProviderOpened -> recorder.recordPrivateEvent(
                eventType = "provider_opened",
                rawBytes = buildString {
                    append("attempt=").append(trace.attempt)
                    append('\n').append("status_code=").append(trace.statusCode)
                    append('\n').append("content_type=").append(trace.contentType.orEmpty())
                }.toByteArray(StandardCharsets.UTF_8),
                attributes = mapOf("attempt" to trace.attempt.toString()),
            )
            is BrainTraceEvent.ProviderCompleted -> {
                recorder.recordPrivateEvent(
                    eventType = "provider_completed",
                    rawBytes = "attempt=${trace.attempt}".toByteArray(StandardCharsets.UTF_8),
                    attributes = mapOf("attempt" to trace.attempt.toString()),
                )
                recorder.flush()
            }
            is BrainTraceEvent.ProviderFailed -> {
                recorder.recordPrivateEvent(
                    eventType = "provider_failed",
                    rawBytes = buildString {
                        append("attempt=").append(trace.attempt)
                        append('\n').append("kind=").append(trace.kind.name)
                        append('\n').append("status_code=").append(trace.statusCode)
                        append('\n').append("message=").append(trace.message)
                    }.toByteArray(StandardCharsets.UTF_8),
                    attributes = mapOf("attempt" to trace.attempt.toString()),
                )
                recorder.flush()
            }
            is BrainTraceEvent.ToolCall -> {
                recorder.recordPrivateEvent(
                    eventType = "tool_assistant_context",
                    rawBytes = buildString {
                        append(trace.privateReasoning)
                        append("\n--- assistant content ---\n")
                        append(trace.assistantContent)
                    }.toByteArray(StandardCharsets.UTF_8),
                    attributes = mapOf(
                        "tool_call_id" to trace.callId,
                        "tool_name" to trace.toolName,
                    ),
                )
                recorder.recordToolCall(
                    toolCallId = trace.callId,
                    toolName = trace.toolName,
                    arguments = trace.arguments,
                )
            }
            is BrainTraceEvent.ToolResult -> {
                val raw = recorder.recordToolResult(
                    toolCallId = trace.callId,
                    toolName = trace.toolName,
                    result = trace.content,
                    isError = trace.isError,
                )
                recorder.recordExperienceEvent(
                    type = AgentExperienceEventType.TOOL_OBSERVATION,
                    summary = buildString {
                        append(trace.toolName).append(if (trace.isError) " failed: " else " result: ")
                        append(trace.content.take(MAX_EXPERIENCE_SUMMARY_CHARS))
                    },
                    sourceRecordSequences = listOf(raw.sequence),
                    facts = mapOf(
                        "tool_name" to trace.toolName,
                        "is_error" to trace.isError.toString(),
                    ),
                )
            }
        }
    }

    private fun recordPublicEvent(
        recorder: AgentRunRecorder,
        event: AiEvent,
    ) {
        val raw = recorder.record(event)
        val experience = when (event) {
            is AiEvent.FinalAnswer -> Triple(
                AgentExperienceEventType.RUN_COMPLETED,
                event.text.take(MAX_EXPERIENCE_SUMMARY_CHARS),
                mapOf("outcome" to "answer"),
            )
            is AiEvent.FinalPatch -> Triple(
                AgentExperienceEventType.RUN_COMPLETED,
                (event.patch.operation.text ?: "Editor patch completed")
                    .take(MAX_EXPERIENCE_SUMMARY_CHARS),
                mapOf("outcome" to "patch"),
            )
            is AiEvent.Failed -> Triple(
                AgentExperienceEventType.RUN_FAILED,
                "Agent run failed: ${event.code.name}",
                mapOf("error_code" to event.code.name, "retryable" to event.retryable.toString()),
            )
            is AiEvent.Cancelled -> Triple(
                AgentExperienceEventType.RUN_CANCELLED,
                "Agent run cancelled: ${event.reason.name}",
                mapOf("reason" to event.reason.name),
            )
            else -> null
        }
        experience?.let { (type, summary, facts) ->
            recorder.recordExperienceEvent(
                type = type,
                summary = summary,
                sourceRecordSequences = listOf(raw.sequence),
                facts = facts,
            )
        }
    }

    private fun assembleRecallFrame(request: io.github.ethanbird.senseime.ai.protocol.HarnessRequestV1): AgentRecallFrame {
        if (ProviderConnectionTestProtocol.isProbe(request)) return AgentRecallFrame.EMPTY
        val query = latestRecallQuery(request)
        if (query.isBlank()) return AgentRecallFrame.EMPTY
        val page = runCatching {
            memorySource.searchPage(
                query = query,
                maxResults = AgentRecallFrame.MAX_EVIDENCE,
                excludeRequestId = request.requestId,
                excludeRunGeneration = request.runGeneration,
            )
        }.getOrNull() ?: return AgentRecallFrame.EMPTY
        val evidence = page.hits.mapNotNull { hit ->
            val text = hit.text.trim().take(AgentRecallEvidence.MAX_TEXT_CHARS)
            if (text.isBlank()) null else AgentRecallEvidence(
                recordId = hit.id.take(256),
                text = text,
                source = hit.source.take(256),
                channel = hit.channel.take(64).ifBlank { "session_evidence" },
                evidenceRecordIds = hit.evidenceRecordIds.take(8).map { it.take(256) },
            )
        }.take(AgentRecallFrame.MAX_EVIDENCE)
        if (evidence.isEmpty()) return AgentRecallFrame.EMPTY
        return AgentRecallFrame(
            query = query,
            evidence = evidence,
            coverage = AgentRecallCoverage(
                scannedRecords = page.coverage.scannedRecords,
                scannedBytes = page.coverage.scannedBytes,
                truncated = page.coverage.truncated,
                channels = page.coverage.channels,
            ),
        )
    }

    private fun latestRecallQuery(request: io.github.ethanbird.senseime.ai.protocol.HarnessRequestV1): String {
        val snapshot = request.snapshot
        val selected = snapshot.selection?.takeIf { it.start < it.end }?.let { selection ->
            val localStart = selection.start - snapshot.textStartOffset
            val localEnd = selection.end - snapshot.textStartOffset
            if (localStart >= 0 && localEnd <= snapshot.text.length) {
                snapshot.text.substring(localStart, localEnd)
            } else {
                null
            }
        }
        val source = selected ?: snapshot.text.let { text ->
            val marker = "\nUSER: "
            val lastUser = text.lastIndexOf(marker)
            if (lastUser >= 0) text.substring(lastUser + marker.length) else text
        }
        val compact = source.trim().takeLast(AgentRecallFrame.MAX_QUERY_CHARS)
        return compact.takeIf { value -> value.any(Character::isLetterOrDigit) }.orEmpty()
    }

    /**
     * Runs only on [mainHandler]. Every provider thread first enters the
     * serial delivery queue, so a terminal event can never overtake a frame
     * flush that already drained visible text.
     */
    private fun sendEventsNow(delivery: OutboundDelivery) {
        val current = delivery.run
        val replies = delivery.recipients ?: synchronized(activeLock) {
            current.replies.toList()
        }
        if (replies.isEmpty()) return
        val outboundEvents = delivery.events.flatMap { event ->
            if (event is AiEvent.PreviewDelta) {
                BrainIpcTextChunker.chunk(event.text).map { chunk -> event.copy(text = chunk) }
            } else {
                listOf(event)
            }
        }
        replies.forEach { reply ->
            try {
                outboundEvents.forEach { outboundEvent ->
                    reply.send(
                        Message.obtain(null, BrainMessageProtocol.EVENT).apply {
                            data = BrainMessageCodec.encodeEvent(outboundEvent)
                        },
                    )
                }
            } catch (_: RemoteException) {
                val cancelEphemeral = synchronized(activeLock) {
                    current.replies.remove(reply)
                    if (current.replies.isEmpty()) {
                        cancelVisibleFlushLocked(current)
                        current.ipcEvents.clear()
                        if (active === current && !durableRunPromoted) {
                            active = null
                            cancelTickerLocked(current)
                            true
                        } else {
                            false
                        }
                    } else {
                        false
                    }
                }
                if (cancelEphemeral) {
                    current.retentionGate.currentHandle()
                        ?.cancel(HarnessCancelReason.BRAIN_DIED)
                }
            }
        }
        if (synchronized(activeLock) { current.replies.isEmpty() }) {
            outboundDeliveries.removeAll { it.run === current }
        }
    }

    /**
     * Installs a timer owned by one exact [ActiveRun].
     *
     * Provider callbacks may terminate an old run on a worker thread while the
     * main thread is starting a new run. Keeping the Runnable on the run object
     * prevents an old terminal path from removing or rescheduling the new
     * run's timer.
     */
    private fun scheduleTicker(current: ActiveRun) {
        lateinit var callback: Runnable
        callback = Runnable {
            val handle = synchronized(activeLock) {
                if (
                    active !== current ||
                    !current.ticker.owns(callback)
                ) {
                    return@Runnable
                }
                current.retentionGate.currentHandle()
            }
            handle?.tick()
            val reschedule = synchronized(activeLock) {
                active === current &&
                    current.ticker.owns(callback) &&
                    current.retentionGate.currentHandle()?.isTerminal != true
            }
            if (reschedule) {
                mainHandler.postDelayed(callback, TICK_INTERVAL_MS)
            } else {
                synchronized(activeLock) {
                    current.ticker.clearIfOwned(callback)
                }
            }
        }
        val installed = synchronized(activeLock) {
            if (active !== current) {
                false
            } else {
                current.ticker.install(callback)
            }
        }
        if (installed) {
            mainHandler.postDelayed(callback, TICK_INTERVAL_MS)
        }
    }

    /**
     * Must be called while [activeLock] is held.
     */
    private fun cancelTickerLocked(current: ActiveRun) {
        current.ticker.clear()?.let(mainHandler::removeCallbacks)
    }

    private fun scheduleVisibleFlushLocked(
        current: ActiveRun,
        delayMillis: Long,
    ) {
        check(!current.ipcFlushScheduled)
        lateinit var callback: Runnable
        callback = Runnable { flushVisibleEvents(current, callback) }
        current.ipcFlushScheduled = true
        current.ipcFlushUrgent = delayMillis == 0L
        current.ipcFlushRunnable = callback
        if (delayMillis == 0L) {
            mainHandler.post(callback)
        } else {
            mainHandler.postDelayed(callback, delayMillis)
        }
    }

    private fun cancelVisibleFlushLocked(current: ActiveRun) {
        current.ipcFlushRunnable?.let(mainHandler::removeCallbacks)
        current.ipcFlushRunnable = null
        current.ipcFlushScheduled = false
        current.ipcFlushUrgent = false
    }

    private fun flushVisibleEvents(
        expectedRun: ActiveRun,
        expectedCallback: Runnable,
    ) {
        val scheduleDrain = synchronized(activeLock) {
            if (
                active !== expectedRun ||
                expectedRun.ipcFlushRunnable !== expectedCallback
            ) {
                return@synchronized false
            }
            expectedRun.ipcFlushRunnable = null
            expectedRun.ipcFlushScheduled = false
            expectedRun.ipcFlushUrgent = false
            enqueueDeliveryLocked(expectedRun, expectedRun.ipcEvents.drain())
        }
        scheduleOutboundDrain(scheduleDrain)
    }

    /**
     * Must be called while [activeLock] is held. This is the ordering boundary
     * shared by the timer and terminal-event paths.
     */
    private fun enqueueDeliveryLocked(
        current: ActiveRun,
        events: List<AiEvent>,
    ): Boolean {
        if (events.isEmpty() || current.replies.isEmpty()) return false
        return outboundDeliveries.enqueue(OutboundDelivery(current, events))
    }

    private fun scheduleOutboundDrain(required: Boolean) {
        if (required) mainHandler.post(deliverOutboundEvents)
    }

    private inner class IncomingHandler : Handler(Looper.getMainLooper()) {
        override fun handleMessage(message: Message) {
            when (message.what) {
                BrainMessageProtocol.START -> handleStart(message)
                BrainMessageProtocol.CANCEL -> handleCancel(message)
                BrainMessageProtocol.ATTACH -> handleAttach(message)
                else -> super.handleMessage(message)
            }
        }
    }

    private class ActiveRun(
        val identity: Pair<String, Long>,
        initialReply: Messenger,
        val replay: BrainRunReplay = BrainRunReplay(identity.first, identity.second),
        @Volatile var recorder: AgentRunRecorder? = null,
        val retentionGate: BrainRetentionFailureGate = BrainRetentionFailureGate(),
        val ticker: BrainRunTickerSlot = BrainRunTickerSlot(),
        val ipcEvents: BrainIpcEventBatcher = BrainIpcEventBatcher(),
        var ipcFlushScheduled: Boolean = false,
        var ipcFlushUrgent: Boolean = false,
        var ipcFlushRunnable: Runnable? = null,
        var admissionCancellation: HarnessCancelReason? = null,
        var admissionTerminalRecorded: Boolean = false,
    ) {
        val replies = linkedSetOf(initialReply)
    }

    private data class StartAdmission(
        val run: ActiveRun,
        val request: io.github.ethanbird.senseime.ai.protocol.HarnessRequestV1,
    )

    private data class OutboundDelivery(
        val run: ActiveRun,
        val events: List<AiEvent>,
        val recipients: List<Messenger>? = null,
    )

    companion object {
        const val ACTION_PROMOTE_DURABLE_RUN =
            "io.github.ethanbird.senseime.action.PROMOTE_AGENT_RUN"
        const val ACTION_STOP_DURABLE_RUN =
            "io.github.ethanbird.senseime.action.STOP_AGENT_RUN"
        @Volatile private var localReader: SenseAiBrainService? = null

        fun readEvidence(id: String, offset: Long, deliver: (Result<String>) -> Unit) {
            val service = localReader
            PROCESS_ADMISSION_EXECUTOR.execute {
                val result = runCatching {
                    check(service != null && service === localReader)
                    requireNotNull(service.memorySource.readEvidence(id, offset))
                }
                Handler(Looper.getMainLooper()).post { deliver(result) }
            }
        }

        /** Same-process settings reader. History stays with the sole journal owner in :brain. */
        fun readLocalMemory(
            channel: String, cursor: String?, query: String,
            deliver: (Result<AgentMemorySearchPage>) -> Unit,
        ) {
            val service = localReader
            PROCESS_ADMISSION_EXECUTOR.execute {
                val result = runCatching {
                    check(service != null && localReader === service)
                    if (channel == "session_evidence" || channel == "experience_event") checkNotNull(service.journal)
                    if (query.isNotBlank()) service.memorySource.searchPage(query, 20, null, null)
                    else service.memorySource.browsePage(
                        io.github.ethanbird.senseime.brain.api.AgentToolArguments.MemorySearch(
                            maxResults = 12, channel = channel, cursor = cursor,
                        ), null, null,
                    )
                }
                Handler(Looper.getMainLooper()).post { deliver(result) }
            }
        }

        private const val AGENT_HISTORY_DIRECTORY = "agent-history"
        private const val AGENT_HUB_ACTIVITY =
            "io.github.ethanbird.senseime.AgentHubActivity"
        private const val NOTIFICATION_CHANNEL_ID = "sense-agent-runtime"
        private const val RUNNING_NOTIFICATION_ID = 2407
        private const val COMPLETED_NOTIFICATION_ID = 2408
        private const val MAX_WAKE_LOCK_MS = 10 * 60 * 1_000L
        private const val TICK_INTERVAL_MS = 100L
        private const val IPC_FRAME_INTERVAL_MS = 16L
        private const val MAX_RUN_SUBSCRIBERS = 4
        private const val MAX_EXPERIENCE_SUMMARY_CHARS = 1_500
        private val PROCESS_ADMISSION_EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "sense-brain-admission").apply { isDaemon = true }
        }
    }
}
