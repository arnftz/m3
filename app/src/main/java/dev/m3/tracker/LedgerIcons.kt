package dev.m3.tracker

import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

private fun icon(name: String, path: String, width: Float = 1.9f): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(
        PathParser().parsePathString(path).toNodes(), stroke = SolidColor(Color.Black), strokeLineWidth = width,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
    ).build()

/** M³'s own outline icons, drawn on a 24 unit grid. Tint them with [Icon]. */
internal object LedgerIcons {
    val Food = icon("food", "M3 11h18a9 9 0 0 1-6 8.5V21H9v-1.5A9 9 0 0 1 3 11zM8 7c0-2 2-2 2-4M13 7c0-2 2-2 2-4")
    val Transport = icon("transport", "M4 16v-4l2-6h12l2 6v4zM4 12h16M6 16v3M18 16v3")
    val People = icon("people", "M8 11a3 3 0 1 0 0-6 3 3 0 0 0 0 6zM2 20c0-4 2.5-6 6-6s6 2 6 6M16 11a3 3 0 1 0-1-5.8M17 14c3 .3 5 2.3 5 6")
    val Apparel = icon("apparel", "M8 3 3 6l2 5 2-1v11h10V10l2 1 2-5-5-3c-1 3-7 3-8 0z")
    val Utilities = icon("utilities", "M13 2 5 14h6l-1 8 8-12h-6z")
    val Health = icon("health", "M12 20S3 14.5 3 8.5A4.5 4.5 0 0 1 12 7a4.5 4.5 0 0 1 9 1.5C21 14.5 12 20 12 20z")
    val Care = icon("care", "M7 11h10v8a2 2 0 0 1-2 2H9a2 2 0 0 1-2-2zM10 11V7h4v4M12 7V3h4M10 15h4")
    val Gift = icon("gift", "M4 11h16v10H4zM3 7h18v4H3zM12 7v14M12 7C9 7 7 6 7 4.5S10 2 12 7c2-5 5-4 5-2.5S15 7 12 7z")
    val Education = icon("education", "M4 5c3-1 6-1 8 1 2-2 5-2 8-1v14c-3-1-6-1-8 1-2-2-5-2-8-1zM12 6v14")
    val Other = icon("other", "M5 12h.01M12 12h.01M19 12h.01", 3.4f)
    val Income = icon("income", "M12 4v13M6 11l6 6 6-6M5 21h14")
    val Transfer = icon("transfer", "M4 8h15M15 4l4 4-4 4M20 16H5M9 12l-4 4 4 4")
    /** Arrows small enough to sit on the corner of another mark. */
    val In = icon("in", "M18 6 6 18M6 8v10h10", 3.4f)
    val Out = icon("out", "M6 18 18 6M8 6h10v10", 3.4f)
    val Group = icon("group", "M4 4h16v6H4zM4 14h7v6H4zM15 14h5v6h-5z")
    val Savings = icon("savings", "M5 9h14v11H5zM8 9V7a4 4 0 0 1 8 0v2M12 13v3")
    val Home = icon("home", "M4 11l8-7 8 7v9h-5v-6H9v6H4z")
    val Payments = icon("payments", "M8 6h12M8 12h12M8 18h12M4 6h.01M4 12h.01M4 18h.01")
    val Spending = icon("spending", "M5 20V10M12 20V4M19 20v-7")
    val Accounts = icon("accounts", "M3 7h16a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2zM3 7l12-4v4M17 13.5h.01")
    val Calendar = icon("calendar", "M4 6h16v14H4zM4 10h16M8 3v4M16 3v4")
    val Search = icon("search", "M11 18a7 7 0 1 0 0-14 7 7 0 0 0 0 14zM20 20l-4-4")
    val Scan = icon("scan", "M4 8V4h4M16 4h4v4M20 16v4h-4M8 20H4v-4M4 12h16")
    private const val PLUS = "M12 5v14M5 12h14"
    val Add = icon("add", PLUS)
    val AddPayment = icon("addPayment", PLUS, 2.4f)
    val Close = icon("close", "M6 6l12 12M18 6 6 18", 2.2f)
    val Left = icon("left", "M15 6l-6 6 6 6")
    val Right = icon("right", "M9 6l6 6-6 6")
    val Down = icon("down", "M6 9l6 6 6-6")

    private const val EYE_OUTLINE = "M2 12c3-5 6-7 10-7s7 2 10 7c-3 5-6 7-10 7s-7-2-10-7z"
    val Eye = icon("eye", EYE_OUTLINE + "M12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6z")
    val EyeOff = icon("eyeOff", EYE_OUTLINE + "M4 4l16 16")
    val Settings = icon("settings",
        "M4 7h9M17 7h3M4 17h3M11 17h9M15 9.5a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5zM9 19.5a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5z")
    val Edit = icon("edit", "M4 20l1-5L16 4l4 4L9 19zM14 6l4 4")
    val Check = icon("check", "M5 12l5 5 9-10", 2.4f)
    val Bell = icon("bell", "M6 17V11a6 6 0 0 1 12 0v6l2 2H4zM10 21h4")
    val Widget = icon("widget", "M4 4h7v7H4zM13 4h7v7h-7zM4 13h7v7H4zM16.5 14v6M13.5 17h6")
    val Upload = icon("upload", "M12 20V9M8 13l4-4 4 4M5 4h14")
    val Export = icon("export", "M6 3h8l4 4v14H6zM12 10v7M9 14l3 3 3-3")

    /** Words that appear in category names. Kept in here so every icon exists before the list is built. */
    val byWord = listOf(
        Food to listOf("food", "grocer", "eat", "snack", "restaurant"),
        Transport to listOf("transport", "travel", "auto", "cab", "metro", "petrol", "fuel"),
        People to listOf("social", "friend", "family"),
        Apparel to listOf("apparel", "cloth", "fashion", "laundry"),
        Utilities to listOf("utilit", "recharge", "electric", "bill", "rent"),
        Health to listOf("health", "gym", "medic"),
        Care to listOf("personal care", "beauty", "groom", "toiletr", "hair", "skin"),
        Gift to listOf("gift", "bonus"),
        Education to listOf("education", "school", "book"),
        Income to listOf("salary", "allowance", "cash", "refund", "income"),
    )
}

/** Category names may start with an emoji carried over from Realbyte. It stays in storage but is not drawn. */
internal fun categoryLabel(name: String): String =
    name.dropWhile { !it.isLetterOrDigit() }.trim().ifEmpty { name.trim() }

internal fun categoryIcon(name: String): ImageVector {
    val label = name.lowercase()
    return LedgerIcons.byWord.firstOrNull { (_, words) -> words.any { it in label } }?.first ?: LedgerIcons.Other
}

/** Decorative: always put the category's name beside it. */
@Composable
internal fun CategoryIcon(name: String, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) =
    Icon(categoryIcon(name), contentDescription = null, modifier = modifier, tint = tint)
