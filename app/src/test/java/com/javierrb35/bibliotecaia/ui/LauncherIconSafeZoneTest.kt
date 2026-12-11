package com.javierrb35.bibliotecaia.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * El icono del escritorio es adaptativo: cada lanzador recorta la capa
 * delantera con su propia forma (círculo, squircle, lágrima...). Lo único
 * que se ve siempre es el círculo de radio 33 alrededor del centro (54,54)
 * del lienzo de 108. Si algún trazo sale de ahí, el icono aparece recortado.
 */
class LauncherIconSafeZoneTest {

    private val safeRadius = 33.0
    private val center = 54.0

    @Test
    fun launcherMarkFitsInsideAdaptiveIconSafeZone() {
        val file = listOf(
            File("src/main/res/drawable/ic_biblioteca_mark.xml"),
            File("app/src/main/res/drawable/ic_biblioteca_mark.xml"),
        ).first { it.exists() }
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(file)
        val ns = "http://schemas.android.com/apk/res/android"
        assertTrue(doc.documentElement.getAttributeNS(ns, "viewportWidth") == "108")
        val paths = doc.getElementsByTagName("path")
        assertTrue(paths.length > 0)
        for (i in 0 until paths.length) {
            val path = paths.item(i) as Element
            val data = path.getAttributeNS(ns, "pathData")
            val stroke = path.getAttributeNS(ns, "strokeWidth").toDoubleOrNull() ?: 0.0
            val farthest = samplePath(data).maxOf { (x, y) -> Math.hypot(x - center, y - center) } +
                stroke / 2
            assertTrue(
                "Un trazo llega a radio ${"%.2f".format(farthest)} (> $safeRadius): $data",
                farthest <= safeRadius,
            )
        }
    }

    /** Muestrea un pathData con órdenes absolutas M, L, Q y Z. */
    private fun samplePath(data: String): List<Pair<Double, Double>> {
        val tokens = Regex("[MLQZ]|-?[0-9]*\\.?[0-9]+").findAll(data).map { it.value }.toList()
        val points = mutableListOf<Pair<Double, Double>>()
        var cx = 0.0
        var cy = 0.0
        var i = 0
        var cmd = ""
        fun num() = tokens[i++].toDouble()
        while (i < tokens.size) {
            if (tokens[i][0].isLetter()) cmd = tokens[i++]
            when (cmd) {
                "M", "L" -> { cx = num(); cy = num(); points += cx to cy }
                "Q" -> {
                    val qx = num(); val qy = num(); val ex = num(); val ey = num()
                    for (s in 1..40) {
                        val t = s / 40.0
                        val u = 1 - t
                        points += (u * u * cx + 2 * u * t * qx + t * t * ex) to
                            (u * u * cy + 2 * u * t * qy + t * t * ey)
                    }
                    cx = ex; cy = ey
                }
                "Z" -> {}
                else -> error("Orden de path no admitida en la prueba: $cmd")
            }
        }
        return points
    }
}
