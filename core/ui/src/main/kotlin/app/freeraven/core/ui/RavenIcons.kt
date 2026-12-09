package app.freeraven.core.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * FreeRaven's own stroke icon set (24×24 grid, round caps), drawn for the app.
 * Tinted by Icon(); one style everywhere.
 */
object RavenIcons {
    private fun icon(name: String, path: String, stroke: Float = 1.8f) = ImageVector.Builder(
        name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
    ).addPath(
        pathData = addPathNodes(path),
        fill = null,
        stroke = SolidColor(Color.White),
        strokeLineWidth = stroke,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
    ).build()

    // Tabs and navigation
    val Chat = icon("chat", "M4 6.5A2.5 2.5 0 0 1 6.5 4h11A2.5 2.5 0 0 1 20 6.5v7a2.5 2.5 0 0 1-2.5 2.5H10l-4.5 4v-4.2A2.5 2.5 0 0 1 4 13.5z")
    val Bots = icon("bots", "M12 8V4M7 8h10a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2v-7a2 2 0 0 1 2-2zM9.5 13v1M14.5 13v1")
    val Agents = icon("agents", "M12 3l8 4.5v9L12 21l-8-4.5v-9zM12 12l8-4.5M12 12v9M12 12L4 7.5")
    val Phone = icon("phone", "M8 3h8a1 1 0 0 1 1 1v16a1 1 0 0 1-1 1H8a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1zM11 18h2")
    val Settings = icon("gear", "M12 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6zM12 2.5v3M12 18.5v3M2.5 12h3M18.5 12h3M5.3 5.3l2.1 2.1M16.6 16.6l2.1 2.1M5.3 18.7l2.1-2.1M16.6 7.4l2.1-2.1")
    val Sliders = icon("sliders", "M4 7h10M18 7h2M4 17h2M10 17h10M14 5v4M6 15v4")
    val Back = icon("back", "M15 5l-7 7 7 7", 2.2f)
    val Right = icon("right", "M9 5l7 7-7 7", 2.2f)
    val Down = icon("down", "M6 9l6 6 6-6", 2.2f)
    val Search = icon("search", "M11 4a7 7 0 1 0 0 14 7 7 0 0 0 0-14zM20 20l-4-4")
    val Compose = icon("compose", "M12 4H6a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-6M18.5 3.5l2 2L13 13l-3 1 1-3z")
    val Power = icon("power", "M12 3v8M6.5 6.5a8 8 0 1 0 11 0", 2f)
    val More = icon("more", "M6 12h.01M12 12h.01M18 12h.01", 3.2f)

    // Actions
    val Plus = icon("plus", "M12 5v14M5 12h14", 2f)
    val Close = icon("x", "M6 6l12 12M18 6L6 18", 2f)
    val Check = icon("check", "M5 12.5l4.5 4.5L19 7", 2.2f)
    val Send = icon("up", "M12 19V5M6 11l6-6 6 6", 2.4f)
    val Stop = icon("stop", "M7 7h10v10H7z")
    val Mic = icon("mic", "M12 3a3 3 0 0 1 3 3v5a3 3 0 0 1-6 0V6a3 3 0 0 1 3-3zM6 11a6 6 0 0 0 12 0M12 17v4")
    val Copy = icon("copy", "M9 9h10v10H9zM5 15V5h10")
    val Share = icon("share", "M12 3v12M7.5 7.5L12 3l4.5 4.5M5 12v8h14v-8")
    val Speaker = icon("speaker", "M4 9h4l5-4v14l-5-4H4zM16.5 9a4 4 0 0 1 0 6M19 6.5a8 8 0 0 1 0 11")
    val Refresh = icon("refresh", "M20 11a8 8 0 1 0-2.3 5.7M20 4v7h-7")
    val Bulb = icon("bulb", "M9 18h6M10 21h4M12 3a6 6 0 0 0-3.6 10.8c.7.6 1.1 1.3 1.1 2.2h5c0-.9.4-1.6 1.1-2.2A6 6 0 0 0 12 3z")
    val Pin = icon("pin", "M9 3h6l-1 6 3 3H7l3-3zM12 12v9")
    val Archive = icon("archive", "M3.5 5h17v4h-17zM5 9v10h14V9M10 13h4")
    val Trash = icon("trash", "M5 7h14M10 7V4h4v3M7 7l1 13h8l1-13")
    val Edit = icon("edit", "M4 20h4L19 9l-4-4L4 16zM13.5 6.5l4 4")
    val Download = icon("dl", "M12 4v11M7 10.5l5 5 5-5M5 20h14")
    val Attach = icon("attach", "M20 11.5l-8 8a5 5 0 0 1-7-7l8.5-8.5a3.5 3.5 0 0 1 5 5L10 17.5a2 2 0 0 1-3-3L14.5 7")
    val Play = icon("play", "M7 4l13 8-13 8z")

    // Things
    val Raven = icon("raven", "M3 14c4-1 6-4 8-8 2 0 4 1 5 3l5 1-4 2c0 4-3 7-8 7H5l3-3c-2 0-4-1-5-2z")
    val Alarm = icon("alarm", "M12 9v4l2.5 1.5M12 21a8 8 0 1 0 0-16 8 8 0 0 0 0 16zM3 5.5L6 3M21 5.5L18 3")
    val Timer = icon("timer", "M10 2h4M12 14l3-3M12 22a8 8 0 1 0 0-16 8 8 0 0 0 0 16z")
    val Flash = icon("flash", "M13 2L5 14h6l-1 8 8-12h-6z")
    val Battery = icon("battery", "M3 8h15v8H3zM21 11v2M6 11v2")
    val Grid = icon("grid", "M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM14 14h6v6h-6z")
    val MapPin = icon("mappin", "M12 21s-7-6.2-7-12a7 7 0 0 1 14 0c0 5.8-7 12-7 12zM12 7a2 2 0 1 0 0 4 2 2 0 0 0 0-4z")
    val Person = icon("person", "M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM4 21c0-4 3.6-6 8-6s8 2 8 6")
    val People = icon("people", "M9 11a3.5 3.5 0 1 0 0-7 3.5 3.5 0 0 0 0 7zM2.5 20c0-3.5 3-5.5 6.5-5.5s6.5 2 6.5 5.5M16 4.5a3.5 3.5 0 0 1 0 6.5M18 14.5c2 .5 3.5 2.3 3.5 5")
    val Call = icon("call", "M5 4h4l2 5-2.5 1.5a11 11 0 0 0 5 5L15 13l5 2v4a2 2 0 0 1-2 2A16 16 0 0 1 3 6a2 2 0 0 1 2-2z")
    val Sms = icon("sms", "M4 6.5A2.5 2.5 0 0 1 6.5 4h11A2.5 2.5 0 0 1 20 6.5v7a2.5 2.5 0 0 1-2.5 2.5H10l-4.5 4v-4.2A2.5 2.5 0 0 1 4 13.5zM8.5 10h.01M12 10h.01M15.5 10h.01")
    val Calendar = icon("cal", "M4 6h16v14H4zM4 10h16M8 3v4M16 3v4")
    val CalendarAdd = icon("calplus", "M4 6h16v14H4zM4 10h16M8 3v4M16 3v4M12 13v5M9.5 15.5h5")
    val Location = icon("loc", "M3 11l18-8-8 18-2-8z")
    val Camera = icon("camera", "M4 8h3l2-3h6l2 3h3v11H4zM12 17a3.5 3.5 0 1 0 0-7 3.5 3.5 0 0 0 0 7z")
    val Folder = icon("folder", "M3 6h6l2 2h10v11H3z")
    val Bell = icon("bell", "M6 16v-5a6 6 0 0 1 12 0v5l2 2H4zM10 21h4")
    val Music = icon("music", "M9 18V5l11-2v13M9 18a3 3 0 1 1-6 0 3 3 0 0 1 6 0zM20 16a3 3 0 1 1-6 0 3 3 0 0 1 6 0z")
    val Image = icon("image", "M4 5h16v14H4zM4 16l5-5 4 4 3-3 4 4M15 9h.01")
    val Wifi = icon("wifi", "M2 9a15 15 0 0 1 20 0M5 12.5a10 10 0 0 1 14 0M8.5 16a5 5 0 0 1 7 0M12 19.5h.01")
    val Bluetooth = icon("bt", "M7 7l10 10-5 4V3l5 4L7 17")
    val Signal = icon("data", "M5 20v-4M10 20v-8M15 20V8M20 20V4")
    val Sun = icon("sun", "M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8zM12 2v2M12 20v2M2 12h2M20 12h2M5 5l1.5 1.5M17.5 17.5L19 19M5 19l1.5-1.5M17.5 6.5L19 5")
    val Moon = icon("moon", "M20 14.5A8 8 0 1 1 9.5 4a6.5 6.5 0 0 0 10.5 10.5z")
    val Box = icon("box", "M3 7l9-4 9 4v10l-9 4-9-4zM3 7l9 4 9-4M12 11v10")
    val Tap = icon("tap", "M9 11V5a2 2 0 0 1 4 0v6l4 1a2 2 0 0 1 1.5 2.3L17.5 20H10l-4-5 1.5-1.5L9 15")
    val Terminal = icon("term", "M4 5h16v14H4zM7.5 10l3 2-3 2M12.5 15h4")
    val Cloud = icon("cloud", "M7 18a4 4 0 0 1-.5-8A6 6 0 0 1 18 9a4.5 4.5 0 0 1-.5 9z")
    val Shield = icon("shield", "M12 3l8 3v6c0 5-3.5 8-8 9-4.5-1-8-4-8-9V6z")
    val Book = icon("book", "M4 5a2 2 0 0 1 2-2h13v16H6a2 2 0 0 0-2 2zM19 19v2H6")
    val Spark = icon("spark", "M12 3l2 6 6 2-6 2-2 6-2-6-6-2 6-2z")
    val Globe = icon("globe", "M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM3 12h18M12 3c2.5 2.5 3.5 6 3.5 9s-1 6.5-3.5 9c-2.5-2.5-3.5-6-3.5-9s1-6.5 3.5-9z")
    val Lock = icon("lock", "M6 11h12v10H6zM8.5 11V8a3.5 3.5 0 0 1 7 0v3")
    val Doc = icon("doc", "M6 3h9l4 4v14H6zM14 3v5h5M9 13h7M9 17h5")
    val Bug = icon("bug", "M8 9h8v6a4 4 0 0 1-8 0zM10 5l1 2M14 5l-1 2M4 12h4M16 12h4M5 18l3-1.5M19 18l-3-1.5")
    val Cpu = icon("cpu", "M7 7h10v10H7zM10 10h4v4h-4zM10 3v4M14 3v4M10 17v4M14 17v4M3 10h4M3 14h4M17 10h4M17 14h4")
    val Wave = icon("wave", "M4 10v4M8 6v12M12 9v6M16 4v16M20 10v4")
    val Info = icon("info", "M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM12 11v5M12 8h.01")
    val Warn = icon("warn", "M12 3.5l9.5 17h-19zM12 10v4.5M12 17.5h.01")
    val Clock = icon("clock", "M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM12 7v5l3 2")
    val Eye = icon("eye", "M2 12s4-7 10-7 10 7 10 7-4 7-10 7S2 12 2 12zM12 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6z")
    val Gauge = icon("gauge", "M12 14l4-4M4.5 18a9 9 0 1 1 15 0")
    val Calculator = icon("calc", "M6 3h12v18H6zM9 7h6M9 11h.01M12 11h.01M15 11h.01M9 15h.01M12 15h.01M15 15h.01")
    val Plane = icon("plane", "M10 13l-6-2 1.5-1.5L12 10l4-5a1.6 1.6 0 0 1 2.3 2.3l-5 4 .5 6.5L12 19l-2-6zM6 18l2-2")
    val Sunrise = icon("sunrise", "M12 3v4M5 9l1.5 1.5M19 9l-1.5 1.5M3 17h18M7 17a5 5 0 0 1 10 0M8 21h8")
    val Star = icon("star", "M12 3l2.7 5.6 6.1.9-4.4 4.3 1 6.1L12 17l-5.4 2.9 1-6.1L3.2 9.5l6.1-.9z")
    val Heart = icon("heart", "M12 20s-7.5-4.6-9-9.4C2 7 4.3 4 7.5 4c2 0 3.5 1.1 4.5 2.6C13 5.1 14.5 4 16.5 4 19.7 4 22 7 21 10.6 19.5 15.4 12 20 12 20z")
    val Code = icon("code", "M8 7l-5 5 5 5M16 7l5 5-5 5M14 4l-4 16")
    val Leaf = icon("leaf", "M5 19c0-8 5-14 15-15 0 10-6 15-14 15M5 19l7-7")
    val Cart = icon("cart", "M3 4h2l2.5 11h11L21 7H6.5M9 20h.01M17 20h.01")
    val Mail = icon("mail", "M3 6h18v12H3zM3 7l9 6 9-6")
    val Key = icon("key", "M14 10a4 4 0 1 0-3.5 4L9 15.5V18H6.5v2.5H3.5V17l6.6-6.6A4 4 0 0 0 14 10zM15.5 8.5h.01")

    /** Icons a bot can use as its avatar (Bot editor → icon), by name. */
    val AVATARS: Map<String, ImageVector> = linkedMapOf(
        "raven" to Raven, "bots" to Bots, "spark" to Spark, "plane" to Plane, "sunrise" to Sunrise, "book" to Book,
        "heart" to Heart, "code" to Code, "leaf" to Leaf, "cart" to Cart, "music" to Music, "globe" to Globe,
        "mail" to Mail, "calendar" to Calendar, "star" to Star, "camera" to Camera,
    )

    /** A bot's avatar icon; Raven gets the raven even on installs from before icons existed. Null = show the letter. */
    fun avatar(name: String?, botId: String? = null): ImageVector? = AVATARS[name] ?: if (botId == "raven") Raven else null
}
