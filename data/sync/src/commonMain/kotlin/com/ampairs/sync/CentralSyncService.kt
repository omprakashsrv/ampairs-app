package com.ampairs.sync

import co.touchlab.kermit.Logger
import com.ampairs.common.di.AppScope
import com.ampairs.sync.db.SyncPersistStatus
import com.ampairs.sync.db.SyncStateDao
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import kotlin.time.Clock

private val log = Logger.withTag("CentralSyncService")

// Push-failure backoff bounds: first retry after 30s, doubling up to a 30-minute ceiling.
private const val PUSH_RETRY_BASE_MS = 30_000L
private const val PUSH_RETRY_MAX_MS = 1_800_000L

/**
 * Central coordinator for all offline-first background sync.
 *
 * Design principles:
 * - Sync state is persisted in Room so pending work survives process death.
 * - ViewModels never call APIs directly — they emit SyncEvents.
 * - Pushes: entities entering PENDING_PUSH after a local write are synced automatically; on
 *   startup/reconnect persisted pending states are replayed (push → pull per entity).
 * - Pulls are driven two ways: (1) live backend WebSocket events via [onBackendEvent], and
 *   (2) checkpoint reconciliation via [reconcileCheckpoints] on connect / reconnect / hourly,
 *   which pulls only entities the server has advanced past (in dependency order).
 */
@Inject
@SingleIn(AppScope::class)
class CentralSyncService {
    // Resolved lazily on first sync event — avoids forcing database creation during workspace switch.
    @Volatile
    private var delegatesResolver: () -> Map<SyncEntity, SyncDelegate> = { emptyMap() }
    @Volatile
    private var resolvedDelegates: Map<SyncEntity, SyncDelegate>? = null

    fun setDelegates(resolver: () -> Map<SyncEntity, SyncDelegate>) {
        delegatesResolver = resolver
        resolvedDelegates = null
    }

    private val delegates: Map<SyncEntity, SyncDelegate>
        get() = resolvedDelegates ?: delegatesResolver().also { resolvedDelegates = it }
    private val _syncStates = MutableStateFlow<Map<SyncEntity, EntitySyncState>>(emptyMap())
    val syncStates: StateFlow<Map<SyncEntity, EntitySyncState>> = _syncStates.asStateFlow()

    private val _syncLogs = MutableStateFlow<List<SyncLogEntry>>(emptyList())
    val syncLogs: StateFlow<List<SyncLogEntry>> = _syncLogs.asStateFlow()

    private val eventChannel = Channel<SyncEvent>(capacity = Channel.BUFFERED)

    // Per-entity mutexes so concurrent pushes/pulls serialize instead of the second being dropped.
    private val pushMutexes = SyncEntity.entries.associateWith { Mutex() }
    private val pullMutexes = SyncEntity.entries.associateWith { Mutex() }

    // Per-entity push-failure backoff. A push that keeps failing (e.g. the server rejecting every
    // invoice with a 409) must NOT be re-attempted on every observer fire / dependent re-trigger —
    // that produces an endless tight loop hammering the server. After a failure we set the earliest
    // wall-clock millis the entity may be pushed again (exponential: 30s, 60s, 2m, … capped at 30m).
    // Cleared on success and on reconnect (so "retry on reconnect" stays immediate). Pulls are never
    // backed off (they generally succeed and overwrite nothing local-unsynced).
    private val nextPushRetryAt = mutableMapOf<SyncEntity, Long>()
    private val pushFailureCount = mutableMapOf<SyncEntity, Int>()

    // The server checkpoint (ISO-8601 max updatedAt) each entity was last pulled up to this session.
    // Lets repeated bootstraps (hourly / reconnect) skip entities the server hasn't advanced past.
    // Both sides come from the checkpoint endpoint, so the string comparison is exact. Reset in stop().
    private val lastPulledCheckpoints = mutableMapOf<SyncEntity, String>()
    private val reconcileMutex = Mutex()

    private var scope: CoroutineScope? = null
    private var dao: SyncStateDao? = null

    // region — Lifecycle

    /**
     * Must be called after workspace selection with the workspace's [SyncStateDao] (sourced from
     * the consolidated workspace database in the main app, or the standalone sync-state database
     * in the storefront apps). Restores persisted states, then kicks off pending syncs and event
     * processing.
     */
    fun start(syncDao: SyncStateDao) {
        stop() // clean up any prior session

        val newScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        scope = newScope

        dao = syncDao

        newScope.launch {
            initializeStates()
            processEvents()
        }

        // Replay persisted pending states — push first so local unsynced data reaches the
        // server before we overwrite anything with a pull (e.g. after process death).
        newScope.launch { processPendingStates() }

        val resolver = delegatesResolver
        newScope.launch { requestInterruptedPushes(resolver, syncDao) }

        // Reactively observe SyncStateEntity — fire one push trigger per push *request*. Pulls are
        // driven by WebSocket events, checkpoint reconciliation, and the one-shot
        // processPendingStates() above for process-death recovery.
        // A request is the entity plus its updatedAt, which only markPendingPush() advances: a write
        // made during a push triggers another push, while a failed push does not re-trigger itself.
        newScope.launch {
            var previousRequests = emptySet<Pair<SyncEntity, Long>>()
            syncDao.observeAll()
                .map { rows ->
                    rows.filter { it.statusName == SyncPersistStatus.PENDING_PUSH }
                        .map { it.entityName to it.updatedAt }
                        .toSet()
                }
                .collect { requests ->
                    val newlyPending = (requests - previousRequests).map { (entity, _) -> entity }
                    previousRequests = requests
                    if (newlyPending.isNotEmpty()) {
                        log.d { "Observer fired (new pending push): ${newlyPending.map { it.name }}" }
                        newlyPending.forEach { entity -> emit(SyncEvent.TriggerPush(entity)) }
                    }
                }
        }

        log.i { "Started" }
    }

    /**
     * Called by EventSyncBridge when the WebSocket connection is (re)established.
     * Flushes pending pushes first so local unsynced data reaches the server before
     * any pull overwrites it. Also replays persisted PENDING_PULL states (process-death recovery).
     * Checkpoint reconciliation ([reconcileCheckpoints]) is triggered separately by EventSyncBridge.
     */
    fun onConnectionRestored() {
        // A reconnect is a fresh chance — clear push backoff so pending pushes retry immediately.
        nextPushRetryAt.clear()
        pushFailureCount.clear()
        scope?.launch {
            log.i { "WebSocket reconnected — flushing pending states (push → pull per entity)" }
            processPendingStates()
        }
    }

    /** Must be called on workspace exit / logout. */
    fun stop() {
        scope?.cancel()
        scope = null
        dao = null
        _syncStates.value = emptyMap()
        _syncLogs.value = emptyList()
        lastPulledCheckpoints.clear()
        nextPushRetryAt.clear()
        pushFailureCount.clear()
        log.i { "Stopped" }
    }

    // endregion

    // region — Public API for ViewModels and EventSyncBridge

    /**
     * Emit a sync event. Non-suspending so ViewModels can call from any context.
     * Drops silently if the service is not started (scope is null).
     */
    fun emit(event: SyncEvent) {
        scope?.launch { eventChannel.send(event) }
    }

    /**
     * Mark an entity as needing a server push (called after a local write).
     * Persists the state so it survives process death; the observer in [start] then triggers the push.
     */
    fun markPendingPush(entity: SyncEntity) {
        updateState(entity) { it.copy(status = SyncStatus.PendingPush()) }
        scope?.launch { dao?.markPendingPush(entity, Clock.System.now().toEpochMilliseconds()) }
    }

    /**
     * Mark an entity as needing a server pull and trigger it.
     * Used when a backend signal indicates this entity changed.
     */
    fun markPendingPull(entity: SyncEntity) {
        updateAndPersistStatus(entity, SyncStatus.PendingPull)
        emit(SyncEvent.TriggerPull(entity))
    }

    /**
     * Bootstrap reconciliation. Called on workspace connect, on reconnect, and on the hourly timer
     * with the server's `max(updatedAt)` per entity (ISO-8601 string, or null when the entity has
     * no rows). For each entity whose server checkpoint is ahead of what was last pulled this
     * session, schedules a pull. Pulls run in dependency order (parents before dependents).
     */
    fun reconcileCheckpoints(serverCheckpoints: Map<SyncEntity, String?>) {
        val currentScope = scope ?: return
        currentScope.launch {
            // Serialize reconciles (connect + reconnect + hourly can overlap) so the skip decisions
            // and the lastPulledCheckpoints map stay consistent.
            reconcileMutex.withLock {
                val laggards = mutableSetOf<SyncEntity>()
                for (entity in delegates.keys) {
                    val server = serverCheckpoints[entity]
                    if (server.isNullOrBlank()) continue // no server data → never pull
                    val pulled = lastPulledCheckpoints[entity]
                    // Skip when the server hasn't advanced past what we already pulled this session.
                    // Both values come from the checkpoint endpoint, so the ISO-8601 compare is exact.
                    if (pulled == null || server > pulled) {
                        laggards.add(entity)
                    }
                }

                if (laggards.isEmpty()) {
                    log.i { "Bootstrap reconcile: all entities in sync" }
                    return@withLock
                }
                log.i { "Bootstrap reconcile: pulling ${laggards.map { it.name }}" }
                laggards.forEach { entity ->
                    updateState(entity) { it.copy(status = SyncStatus.PendingPull) }
                    persistPersistStatus(entity, SyncPersistStatus.PENDING_PULL)
                }
                pullEntities(laggards, serverCheckpoints)
            }
        }
    }

    /**
     * Called by EventSyncBridge when a backend WebSocket event arrives.
     * Routes to the matching SyncDelegate after marking state as PENDING_PULL.
     *
     * [lastUpdatedAt] is the slim signal's change watermark (ISO-8601, diagnostic). We always pull
     * on a live signal — the incremental pull returns only new rows, and the safe skip-when-in-sync
     * comparison lives in the bootstrap reconcile (which compares same-source watermarks). The live
     * signal's time is the server's emit time, not the entity's updatedAt, so it is not used to skip.
     */
    fun onBackendEvent(
        entityType: String,
        entityId: String,
        eventType: String,
        lastUpdatedAt: String? = null,
    ) {
        val entity = SyncEntity.fromEntityType(entityType) ?: run {
            log.d { "Ignoring unknown entityType: $entityType" }
            return
        }
        log.d { "Backend event ${entity.name} (watermark=$lastUpdatedAt) — scheduling pull" }
        updateAndPersistStatus(entity, SyncStatus.PendingPull)
        emit(SyncEvent.BackendEventReceived(entityType, entityId, eventType))
    }

    /** Observe the live sync state for a specific entity. */
    fun observeEntity(entity: SyncEntity): Flow<EntitySyncState?> =
        _syncStates.map { it[entity] }

    // endregion

    // region — Initialization & pending state processing

    private suspend fun initializeStates() {
        val currentDao = dao ?: return
        val persisted = currentDao.getAll()
        val initialMap = persisted.associate { row ->
            row.entityName to EntitySyncState(
                entity = row.entityName,
                status = SyncStatus.from(row.statusName, row.pendingCount),
                lastSyncedAt = row.lastSyncedAt,
                errorMessage = row.errorMessage,
            )
        }
        _syncStates.value = initialMap
        log.i { "States restored: ${initialMap.map { "${it.key.name}=${it.value.status::class.simpleName}" }}" }
    }

    // endregion

    // region — Pending state processing

    /**
     * Replays persisted pending states on startup or reconnect.
     * For each entity that has pending work, push runs before pull so that local unsynced
     * data reaches the server before a pull could overwrite it. Different entities run
     * concurrently; push → pull ordering is enforced within each entity's coroutine.
     */
    private suspend fun processPendingStates() {
        val currentDao = dao ?: return
        val pending = currentDao.getPending()
        if (pending.isEmpty()) return

        val pushEntities = pending
            .filter { it.statusName == SyncPersistStatus.PENDING_PUSH }
            .map { it.entityName }.toSet()
        val pullEntities = pending
            .filter { it.statusName == SyncPersistStatus.PENDING_PULL }
            .map { it.entityName }.toSet()

        log.d { "Replaying pending states — push: ${pushEntities.map { it.name }}, pull: ${pullEntities.map { it.name }}" }

        (pushEntities + pullEntities).forEach { entity ->
            scope?.launch {
                if (entity in pushEntities) executePush(entity)
                if (entity in pullEntities) executePull(entity)
            }
        }
    }

    /**
     * Requests a push for entities whose last push was cut off without leaving a PENDING_PUSH behind.
     * Takes the session's own [resolver] and [syncDao], so a workspace switch can't mix two workspaces.
     */
    private suspend fun requestInterruptedPushes(
        resolver: () -> Map<SyncEntity, SyncDelegate>,
        syncDao: SyncStateDao,
    ) {
        try {
            resolver().forEach { (entity, delegate) ->
                if (delegate.hasInterruptedPush() && syncDao.pendingPushRequest(entity) == null) {
                    log.i { "${entity.name} has an interrupted push — requesting a new one" }
                    syncDao.markPendingPush(entity, Clock.System.now().toEpochMilliseconds())
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.w(e) { "Could not check for interrupted pushes" }
        }
    }

    // endregion


    // region — Event processing loop

    private suspend fun processEvents() {
        for (event in eventChannel) {
            when (event) {
                is SyncEvent.TriggerPull -> scope?.launch { executePull(event.entity) }
                is SyncEvent.TriggerPush -> scope?.launch { executePush(event.entity) }
                is SyncEvent.TriggerFullSync -> {
                    val targets = if (event.entity != null) listOf(event.entity) else delegates.keys.toList()
                    // Manual/explicit sync — clear any push backoff so the user can force a retry now.
                    targets.forEach { entity ->
                        nextPushRetryAt.remove(entity)
                        pushFailureCount.remove(entity)
                    }
                    targets.forEach { entity ->
                        // Push local changes first, then pull — so local edits reach the server
                        // before the pull, and the pull never races ahead of an unpushed change.
                        scope?.launch {
                            executePush(entity)
                            executePull(entity)
                        }
                    }
                }
                is SyncEvent.BackendEventReceived -> {
                    val entity = SyncEntity.fromEntityType(event.entityType) ?: continue
                    scope?.launch { executeBackendEvent(entity, event.entityId, event.eventType) }
                }
                SyncEvent.WorkspaceSwitched -> { /* handled by stop()/start() */ }
            }
        }
    }

    // endregion

    // region — Sync execution

    private suspend fun executePull(entity: SyncEntity): Boolean {
        val delegate = delegates[entity] ?: return false
        return pullMutexes[entity]?.withLock {
            updateState(entity) { it.copy(status = SyncStatus.Syncing) }
            appendLog(SyncLogEntry(Clock.System.now().toEpochMilliseconds(), entity, SyncLogEntry.Direction.PULL, SyncLogEntry.Outcome.STARTED, "Pull started"))
            val result = runCatching { delegate.pullFromServer() }.fold(
                onSuccess = { it },
                onFailure = { SyncResult.Failure(it) },
            )
            applyPullResult(entity, result)
            result is SyncResult.Success
        } ?: false
    }

    /**
     * Pull a batch of entities in dependency order. Entities whose in-batch dependencies are all
     * satisfied are pulled together in a wave; the next wave starts only after the current one
     * completes. If a dependency's pull fails, its dependents are held (left PENDING_PULL) and
     * retried on the next reconcile cycle (reconnect / hourly).
     *
     * On a successful pull the entity's target server checkpoint is recorded so the next bootstrap
     * can skip it while the server stays at that checkpoint.
     */
    private suspend fun pullEntities(entities: Set<SyncEntity>, checkpoints: Map<SyncEntity, String?>) {
        val pending = entities.filter { delegates[it] != null }.toMutableSet()
        val failed = mutableSetOf<SyncEntity>()
        while (pending.isNotEmpty()) {
            val wave = pending.filter { e ->
                delegates[e]?.dependsOn?.none { dep -> dep in pending || dep in failed } ?: false
            }
            if (wave.isEmpty()) {
                log.w { "Holding ${pending.map { it.name }} — dependencies unavailable or failed" }
                break
            }
            val results = coroutineScope {
                wave.map { e -> async { e to executePull(e) } }.awaitAll()
            }
            results.forEach { (e, ok) ->
                pending.remove(e)
                if (ok) {
                    checkpoints[e]?.let { lastPulledCheckpoints[e] = it }
                } else {
                    failed.add(e)
                }
            }
        }
    }

    /**
     * Push an entity after its push-dependencies, in dependency-safe order. Returns true when this
     * entity's push (and every dependency it needed) succeeded and nothing is left to push; false when
     * it was deferred because a parent had not yet reached the server, or when a local write arrived
     * during the push (that write is pushed next, by the observer in [start]).
     *
     * Two properties make cross-resource pushes correct and stop the retry storm:
     *
     * 1. **Per-run memoization** ([attempted]): the push DAG is a diamond — `allocation → invoice`
     *    AND `allocation → voucher → invoice → order`, and `party_balance → (almost) everything`.
     *    Without memoization a single trigger re-walks and re-pushes the same parent many times; if
     *    that parent batch is doomed (parent not yet acked) it fails on every pass — the observed
     *    "same batch retried ~6× in ~150ms". Memoizing per top-level invocation pushes each entity at
     *    most once per run.
     *
     * 2. **Defer-on-unsynced-parent**: a dependency push that does not fully succeed means the parent
     *    is not on the server yet, so pushing the child would hit `fk_invoice_order_ref` (409) /
     *    "voucher not found" (404). We DEFER the child instead — leave it PENDING_PUSH (no hard
     *    failure, no DB write, so the reactive observer does not re-fire) and return false so its own
     *    dependents defer too. When the parent later pushes successfully we re-trigger the child.
     */
    private suspend fun executePush(
        entity: SyncEntity,
        attempted: MutableMap<SyncEntity, Boolean> = mutableMapOf(),
        isTopLevel: Boolean = true,
    ): Boolean {
        attempted[entity]?.let { return it }
        // No delegate for this entity (not installed) — treat as a satisfied dependency, don't block.
        val delegate = delegates[entity] ?: run { attempted[entity] = true; return true }

        // Backoff: if this entity's push failed recently, don't re-attempt it (or walk its deps) yet.
        // Returns false so dependents defer, exactly as a real failure would — but with no network
        // call and no DB write, so it neither hammers the server nor re-arms the reactive observer.
        nextPushRetryAt[entity]?.let { retryAt ->
            if (Clock.System.now().toEpochMilliseconds() < retryAt) {
                attempted[entity] = false
                return false
            }
        }

        // Push dependencies first; if any could not fully sync, defer this entity.
        for (dep in delegate.pushDependencies) {
            if (!executePush(dep, attempted, isTopLevel = false)) {
                deferPush(entity, dep)
                attempted[entity] = false
                return false
            }
        }

        val succeeded = pushMutexes[entity]?.withLock {
            // Re-check the backoff INSIDE the lock. Many triggers (observer, processPendingStates,
            // dependent re-triggers, reconcile) can clear the outer check at the same instant while
            // the map is still empty, then queue on this mutex. Without this re-check they'd drain
            // through one-by-one, each re-hitting the server (the "retries every ~1.6s" symptom).
            nextPushRetryAt[entity]?.let { retryAt ->
                if (Clock.System.now().toEpochMilliseconds() < retryAt) return@withLock false
            }
            // Read before the delegate reads its rows: a write after this point makes a newer request.
            val request = dao?.pendingPushRequest(entity)
            updateState(entity) { it.copy(status = SyncStatus.Syncing) }
            appendLog(SyncLogEntry(Clock.System.now().toEpochMilliseconds(), entity, SyncLogEntry.Direction.PUSH, SyncLogEntry.Outcome.STARTED, "Push started"))
            val result = runCatching { delegate.pushPendingToServer() }.fold(
                onSuccess = { it },
                onFailure = { SyncResult.Failure(it) },
            )
            updatePushBackoff(entity, failed = result is SyncResult.Failure)
            applyPushResult(entity, result, request)
        } ?: false
        attempted[entity] = succeeded

        // A parent just reached the server — re-attempt any still-pending entity that was waiting on
        // it, so a deferred child retries as soon as its parent syncs (not only on the next reconnect).
        //
        // Only fire this from a TOP-LEVEL push. A dependency pushed *inside* another entity's run
        // (isTopLevel = false) must NOT re-trigger its dependents: doing so creates an endless storm
        // when any dependent is permanently blocked (e.g. INVOICE failing a 409 keeps PARTY_BALANCE
        // PendingPush, so every dependency push success re-triggers it → re-walk → repeat with no
        // delay). The dependent is still picked up: it is retried when its parent is pushed at top
        // level (its own pending trigger) or on the next reconnect/full-sync.
        if (succeeded && isTopLevel) {
            pushDependentsOf(entity).forEach { dependent ->
                val status = _syncStates.value[dependent]?.status
                // The in-memory status shows only the latest sync, which may have been a pull.
                val waiting = status is SyncStatus.PendingPush || status is SyncStatus.Failed ||
                    dao?.pendingPushRequest(dependent) != null
                if (waiting) {
                    emit(SyncEvent.TriggerPush(dependent))
                }
            }
        }
        return succeeded
    }

    /**
     * Arm/clear the failure backoff so a permanently-failing push can't be retried in a tight loop.
     * Runs before the push lock is released, so a queued push sees it.
     */
    private fun updatePushBackoff(entity: SyncEntity, failed: Boolean) {
        if (!failed) {
            pushFailureCount.remove(entity)
            nextPushRetryAt.remove(entity)
            return
        }
        val attempts = (pushFailureCount[entity] ?: 0) + 1
        pushFailureCount[entity] = attempts
        val delayMs = minOf(PUSH_RETRY_BASE_MS shl minOf(attempts - 1, 6), PUSH_RETRY_MAX_MS)
        nextPushRetryAt[entity] = Clock.System.now().toEpochMilliseconds() + delayMs
        log.d { "${entity.name} push failed (attempt $attempts) — backing off ${delayMs / 1000}s" }
    }

    /** Entities that declare [entity] among their push dependencies (reverse edges of the push DAG). */
    private fun pushDependentsOf(entity: SyncEntity): List<SyncEntity> =
        delegates.filterValues { entity in it.pushDependencies }.keys.toList()

    /**
     * Mark [entity] as waiting on an unsynced parent. The DB row stays PENDING_PUSH (we never cleared
     * it), so nothing is persisted and the reactive observer does not re-fire — this is what stops the
     * retry storm. Only the in-memory status is refreshed so the UI keeps showing "pending".
     */
    private fun deferPush(entity: SyncEntity, blockedBy: SyncEntity) {
        updateState(entity) { state ->
            val count = (state.status as? SyncStatus.PendingPush)?.count ?: 0
            state.copy(status = SyncStatus.PendingPush(count))
        }
        log.d { "Deferring ${entity.name} push — ${blockedBy.name} not synced yet; will retry after it syncs" }
    }

    private suspend fun executeBackendEvent(entity: SyncEntity, entityId: String, eventType: String) {
        val delegate = delegates[entity] ?: return
        val result = runCatching { delegate.handleBackendEvent(entityId, eventType) }.fold(
            onSuccess = { it },
            onFailure = { SyncResult.Failure(it) },
        )
        applyPullResult(entity, result)
    }

    /** @return true when the push succeeded and no local write arrived while it ran. */
    private suspend fun applyPushResult(entity: SyncEntity, result: SyncResult, request: Long?): Boolean {
        val now = Clock.System.now().toEpochMilliseconds()
        if (result is SyncResult.Failure) {
            // Persist as pending so it retries on next reconnect
            recordFailure(entity, result, now, SyncLogEntry.Direction.PUSH, SyncPersistStatus.PENDING_PUSH)
            return false
        }
        val complete = dao?.completePush(entity, request, now) ?: true
        recordSuccess(entity, result as SyncResult.Success, now, SyncLogEntry.Direction.PUSH, pushPending = !complete)
        return complete
    }

    private suspend fun applyPullResult(entity: SyncEntity, result: SyncResult) {
        val now = Clock.System.now().toEpochMilliseconds()
        if (result is SyncResult.Failure) {
            // Persist as pending so it retries on next reconnect
            recordFailure(entity, result, now, SyncLogEntry.Direction.PULL, SyncPersistStatus.PENDING_PULL)
            return
        }
        persistStatus(entity, SyncStatus.Idle, now)
        // A pull doesn't send anything, so a push that was pending still is.
        val pushPending = dao?.pendingPushRequest(entity) != null
        recordSuccess(entity, result as SyncResult.Success, now, SyncLogEntry.Direction.PULL, pushPending)
    }

    private fun recordSuccess(
        entity: SyncEntity,
        result: SyncResult.Success,
        now: Long,
        direction: SyncLogEntry.Direction,
        pushPending: Boolean,
    ) {
        val statusDirection =
            if (direction == SyncLogEntry.Direction.PULL) SyncStatus.Direction.PULL else SyncStatus.Direction.PUSH
        updateState(entity) {
            it.copy(
                status = if (pushPending) SyncStatus.PendingPush() else SyncStatus.Success(now, statusDirection),
                lastSyncedAt = now,
                errorMessage = null,
            )
        }
        appendLog(SyncLogEntry(now, entity, direction, SyncLogEntry.Outcome.SUCCESS, "Synced ${result.count} record(s)"))
        log.i { "${entity.name} sync success (count=${result.count})" }
    }

    private suspend fun recordFailure(
        entity: SyncEntity,
        result: SyncResult.Failure,
        now: Long,
        direction: SyncLogEntry.Direction,
        retryStatus: SyncPersistStatus,
    ) {
        val causeChain = generateSequence(result.error) { it.cause }
            .mapNotNull { it.message?.trim() }
            .distinct()
            .toList()
        val errorMsg = causeChain.firstOrNull() ?: "Unknown error"
        val detail = causeChain.drop(1).joinToString(" ← ").ifBlank { null }
        updateState(entity) { it.copy(status = SyncStatus.Failed(errorMsg), errorMessage = errorMsg) }
        persistPersistStatus(entity, retryStatus, errorMessage = errorMsg)
        appendLog(SyncLogEntry(now, entity, direction, SyncLogEntry.Outcome.FAILURE, errorMsg, detail = detail))
        log.w { "${entity.name} sync failed: $errorMsg${if (detail != null) " ← $detail" else ""}" }
    }

    // endregion

    // region — Log helpers

    private fun appendLog(entry: SyncLogEntry) {
        _syncLogs.update { current ->
            val nextId = (current.lastOrNull()?.id ?: 0L) + 1L
            val next = current + entry.copy(id = nextId)
            if (next.size > 50) next.drop(next.size - 50) else next
        }
    }

    // endregion

    // region — State helpers

    private fun updateState(entity: SyncEntity, transform: (EntitySyncState) -> EntitySyncState) {
        _syncStates.update { current ->
            val existing = current[entity] ?: EntitySyncState(entity)
            current + (entity to transform(existing))
        }
    }

    private fun updateAndPersistStatus(entity: SyncEntity, status: SyncStatus) {
        updateState(entity) { it.copy(status = status) }
        scope?.launch { persistStatus(entity, status) }
    }

    private suspend fun persistStatus(entity: SyncEntity, status: SyncStatus, lastSyncedAt: Long? = null) {
        val currentDao = dao ?: return
        val current = _syncStates.value[entity]
        // upsertStatus never touches lastSyncedAtIso — the pull checkpoint a delegate just wrote via
        // setLastSyncedAtIso() must survive the status-update that follows every sync, or the next
        // pull restarts from empty and re-fetches the whole table every cycle.
        currentDao.upsertStatus(
            entity = entity,
            status = SyncStatus.toPersistStatus(status),
            lastSyncedAt = lastSyncedAt ?: current?.lastSyncedAt,
            pendingCount = (status as? SyncStatus.PendingPush)?.count ?: 0,
            errorMessage = null,
            now = Clock.System.now().toEpochMilliseconds(),
        )
    }

    private suspend fun persistPersistStatus(entity: SyncEntity, status: SyncPersistStatus, errorMessage: String? = null) {
        val currentDao = dao ?: return
        val current = _syncStates.value[entity]
        currentDao.upsertStatus(
            entity = entity,
            status = status,
            lastSyncedAt = current?.lastSyncedAt,
            pendingCount = 0,
            errorMessage = errorMessage,
            now = Clock.System.now().toEpochMilliseconds(),
        )
    }

    // endregion
}
