package gg.grounds.dialogue.core.internal

import gg.grounds.dialogue.core.definition.DialogueDefinition
import gg.grounds.dialogue.core.definition.DialogueDefinition.*
import gg.grounds.dialogue.core.port.ConditionProvider.ConditionResult
import gg.grounds.dialogue.core.runtime.DialogueView.*
import gg.grounds.dialogue.core.text.ResolvedText

/**
 * Immediate graph policy only; the driver owns provider calls, queue turns, visit guards, selection
 * retention, transitions, and publication. Inputs are read synchronously and never retained.
 */
internal object SessionGraphEvaluator {
    sealed interface BranchDecision {
        data class Enter(val target: String) : BranchDecision

        data class Continue(val nextCase: Int) : BranchDecision
    }

    fun conditionResult(
        condition: Condition,
        value: ConditionResult?,
        failed: Boolean,
    ): ConditionResult {
        var result = if (!failed && value != null) value else ConditionResult.UNAVAILABLE
        if (condition.negated() && result != ConditionResult.UNAVAILABLE)
            result =
                if (result == ConditionResult.TRUE) ConditionResult.FALSE else ConditionResult.TRUE
        return result
    }

    fun choiceView(choice: Choice, label: ResolvedText, result: ConditionResult): ChoiceView? =
        if (result == ConditionResult.FALSE) null
        else
            ChoiceView(
                choice.id,
                label.plain,
                if (result == ConditionResult.TRUE) Availability.AVAILABLE
                else Availability.UNAVAILABLE,
                if (result == ConditionResult.TRUE) "" else "CHOICE_UNAVAILABLE",
            )

    fun branchDecision(
        branch: Branch,
        caseIndex: Int,
        value: ConditionResult?,
        failed: Boolean,
    ): BranchDecision =
        if (failed || value == ConditionResult.UNAVAILABLE)
            BranchDecision.Enter(branch.unavailableTo())
        else if (value == ConditionResult.TRUE) BranchDecision.Enter(branch.cases()[caseIndex].to)
        else BranchDecision.Continue(caseIndex + 1)

    fun initialSelection(message: Message, offers: List<ChoiceView>): String? {
        message
            .choices()
            .firstOrNull { choice ->
                choice.defaultChoice &&
                    offers.any { it.id == choice.id && it.availability == Availability.AVAILABLE }
            }
            ?.let {
                return it.id
            }
        return offers.firstOrNull { it.availability == Availability.AVAILABLE }?.id
    }

    fun hint(
        message: Message,
        offers: List<ChoiceView>,
        definition: DialogueDefinition,
    ): HintPhase =
        if (offers.isEmpty()) {
            if (definition.nodes()[message.next()] is End) HintPhase.FINISH else HintPhase.CONTINUE
        } else HintPhase.CHOOSE
}
