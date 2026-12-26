package io.github.mariepop13.auvlo.localimage

internal sealed interface ChosenReading {
    data object Abstained : ChosenReading
    data class Estimate(val status: Status) : ChosenReading {
        init { require(status != Status.UNKNOWN) }
    }
    data class UserConfirmed(val status: Status) : ChosenReading {
        init { require(status != Status.UNKNOWN) }
    }
}

private val chosenShape = Regex(
    """[ \t\r\n]*\{[ \t\r\n]*"status"[ \t\r\n]*:[ \t\r\n]*"(DRAFT|PENDING|DELIVERED|UNKNOWN)"[ \t\r\n]*,[ \t\r\n]*"evidence"[ \t\r\n]*:[ \t\r\n]*"(CLEAR|AMBIGUOUS|MISSING|CONFLICT)"[ \t\r\n]*\}[ \t\r\n]*"""
)

internal fun readChosenStatus(raw: String?): ChosenReading {
    val fields = raw?.takeIf { it.length <= 128 }?.let(chosenShape::matchEntire)?.groupValues
        ?: return ChosenReading.Abstained
    if (fields[2] != "CLEAR" || fields[1] == "UNKNOWN") return ChosenReading.Abstained
    return ChosenReading.Estimate(Status.valueOf(fields[1]))
}

internal fun ChosenReading.confirmByUser(): ChosenReading = when (this) {
    is ChosenReading.Estimate -> ChosenReading.UserConfirmed(status)
    else -> this
}

internal enum class Status { DRAFT, PENDING, DELIVERED, UNKNOWN }
