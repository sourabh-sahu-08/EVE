package com.eve.assistant.tasks

import android.content.Context
import com.eve.assistant.tools.ToolExecutor

/**
 * Process-scoped holder for [SqliteTaskExecutionRepository] and [TaskOrchestrator]
 * so voice interaction, the Tasks Dashboard, and privacy reset operate on the same state.
 */
object TaskOrchestratorProvider {

    @Volatile
    private var repository: SqliteTaskExecutionRepository? = null

    @Volatile
    private var orchestrator: TaskOrchestrator? = null

    fun getRepository(context: Context): SqliteTaskExecutionRepository {
        return repository ?: synchronized(this) {
            repository ?: SqliteTaskExecutionRepository(context.applicationContext).also { repository = it }
        }
    }

    fun getOrchestrator(context: Context, toolExecutor: ToolExecutor? = null): TaskOrchestrator {
        return orchestrator ?: synchronized(this) {
            orchestrator ?: TaskOrchestrator(
                repository = getRepository(context),
                toolExecutor = toolExecutor ?: ToolExecutor.createAndroidDefault(context.applicationContext)
            ).also { orchestrator = it }
        }
    }

    fun resetAll(context: Context) {
        synchronized(this) {
            orchestrator?.clearAll()
            getRepository(context).clearAll()
        }
    }
}
