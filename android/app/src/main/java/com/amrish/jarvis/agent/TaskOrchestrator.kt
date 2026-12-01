package com.amrish.jarvis.agent

/**
 * Deterministic executor for model-proposed plans. UI integration supplies the
 * confirmation and action callbacks; the model never executes actions directly.
 */
class TaskOrchestrator(
    private val executor: StepExecutor,
    private val verifier: StepVerifier
) {
    interface StepExecutor {
        suspend fun execute(step: PlannedStep): ExecutionResult
    }
    interface StepVerifier {
        suspend fun verify(step: PlannedStep, result: ExecutionResult): Boolean
    }
    data class ExecutionResult(val accepted: Boolean, val detail: String = "")
    data class RunResult(val completed: Int, val total: Int, val stoppedReason: String?)

    suspend fun run(
        plan: TaskPlan,
        confirm: suspend (PlannedStep, Int) -> Boolean,
        cancelled: () -> Boolean = { false }
    ): RunResult {
        var completed = 0
        plan.steps.forEachIndexed { index, step ->
            if (cancelled()) return RunResult(completed, plan.steps.size, "cancelled")
            if (step.requiresConfirmation && !confirm(step, index)) {
                return RunResult(completed, plan.steps.size, "user_declined")
            }
            val result = executor.execute(step)
            if (!result.accepted) {
                return RunResult(completed, plan.steps.size, result.detail.ifBlank { "execution_failed" })
            }
            if (!verifier.verify(step, result)) {
                return RunResult(completed, plan.steps.size, "verification_failed")
            }
            completed++
        }
        return RunResult(completed, plan.steps.size, null)
    }
}
