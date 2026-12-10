package com.aditya.houseledger.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

private fun glyph(name: String, path: String) = ImageVector.Builder(
    name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
).addPath(pathData = addPathNodes(path), fill = SolidColor(Color.Black)).build()

/** The few icons the app needs, as 24 dp paths, so no icon library is bundled. */
object Glyphs {
    val Home = glyph("Home", "M10,20v-6h4v6h5v-8h3L12,3 2,12h3v8z")
    val Insights = glyph("Insights", "M5,9h3v10H5z M10.5,5h3v14h-3z M16,13h3v6h-3z")
    val Budgets = glyph(
        "Budgets",
        "M21,18v1c0,1.1 -0.9,2 -2,2H5c-1.11,0 -2,-0.9 -2,-2V5c0,-1.1 0.89,-2 2,-2h14c1.1,0 2,0.9 2,2v1h-9c-1.11,0 -2,0.9 -2,2v8c0,1.1 0.89,2 2,2h9z M12,16h10V8H12z M16,13.5c-0.83,0 -1.5,-0.67 -1.5,-1.5s0.67,-1.5 1.5,-1.5 1.5,0.67 1.5,1.5 -0.67,1.5 -1.5,1.5z",
    )
    val More = glyph("More", "M3,18h18v-2H3z M3,13h18v-2H3z M3,6v2h18V6z")
    val Add = glyph("Add", "M19,13h-6v6h-2v-6H5v-2h6V5h2v6h6z")
    val Back = glyph("Back", "M20,11H7.83l5.59,-5.59L12,4l-8,8 8,8 1.41,-1.41L7.83,13H20z")
}
