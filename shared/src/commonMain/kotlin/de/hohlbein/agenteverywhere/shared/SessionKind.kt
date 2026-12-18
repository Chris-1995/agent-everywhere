package de.hohlbein.agenteverywhere.shared

enum class SessionKind(val wire: String) {
    GENERAL("general"),
    DECISION("decision"),
    WORK("work"),
    FACTORY("factory");

    companion object {
        fun fromWire(value: String?): SessionKind =
            entries.firstOrNull { it.wire == value?.trim()?.lowercase() } ?: GENERAL
    }
}
