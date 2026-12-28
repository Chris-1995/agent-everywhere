package de.hohlbein.agenteverywhere.shared

const val CAR_PAGE_PHONE_HINT = "Full page on the phone"

/** Conservative Lavish HTML model rendered by the car module's templates. */
data class CarPage(
    val url: String = "",
    val title: String = "",
    val blocks: List<CarPageBlock> = emptyList(),
    val fallback: String = "",
    val phoneHint: String = CAR_PAGE_PHONE_HINT,
    /** Final host-safe rows delivered by the bridge; the car only lays them out. */
    val rows: List<CarPageRow> = emptyList(),
) {
    val inputs: List<CarPageBlock.Input>
        get() = blocks.filterIsInstance<CarPageBlock.Input>()

    val isEmpty: Boolean get() = blocks.isEmpty()

    /** Short summary of unsupported blocks plus the hint that the full page is on the phone. */
    val fallbackText: String
        get() = listOf(fallback.trim(), phoneHint.trim())
            .filter { it.isNotEmpty() }
            .joinToString(" ")
}

sealed interface CarPageBlock {
    val id: String

    data class Text(
        override val id: String = "",
        val text: String = "",
        val heading: Int = 0,
    ) : CarPageBlock

    data class Rows(
        override val id: String = "",
        val label: String = "",
        val items: List<CarPageRow> = emptyList(),
    ) : CarPageBlock

    data class Radio(
        override val id: String,
        val label: String = "",
        val options: List<CarPageOption> = emptyList(),
        val context: String = "",
    ) : CarPageBlock

    data class Buttons(
        override val id: String = "",
        val items: List<CarPageButton> = emptyList(),
    ) : CarPageBlock

    data class Input(
        override val id: String,
        val label: String = "",
        val value: String = "",
        val placeholder: String = "",
        val multiline: Boolean = false,
        val context: String = "",
        val selector: String = "",
    ) : CarPageBlock

    data class Image(
        override val id: String = "",
        val url: String = "",
        val alt: String = "",
    ) : CarPageBlock
}

data class CarPageRow(
    val id: String = "",
    val title: String = "",
    val text: String = "",
    val action: String = "",
    val element: String = "",
    val option: String = "",
    val enabled: Boolean = true,
    val imageUrl: String = "",
    val mic: Boolean = false,
)

data class CarPageOption(
    val id: String,
    val label: String = "",
    val text: String = "",
    val selected: Boolean = false,
    val selector: String = "",
)

data class CarPageButton(
    val id: String,
    val label: String = "",
    val enabled: Boolean = true,
    val context: String = "",
    val selector: String = "",
)
