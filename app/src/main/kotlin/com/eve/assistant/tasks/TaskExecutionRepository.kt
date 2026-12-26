package com.eve.assistant.tasks

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

interface TaskExecutionRepository {
    fun loadPlans(): List<TaskPlan>
    fun getPlan(planId: String): TaskPlan?
    fun upsertPlan(plan: TaskPlan)
    fun deletePlan(planId: String)
    fun clearAll()
}

class InMemoryTaskExecutionRepository : TaskExecutionRepository {
    private val plans = linkedMapOf<String, TaskPlan>()

    @Synchronized
    override fun loadPlans(): List<TaskPlan> =
        plans.values.sortedByDescending { it.updatedAtEpochMs }

    @Synchronized
    override fun getPlan(planId: String): TaskPlan? = plans[planId]

    @Synchronized
    override fun upsertPlan(plan: TaskPlan) {
        plans[plan.id] = plan
    }

    @Synchronized
    override fun deletePlan(planId: String) {
        plans.remove(planId)
    }

    @Synchronized
    override fun clearAll() {
        plans.clear()
    }
}

/**
 * Local SQLite persistence for interrupted task recovery across restarts.
 * Keeps all task state strictly on-device.
 */
class SqliteTaskExecutionRepository(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION),
    TaskExecutionRepository {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_PLANS (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                original_query TEXT NOT NULL,
                state TEXT NOT NULL,
                steps_json TEXT NOT NULL,
                clarification_question TEXT,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                completed_at INTEGER
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_task_updated ON $TABLE_PLANS(updated_at DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_PLANS")
        onCreate(db)
    }

    @Synchronized
    override fun loadPlans(): List<TaskPlan> {
        val result = mutableListOf<TaskPlan>()
        readableDatabase.query(TABLE_PLANS, null, null, null, null, null, "updated_at DESC").use { c ->
            val idIdx = c.getColumnIndexOrThrow("id")
            val titleIdx = c.getColumnIndexOrThrow("title")
            val queryIdx = c.getColumnIndexOrThrow("original_query")
            val stateIdx = c.getColumnIndexOrThrow("state")
            val stepsIdx = c.getColumnIndexOrThrow("steps_json")
            val clarIdx = c.getColumnIndexOrThrow("clarification_question")
            val createdIdx = c.getColumnIndexOrThrow("created_at")
            val updatedIdx = c.getColumnIndexOrThrow("updated_at")
            val completedIdx = c.getColumnIndexOrThrow("completed_at")
            while (c.moveToNext()) {
                val state = runCatching {
                    TaskExecutionState.valueOf(c.getString(stateIdx))
                }.getOrDefault(TaskExecutionState.FAILED)
                val steps = TaskPlanJsonCodec.decodeSteps(c.getString(stepsIdx))
                result.add(
                    TaskPlan(
                        id = c.getString(idIdx),
                        title = c.getString(titleIdx),
                        originalQuery = c.getString(queryIdx),
                        state = state,
                        steps = steps,
                        clarificationQuestion = if (c.isNull(clarIdx)) null else c.getString(clarIdx),
                        createdAtEpochMs = c.getLong(createdIdx),
                        updatedAtEpochMs = c.getLong(updatedIdx),
                        completedAtEpochMs = if (c.isNull(completedIdx)) null else c.getLong(completedIdx)
                    )
                )
            }
        }
        return result
    }

    @Synchronized
    override fun getPlan(planId: String): TaskPlan? =
        loadPlans().firstOrNull { it.id == planId }

    @Synchronized
    override fun upsertPlan(plan: TaskPlan) {
        val cv = ContentValues().apply {
            put("id", plan.id)
            put("title", plan.title)
            put("original_query", plan.originalQuery)
            put("state", plan.state.name)
            put("steps_json", TaskPlanJsonCodec.encodeSteps(plan.steps))
            if (plan.clarificationQuestion != null) put("clarification_question", plan.clarificationQuestion) else putNull("clarification_question")
            put("created_at", plan.createdAtEpochMs)
            put("updated_at", plan.updatedAtEpochMs)
            if (plan.completedAtEpochMs != null) put("completed_at", plan.completedAtEpochMs) else putNull("completed_at")
        }
        writableDatabase.insertWithOnConflict(TABLE_PLANS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    override fun deletePlan(planId: String) {
        writableDatabase.delete(TABLE_PLANS, "id = ?", arrayOf(planId))
    }

    @Synchronized
    override fun clearAll() {
        writableDatabase.delete(TABLE_PLANS, null, null)
        runCatching { writableDatabase.execSQL("VACUUM") }
    }

    companion object {
        private const val DB_NAME = "eve_task_orchestration.db"
        private const val DB_VERSION = 1
        private const val TABLE_PLANS = "task_plans"
    }
}

internal object TaskPlanJsonCodec {
    fun encodeSteps(steps: List<TaskStep>): String {
        val arr = JSONArray()
        for (step in steps) {
            val obj = JSONObject().apply {
                put("id", step.id)
                put("actionType", step.actionType)
                put("description", step.description)
                put("params", JSONObject(step.params))
                put("status", step.status.name)
                put("requiresConfirmation", step.requiresConfirmation)
                put("dependsOnStepIds", JSONArray(step.dependsOnStepIds))
                put("dependencyCondition", step.dependencyCondition.name)
                put("confirmationPrompt", step.confirmationPrompt ?: JSONObject.NULL)
                put("resultSummary", step.resultSummary ?: JSONObject.NULL)
                put("errorMessage", step.errorMessage ?: JSONObject.NULL)
                put("createdAtEpochMs", step.createdAtEpochMs)
                put("completedAtEpochMs", step.completedAtEpochMs ?: JSONObject.NULL)
            }
            arr.put(obj)
        }
        return arr.toString()
    }

    fun decodeSteps(rawJson: String): List<TaskStep> = runCatching {
        val arr = JSONArray(rawJson)
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val paramsObj = obj.optJSONObject("params")
                val params = buildMap<String, String> {
                    if (paramsObj != null) {
                        val keys = paramsObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            put(k, paramsObj.optString(k, ""))
                        }
                    }
                }
                val depsArr = obj.optJSONArray("dependsOnStepIds")
                val deps = buildList {
                    if (depsArr != null) {
                        for (d in 0 until depsArr.length()) {
                            add(depsArr.optString(d))
                        }
                    }
                }
                add(
                    TaskStep(
                        id = obj.getString("id"),
                        actionType = obj.getString("actionType"),
                        description = obj.optString("description", obj.getString("actionType")),
                        params = params,
                        status = runCatching { TaskStepStatus.valueOf(obj.getString("status")) }
                            .getOrDefault(TaskStepStatus.FAILED),
                        requiresConfirmation = obj.optBoolean("requiresConfirmation", false),
                        dependsOnStepIds = deps,
                        dependencyCondition = runCatching {
                            StepDependencyCondition.valueOf(obj.optString("dependencyCondition", "NONE"))
                        }.getOrDefault(StepDependencyCondition.NONE),
                        confirmationPrompt = obj.optString("confirmationPrompt", "").takeIf { it.isNotEmpty() && it != "null" },
                        resultSummary = obj.optString("resultSummary", "").takeIf { it.isNotEmpty() && it != "null" },
                        errorMessage = obj.optString("errorMessage", "").takeIf { it.isNotEmpty() && it != "null" },
                        createdAtEpochMs = obj.optLong("createdAtEpochMs", 0L),
                        completedAtEpochMs = if (obj.isNull("completedAtEpochMs")) null else obj.optLong("completedAtEpochMs")
                    )
                )
            }
        }
    }.getOrDefault(emptyList())
}
