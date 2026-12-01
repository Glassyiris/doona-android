package dev.doona.android.testing

/** One way to show a subject: the window, the theme and the font scale. Qualifiers are width, height, night and density. */
class Variant(val name: String, val qualifiers: String, val fontScale: Float = 1f) {
    override fun toString() = name
}

private const val WINDOW = "zh-rTW-w%ddp-h%ddp-%s-xhdpi"

/** The phone at 412 × 915 dp in zh-TW: light and dark. */
val Light = Variant("light", WINDOW.format(412, 915, "notnight"))
val Dark = Variant("dark", WINDOW.format(412, 915, "night"))

/** A phone turned on its side: 915 × 412 dp, so short that every screen scrolls. */
val Landscape = Variant("landscape", WINDOW.format(915, 412, "notnight"))
