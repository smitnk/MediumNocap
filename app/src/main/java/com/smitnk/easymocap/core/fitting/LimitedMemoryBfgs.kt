package com.smitnk.easymocap.core.fitting

import kotlin.math.abs
import kotlin.math.max

/**
 * Limited-memory BFGS with numerical derivatives and a bounded Wolfe line search.
 * The loss only evaluates the body skeleton, so no mesh is allocated per trial.
 */
internal object LimitedMemoryBfgs {
    fun minimize(
        values: DoubleArray,
        maxIterations: Int,
        initialStep: Double = 1.0,
        objective: (DoubleArray) -> Double
    ): Int {
        val history = ArrayDeque<Secant>()
        var loss = objective(values)
        var gradient = gradient(values, objective)
        var count = 0
        while (count < maxIterations && gradient.any { abs(it) > 1e-5 }) {
            val direction = searchDirection(gradient, history)
            val derivative = dot(gradient, direction)
            if (!derivative.isFinite() || derivative >= 0) break
            val trial = findStep(
                values, loss, derivative, direction,
                if (count == 0) initialStep else 1.0,
                objective
            ) ?: break
            val displacement = DoubleArray(values.size) { trial.values[it] - values[it] }
            val gradientChange = DoubleArray(values.size) { trial.gradient[it] - gradient[it] }
            val curvature = dot(displacement, gradientChange)
            if (curvature > 1e-12) {
                if (history.size == 7) history.removeFirst()
                history.addLast(Secant(displacement, gradientChange, curvature))
            }
            trial.values.copyInto(values)
            gradient = trial.gradient
            count++
            val decrease = loss - trial.loss
            loss = trial.loss
            if (decrease <= 1e-7 * max(1.0, abs(loss))) break
        }
        return count
    }

    private data class Secant(val step: DoubleArray, val grad: DoubleArray, val curvature: Double)
    private data class Trial(val values: DoubleArray, val loss: Double, val gradient: DoubleArray)

    private fun searchDirection(gradient: DoubleArray, history: ArrayDeque<Secant>): DoubleArray {
        val result = gradient.copyOf()
        val alpha = DoubleArray(history.size)
        for (index in history.indices.reversed()) {
            val entry = history[index]
            alpha[index] = dot(entry.step, result) / entry.curvature
            addScaled(result, entry.grad, -alpha[index])
        }
        history.lastOrNull()?.let { newest ->
            val scale = newest.curvature / dot(newest.grad, newest.grad)
            for (i in result.indices) result[i] *= scale
        }
        for (index in history.indices) {
            val entry = history[index]
            val beta = dot(entry.grad, result) / entry.curvature
            addScaled(result, entry.step, alpha[index] - beta)
        }
        for (i in result.indices) result[i] = -result[i]
        return result
    }

    private fun findStep(
        values: DoubleArray,
        loss: Double,
        derivative: Double,
        direction: DoubleArray,
        initialStep: Double,
        objective: (DoubleArray) -> Double
    ): Trial? {
        var step = initialStep.coerceIn(1e-5, 1.0)
        var lower = 0.0
        var upper = Double.POSITIVE_INFINITY
        var best: Trial? = null
        repeat(16) {
            val candidate = DoubleArray(values.size) { values[it] + step * direction[it] }
            val candidateLoss = objective(candidate)
            if (!candidateLoss.isFinite() || candidateLoss > loss + 1e-4 * step * derivative) {
                upper = step
            } else {
                val candidateGradient = gradient(candidate, objective)
                val slope = dot(candidateGradient, direction)
                val trial = Trial(candidate, candidateLoss, candidateGradient)
                if (candidateLoss < (best?.loss ?: Double.POSITIVE_INFINITY)) best = trial
                if (abs(slope) <= -0.9 * derivative) return trial
                if (slope > 0) upper = step else lower = step
            }
            step = if (upper.isFinite()) (lower + upper) / 2.0 else step * 2.0
            if (upper - lower < 1e-8) return best
        }
        return best
    }

    private fun gradient(values: DoubleArray, objective: (DoubleArray) -> Double): DoubleArray {
        val delta = 1e-3
        return DoubleArray(values.size) { index ->
            val old = values[index]
            values[index] = old + delta
            val plus = objective(values)
            values[index] = old - delta
            val minus = objective(values)
            values[index] = old
            (plus - minus) / (2.0 * delta)
        }
    }

    private fun dot(a: DoubleArray, b: DoubleArray): Double {
        var sum = 0.0
        for (i in a.indices) sum += a[i] * b[i]
        return sum
    }

    private fun addScaled(target: DoubleArray, value: DoubleArray, scale: Double) {
        for (i in target.indices) target[i] += scale * value[i]
    }
}
