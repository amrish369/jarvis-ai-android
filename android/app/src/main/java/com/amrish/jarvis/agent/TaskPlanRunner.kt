package com.amrish.jarvis.agent

/**
 * Human-in-the-loop plan runner. It never treats a dispatched tap/type/click as
 * proof of success: the user explicitly confirms the observed result before the
 * next step is allowed to proceed.
 */
class TaskPlanRunner(private val executor: AndroidStepExecutor) {
    data class Result(val completedSteps: Int, val totalSteps: Int, val stoppedBecause: String?)

    fun run(
        plan: TaskPlan,
        approve: (PlannedStep, Int, (Boolean) -> Unit) -> Unit,
        verifyWithUser: (PlannedStep, Int, (Boolean) -> Unit) -> Unit,
        finished: (Result) -> Unit
    ) {
        var completed = 0

        fun stepAt(index: Int) {
            if (index >= plan.steps.size) {
                finished(Result(completed, plan.steps.size, null))
                return
            }
            val step = plan.steps[index]

            fun executeApproved() {
                val accepted = runCatching { executor.execute(step) }.getOrDefault(false)
                if (!accepted) {
                    finished(Result(completed, plan.steps.size, "action_not_dispatched"))
                    return
                }
                verifyWithUser(step, index) { verified ->
                    if (!verified) {
                        finished(Result(completed, plan.steps.size, "user_could_not_verify_step"))
                    } else {
                        completed++
                        stepAt(index + 1)
                    }
                }
            }

            if (step.requiresConfirmation) {
                approve(step, index) { approved ->
                    if (approved) executeApproved()
                    else finished(Result(completed, plan.steps.size, "user_declined_step"))
                }
            } else executeApproved()
        }

        stepAt(0)
    }
}
