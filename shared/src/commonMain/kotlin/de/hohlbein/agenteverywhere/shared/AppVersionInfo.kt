package de.hohlbein.agenteverywhere.shared

data class AppVersionInfo(
    val versionCode: Int?,
    val versionName: String,
    val buildDate: String,
) {
    val versionLine: String
        get() = if (versionCode != null) {
            "$versionCode · built $buildDate"
        } else {
            "built $buildDate"
        }
}
