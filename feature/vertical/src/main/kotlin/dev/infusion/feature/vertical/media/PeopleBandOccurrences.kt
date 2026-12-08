package dev.infusion.feature.vertical.media

data class PersonBandOccurrence(
    val person: PersonCardUi,
    val itemKey: String,
    val focusKey: String?,
)

data class BandOccurrence<T>(
    val item: T,
    val itemKey: String,
    val focusKey: String?,
)

fun <T> bandOccurrences(
    items: List<T>,
    itemKey: (T) -> String,
    focusKey: ((T) -> String?)? = null,
): List<BandOccurrence<T>> {
    val rendered = HashMap<String, Int>()
    return items.map { item ->
        val baseItemKey = itemKey(item)
        val baseFocusKey = focusKey?.invoke(item)
        val previous = rendered.getOrDefault(baseItemKey, 0)
        rendered[baseItemKey] = previous + 1
        if (previous == 0) {
            BandOccurrence(item = item, itemKey = baseItemKey, focusKey = baseFocusKey)
        } else {

            val ordinal = previous + 1
            BandOccurrence(
                item = item,
                itemKey = occurrenceKey(baseItemKey, ordinal),
                focusKey = baseFocusKey?.let { occurrenceKey(it, ordinal) },
            )
        }
    }
}

fun peopleBandOccurrences(
    people: List<PersonCardUi>,
    itemKey: (PersonCardUi) -> String,
    focusKey: ((PersonCardUi) -> String?)? = null,
): List<PersonBandOccurrence> = bandOccurrences(
    items = people,
    itemKey = itemKey,
    focusKey = focusKey,
).map { occurrence ->
    PersonBandOccurrence(
        person = occurrence.item,
        itemKey = occurrence.itemKey,
        focusKey = occurrence.focusKey,
    )
}

private fun occurrenceKey(baseKey: String, ordinal: Int): String = "$baseKey#$ordinal"
