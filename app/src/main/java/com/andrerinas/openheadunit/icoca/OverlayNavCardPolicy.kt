package com.andrerinas.openheadunit.icoca

/**
 * Right-top overlay navigation card. Hidden unless the phone is navigating.
 * Title prefers the next-turn distance, then the SDK title / operation.
 */
internal data class OverlayNavCardContent(
    val visible: Boolean,
    val title: String,
    val subtitle: String?,
    val detail: String?,
)

internal object OverlayNavCardPolicy {
    fun content(
        navigating: Boolean,
        title1: String?,
        title2: String?,
        distance: String?,
        distanceUnit: String?,
        operation: String?,
        where: String?,
    ): OverlayNavCardContent {
        if (!navigating) {
            return OverlayNavCardContent(visible = false, title = "", subtitle = null, detail = null)
        }
        val t1 = title1.clean()
        val t2 = title2.clean()
        val op = operation.clean()
        val loc = where.clean()
        val dist = distanceLabel(distance, distanceUnit)
        val title = dist ?: t1 ?: op ?: "导航中"
        val used = linkedSetOf(title)

        fun take(vararg values: String?): String? {
            for (value in values) {
                if (value != null && used.add(value)) return value
            }
            return null
        }

        val subtitle = if (dist != null) take(t1, t2, op) else take(t2, op)
        val detail = take(loc, t2, op)
        return OverlayNavCardContent(
            visible = true,
            title = title,
            subtitle = subtitle,
            detail = detail,
        )
    }

    private fun distanceLabel(distance: String?, unit: String?): String? {
        val value = distance.clean()
        val suffix = unit.clean()
        return when {
            value != null && suffix != null -> "$value $suffix"
            value != null -> value
            suffix != null -> suffix
            else -> null
        }
    }

    private fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotEmpty() }
}
