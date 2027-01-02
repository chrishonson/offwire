package com.chrishonson.gemmavoice.model

private const val HTTP_OK_START = 200L
private const val HTTP_OK_END = 299L

/** A task a background download session already holds, reduced to what [DownloadReconciler] needs. */
data class SessionTask(
    val id: Long,
    val specId: String?,
    val active: Boolean,
    val bytesReceived: Long
)

/** The tasks to track as running downloads, by spec id, and the tasks to cancel. */
data class Reconciliation(
    val adopt: Map<String, SessionTask>,
    val cancel: List<SessionTask>
)

/**
 * The decisions a background download session needs after a relaunch, kept free of platform types so they can be
 * tested. A session outlives the process, so its tasks and finished files arrive with no memory of who started them.
 */
object DownloadReconciler {
    /** The spec a task downloads, from those tracked in memory or else from [catalog] by the task's spec id. */
    fun specFor(specId: String?, tracked: Map<String, ModelSpec>, catalog: List<ModelSpec>): ModelSpec? =
        specId?.let { id -> tracked[id] ?: catalog.firstOrNull { it.id == id } }

    /**
     * Keeps one active task per spec, the one already tracked or else the furthest along, so a relaunch never runs
     * two downloads of one file. Active tasks of unknown specs, and the extra copies, are cancelled.
     */
    fun reconcile(
        tasks: List<SessionTask>,
        catalog: List<ModelSpec>,
        trackedTaskIds: Map<String, Long>
    ): Reconciliation {
        val known = catalog.map { it.id }.toSet() + trackedTaskIds.keys
        val (recognised, unknown) = tasks.filter { it.active }.partition { it.specId in known }
        val keep = recognised.groupBy { requireNotNull(it.specId) }.mapValues { (id, group) ->
            group.firstOrNull { it.id == trackedTaskIds[id] } ?: group.maxBy { it.bytesReceived }
        }
        val kept = keep.values.map { it.id }.toSet()
        return Reconciliation(
            adopt = keep.filterKeys { it !in trackedTaskIds },
            cancel = unknown + recognised.filter { it.id !in kept }
        )
    }

    /** Why a response with [status] cannot be a model, or null when it can. */
    fun httpFailure(status: Long?): String? =
        if (status != null && status !in HTTP_OK_START..HTTP_OK_END) "Download failed with HTTP $status" else null

    /** Why a file stored for [spec] must be rejected, or null when it is the model. A rejected file is deleted. */
    fun storedFailure(spec: ModelSpec, stored: Boolean, storedBytes: Long?): String? = when {
        !stored -> "Could not store ${spec.fileName}"
        storedBytes != spec.sizeBytes -> "Downloaded $storedBytes bytes of ${spec.sizeBytes} for ${spec.fileName}"
        else -> null
    }
}
