package dev.errnolink.tsuzuki.ui.settings

import eu.kanade.tachiyomi.extension.model.InstallStep
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull

internal suspend fun Flow<InstallStep>.installResult(onStep: (InstallStep) -> Unit): InstallStep {
    return firstOrNull { step ->
        onStep(step)
        step.isCompleted()
    } ?: InstallStep.Error
}

suspend fun <T> retrying(
    delaysMs: List<Long>,
    isFailure: (T) -> Boolean,
    attempt: suspend () -> T,
): T {
    var result = attempt()
    for (delayMs in delaysMs) {
        if (!isFailure(result)) return result
        delay(delayMs)
        result = attempt()
    }
    return result
}
