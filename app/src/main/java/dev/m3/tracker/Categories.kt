package dev.m3.tracker

import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

private fun group(name: String, vararg subcategories: String): List<Category> =
    listOf(Category(name)) + subcategories.map { Category(name, it) }

/** The starting list. Any category saved on an entry is added to it. */
internal val defaultCategories: Map<Direction, List<Category>> = mapOf(
    Direction.EXPENSE to listOf(
        group("🍜 Food", "Eating out", "Groceries", "Mess", "Snacks & Beverages"),
        group("👬🏻 Social Life", "Drinks", "Cigarettes", "Movies", "Games"),
        group("🚖 Transport", "Cab/Auto/Bike", "Metro", "Bus", "Petrol", "Rental"),
        group("🎁 Gift"),
        group("🧘🏼 Health", "Gym Trainer", "Medical", "Supplements"),
        group("🧴 Personal Care", "Hair Care", "Skin Care", "Toiletries"),
        group("🧥 Apparel", "Fashion", "Laundry"),
        group("🛍️ Shopping", "Electronics", "Home"),
        group("🧰 Utilities", "Phone Recharge", "Subscriptions", "Hostel Room"),
        group("📙 Education", "Books & Supplies"),
        group("Other", "Adjustment"),
    ).flatten(),
    Direction.INCOME to listOf("💰 Salary", "🤑 Allowance", "🏅 Bonus", "Interest", "Refund", "Other").map { Category(it) },
)

/** Categories ordered by how likely they are for one payment. */
internal class CategoryRanking(private val scores: Map<Category, Double>) {
    val pairs: List<Category> = scores.entries.sortedByDescending { it.value }.map { it.key }
    val names: List<String> = scores.entries.groupBy({ it.key.name }, { it.value })
        .mapValues { it.value.sum() }.entries.sortedByDescending { it.value }.map { it.key }

    /** Null until there is some history to base a guess on. */
    val best: Category? = names.firstOrNull()?.let(::bestIn)?.takeIf { (scores[it] ?: 0.0) > 0 }

    fun subcategories(name: String): List<String> =
        pairs.filter { it.name == name && it.subcategory.isNotBlank() }.map { it.subcategory }

    fun bestIn(name: String): Category =
        pairs.firstOrNull { it.name == name && (scores[it] ?: 0.0) > 0 } ?: Category(name)
}

private const val HALF_LIFE_DAYS = 90.0
private const val DAY_MILLIS = 86_400_000.0
private val word = Regex("""\p{L}{4,}""")
private val commonWords = setOf(
    "paid", "from", "with", "sent", "monthly", "bank", "store", "stores", "india", "kumar", "limited", "private", "services",
)

private fun words(text: String): Set<String> =
    word.findAll(text.substringBefore('@').lowercase(Locale.ROOT)).map { it.value }.filter { it !in commonWords }.toSet()

/**
 * Scores past choices by recency, similar amount, the same payee, and payee words that appear in earlier
 * payees or notes, so "Demo Cafe" can match a note that says "demo cafe".
 */
internal fun rankCategories(
    payment: EntryDetails,
    transactions: List<Transaction>,
    options: Map<Direction, List<Category>>,
    excludeId: Long? = null,
): CategoryRanking {
    val history = transactions.filter {
        it.id != excludeId && it.details.direction == payment.direction && it.details.category.name.isNotBlank()
    }
    val latest = history.maxOfOrNull { it.details.time } ?: 0
    val payee = counterpartyKey(payment.party)
    val payeeWords = words(payment.party)
    val scores = LinkedHashMap<Category, Double>()
    for (option in options[payment.direction].orEmpty()) scores[option] = 0.0
    for ((_, past) in history) {
        var weight = 0.1
        if (payment.paise > 0) weight += exp(-(ln(payment.paise.toDouble() / past.paise) / 0.6).pow(2))
        if (payee.isNotEmpty() && payee == counterpartyKey(past.party)) weight += 6
        else if (payeeWords.any { it in words(past.party) }) weight += 4
        if (payeeWords.any { it in words(past.note) }) weight += 4
        weight *= 0.5.pow((latest - past.time) / DAY_MILLIS / HALF_LIFE_DAYS)
        scores.merge(past.category, weight, Double::plus)
    }
    return CategoryRanking(scores)
}
