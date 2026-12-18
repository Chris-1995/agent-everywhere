package de.hohlbein.agenteverywhere.shared

/**
 * Design values from design/agent-everywhere/tokens.json.
 * tests/test_project.py fails when a value here drifts from tokens.json.
 */
object DesignTokens {
    data class ThemeColors(
        val surface: Long,
        val surfaceRaised: Long,
        val surfaceSunken: Long,
        val line: Long,
        val lineStrong: Long,
        val ink: Long,
        val inkMuted: Long,
        val primary: Long,
        val primarySoft: Long,
        val onPrimary: Long,
        val secondary: Long,
        val secondarySoft: Long,
        val onSecondary: Long,
        val success: Long,
        val successSoft: Long,
        val warning: Long,
        val warningSoft: Long,
        val danger: Long,
        val dangerSoft: Long,
        val focusRing: Long,
    )

    object Colors {
        val Light = ThemeColors(
            surface = 0xFFF6F3ECL,
            surfaceRaised = 0xFFFFFDF8L,
            surfaceSunken = 0xFFECE6DAL,
            line = 0xFFD6CFC0L,
            lineStrong = 0xFF77857FL,
            ink = 0xFF18211FL,
            inkMuted = 0xFF56635EL,
            primary = 0xFF125E8AL,
            primarySoft = 0xFFDCECF7L,
            onPrimary = 0xFFFFFFFFL,
            secondary = 0xFF9A4A1AL,
            secondarySoft = 0xFFF6E2D0L,
            onSecondary = 0xFFFFFFFFL,
            success = 0xFF2F6B2FL,
            successSoft = 0xFFE1F0DBL,
            warning = 0xFF7A5200L,
            warningSoft = 0xFFF6E9C8L,
            danger = 0xFFA02C2CL,
            dangerSoft = 0xFFF8DEDBL,
            focusRing = 0xFF125E8AL,
        )

        val Dark = ThemeColors(
            surface = 0xFF0F1513L,
            surfaceRaised = 0xFF18211EL,
            surfaceSunken = 0xFF0A0F0EL,
            line = 0xFF2C3934L,
            lineStrong = 0xFF6B7D76L,
            ink = 0xFFECF3EFL,
            inkMuted = 0xFF9FB0A9L,
            primary = 0xFF7CC4F5L,
            primarySoft = 0xFF103247L,
            onPrimary = 0xFF062030L,
            secondary = 0xFFF0A56CL,
            secondarySoft = 0xFF3B2415L,
            onSecondary = 0xFF2A1608L,
            success = 0xFF86D08AL,
            successSoft = 0xFF17351BL,
            warning = 0xFFF2C15CL,
            warningSoft = 0xFF3B2D0FL,
            danger = 0xFFF28B82L,
            dangerSoft = 0xFF401B18L,
            focusRing = 0xFF7CC4F5L,
        )
    }

    data class TypeStyle(
        val family: String,
        val fontSize: Float,
        val lineHeight: Float,
        val fontWeight: Int,
        val letterSpacingEm: Float,
    )

    object Type {
        const val FamilySans = "sans"
        const val FamilyMono = "mono"

        val Display = TypeStyle(FamilySans, 32f, 38f, 600, -0.01f)
        val Title = TypeStyle(FamilySans, 24f, 30f, 600, 0f)
        val Headline = TypeStyle(FamilySans, 20f, 26f, 600, 0f)
        val Body = TypeStyle(FamilySans, 16f, 24f, 400, 0f)
        val Label = TypeStyle(FamilySans, 14f, 20f, 500, 0f)
        val Caption = TypeStyle(FamilySans, 12f, 16f, 500, 0.01f)
        val Mono = TypeStyle(FamilyMono, 13f, 20f, 400, 0f)
    }

    object Spacing {
        const val Space1 = 4f
        const val Space2 = 8f
        const val Space3 = 12f
        const val Space4 = 16f
        const val Space6 = 24f
        const val Space8 = 32f
        const val Space12 = 48f
        const val Space16 = 64f
    }

    object Radius {
        const val Small = 10f
        const val Medium = 16f
        const val Large = 24f
        const val Full = 999f
    }

    data class Shadow(
        val offsetX: Float,
        val offsetY: Float,
        val blur: Float,
        val rgb: Long,
        val alpha: Float,
    )

    object Shadows {
        val CardLight = Shadow(0f, 1f, 2f, 0x18211FL, 0.06f)
        val CardDark = Shadow(0f, 1f, 2f, 0x000000L, 0.4f)
        val SheetLight = Shadow(0f, -8f, 32f, 0x18211FL, 0.12f)
        val SheetDark = Shadow(0f, -8f, 32f, 0x000000L, 0.5f)
    }
}
