package de.hohlbein.agenteverywhere.shared

// One mapping from session kind to drawable so a new kind only touches this file and the enum.
fun SessionKind.iconRes(): Int = when (this) {
    SessionKind.GENERAL -> R.drawable.session_general
    SessionKind.DECISION -> R.drawable.session_decision
    SessionKind.WORK -> R.drawable.session_work
    SessionKind.FACTORY -> R.drawable.session_factory
}
