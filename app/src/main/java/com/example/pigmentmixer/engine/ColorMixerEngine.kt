package com.example.pigmentmixer.engine

import kotlin.math.*

data class Pigment(
    val id: String,
    val name: String,
    val r: Int,
    val g: Int,
    val b: Int,
    val strength: Double = 1.0
)

data class RecipeItem(
    val pigment: Pigment,
    val percentage: Double,
    val weightGrams: Double
)

data class MixResult(
    val recipe: List<RecipeItem>,
    val predictedRgb: Triple<Int, Int, Int>,
    val deltaE: Double
)

class ColorMixerEngine {

    fun calculateRecipe(
        pigments: List<Pigment>,
        targetRgb: Triple<Int, Int, Int>,
        totalWeightGrams: Double = 100.0
    ): MixResult {
        require(pigments.isNotEmpty()) { "Список пигментов не может быть пустым" }

        if (pigments.size == 1) {
            val p = pigments.first()
            val dE = calculateDeltaE(Triple(p.r, p.g, p.b), targetRgb)
            return MixResult(
                recipe = listOf(RecipeItem(p, 100.0, totalWeightGrams)),
                predictedRgb = Triple(p.r, p.g, p.b),
                deltaE = dE
            )
        }

        val pigmentsKS = pigments.map { rgbToKS(it.r, it.g, it.b) }
        val strengths = pigments.map { it.strength }
        val targetLab = rgbToLab(targetRgb.first, targetRgb.second, targetRgb.third)

        val objectiveFunction: (DoubleArray) -> Double = { weights ->
            val expWeights = weights.map { exp(it.coerceIn(-20.0, 20.0)) }
            val sumExp = expWeights.sum()
            val concentrations = expWeights.map { it / sumExp }

            val mixedRgb = mixColorsKS(pigmentsKS, strengths, concentrations)
            val mixedLab = rgbToLab(mixedRgb.first, mixedRgb.second, mixedRgb.third)

            val sparsityPenalty = concentrations.count { it > 0.01 } * 0.05
            deltaE76(mixedLab, targetLab) + sparsityPenalty
        }

        val bestRawWeights = nelderMead(
            dimension = pigments.size,
            maxIterations = 1500,
            func = objectiveFunction
        )

        val expWeights = bestRawWeights.map { exp(it.coerceIn(-20.0, 20.0)) }
        val sumExp = expWeights.sum()
        var concentrations = expWeights.map { it / sumExp }.toDoubleArray()

        concentrations = concentrations.map { if (it < 0.005) 0.0 else it }.toDoubleArray()
        val cleanSum = concentrations.sum()
        if (cleanSum > 0) {
            for (i in concentrations.indices) {
                concentrations[i] /= cleanSum
            }
        }

        val finalRgb = mixColorsKS(pigmentsKS, strengths, concentrations.toList())
        val finalDeltaE = calculateDeltaE(finalRgb, targetRgb)

        val recipeItems = pigments.mapIndexedNotNull { index, pigment ->
            val share = concentrations[index]
            if (share > 0.0001) {
                RecipeItem(
                    pigment = pigment,
                    percentage = (share * 10000).roundToInt() / 100.0,
                    weightGrams = (share * totalWeightGrams * 100).roundToInt() / 100.0
                )
            } else null
        }.sortedByDescending { it.percentage }

        return MixResult(
            recipe = recipeItems,
            predictedRgb = finalRgb,
            deltaE = (finalDeltaE * 100).roundToInt() / 100.0
        )
    }

    private fun mixColorsKS(
        pigmentsKS: List<DoubleArray>,
        strengths: List<Double>,
        concentrations: List<Double>
    ): Triple<Int, Int, Int> {
        var totalStrength = 0.0
        for (i in concentrations.indices) {
            totalStrength += concentrations[i] * strengths[i]
        }
        if (totalStrength <= 0.0) return Triple(255, 255, 255)

        val mixedKS = DoubleArray(3) { 0.0 }
        for (i in pigmentsKS.indices) {
            val effectiveShare = (concentrations[i] * strengths[i]) / totalStrength
            mixedKS[0] += effectiveShare * pigmentsKS[i][0]
            mixedKS[1] += effectiveShare * pigmentsKS[i][1]
            mixedKS[2] += effectiveShare * pigmentsKS[i][2]
        }

        return ksToRgb(mixedKS)
    }

    private fun rgbToKS(r: Int, g: Int, b: Int): DoubleArray {
        val linearRgb = doubleArrayOf(
            srgbToLinear(r / 255.0),
            srgbToLinear(g / 255.0),
            srgbToLinear(b / 255.0)
        )
        return DoubleArray(3) { channel ->
            val reflectance = linearRgb[channel].coerceIn(0.005, 0.995)
            (1.0 - reflectance).pow(2) / (2.0 * reflectance)
        }
    }

    private fun ksToRgb(ks: DoubleArray): Triple<Int, Int, Int> {
        val rgb = IntArray(3) { channel ->
            val valKS = ks[channel].coerceAtLeast(0.0)
            val reflectance = 1.0 + valKS - sqrt(valKS * valKS + 2.0 * valKS)
            val srgb = linearToSrgb(reflectance.coerceIn(0.0, 1.0))
            (srgb * 255.0).roundToInt().coerceIn(0, 255)
        }
        return Triple(rgb[0], rgb[1], rgb[2])
    }

    private fun srgbToLinear(c: Double): Double {
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun linearToSrgb(c: Double): Double {
        return if (c <= 0.0031308) 12.92 * c else 1.055 * c.pow(1.0 / 2.4) - 0.055
    }

    fun calculateDeltaE(rgb1: Triple<Int, Int, Int>, rgb2: Triple<Int, Int, Int>): Double {
        val lab1 = rgbToLab(rgb1.first, rgb1.second, rgb1.third)
        val lab2 = rgbToLab(rgb2.first, rgb2.second, rgb2.third)
        return deltaE76(lab1, lab2)
    }

    private fun deltaE76(lab1: DoubleArray, lab2: DoubleArray): Double {
        val dL = lab1[0] - lab2[0]
        val da = lab1[1] - lab2[1]
        val db = lab1[2] - lab2[2]
        return sqrt(dL * dL + da * da + db * db)
    }

    private fun rgbToLab(r: Int, g: Int, b: Int): DoubleArray {
        val lr = srgbToLinear(r / 255.0)
        val lg = srgbToLinear(g / 255.0)
        val lb = srgbToLinear(b / 255.0)

        var x = lr * 0.4124564 + lg * 0.3575761 + lb * 0.1804375
        var y = lr * 0.2126729 + lg * 0.7151522 + lb * 0.0721750
        var z = lr * 0.0193339 + lg * 0.1191920 + lb * 0.9503041

        x /= 0.95047
        y /= 1.00000
        z /= 1.08883

        fun f(t: Double): Double {
            return if (t > 0.008856) t.pow(1.0 / 3.0) else (7.787 * t) + (16.0 / 116.0)
        }

        val fx = f(x)
        val fy = f(y)
        val fz = f(z)

        val l = (116.0 * fy) - 16.0
        val a = 500.0 * (fx - fy)
        val bVal = 200.0 * (fy - fz)

        return doubleArrayOf(l, a, bVal)
    }

    private fun nelderMead(
        dimension: Int,
        maxIterations: Int,
        func: (DoubleArray) -> Double
    ): DoubleArray {
        val alpha = 1.0
        val gamma = 2.0
        val rho = 0.5
        val sigma = 0.5

        val simplex = Array(dimension + 1) { i ->
            DoubleArray(dimension) { j -> if (i == j + 1) 1.5 else 0.0 }
        }
        val values = DoubleArray(dimension + 1) { i -> func(simplex[i]) }

        for (iter in 0 until maxIterations) {
            val indices = values.indices.sortedBy { values[it] }
            val sortedSimplex = indices.map { simplex[it] }.toTypedArray()
            val sortedValues = indices.map { values[it] }.toDoubleArray()
            for (i in simplex.indices) {
                simplex[i] = sortedSimplex[i]
                values[i] = sortedValues[i]
            }

            if (values[0] < 0.05) break

            val centroid = DoubleArray(dimension) { j ->
                (0 until dimension).sumOf { i -> simplex[i][j] } / dimension
            }

            val reflected = DoubleArray(dimension) { j ->
                centroid[j] + alpha * (centroid[j] - simplex[dimension][j])
            }
            val reflectedValue = func(reflected)

            if (reflectedValue < values[0]) {
                val expanded = DoubleArray(dimension) { j ->
                    centroid[j] + gamma * (reflected[j] - centroid[j])
                }
                val expandedValue = func(expanded)
                if (expandedValue < reflectedValue) {
                    simplex[dimension] = expanded
                    values[dimension] = expandedValue
                } else {
                    simplex[dimension] = reflected
                    values[dimension] = reflectedValue
                }
            } else if (reflectedValue < values[dimension - 1]) {
                simplex[dimension] = reflected
                values[dimension] = reflectedValue
            } else {
                val contracted = DoubleArray(dimension) { j ->
                    centroid[j] + rho * (simplex[dimension][j] - centroid[j])
                }
                val contractedValue = func(contracted)
                if (contractedValue < values[dimension]) {
                    simplex[dimension] = contracted
                    values[dimension] = contractedValue
                } else {
                    for (i in 1..dimension) {
                        for (j in 0 until dimension) {
                            simplex[i][j] = simplex[0][j] + sigma * (simplex[i][j] - simplex[0][j])
                        }
                        values[i] = func(simplex[i])
                    }
                }
            }
        }
        val bestIndex = values.indices.minByOrNull { values[it] } ?: 0
        return simplex[bestIndex]
    }
}
