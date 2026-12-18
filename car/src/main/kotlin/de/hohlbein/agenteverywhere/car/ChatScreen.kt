package de.hohlbein.agenteverywhere.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import de.hohlbein.agenteverywhere.shared.Session as BridgeSession

class ChatScreen(
    carContext: CarContext,
    private val session: BridgeSession,
) : Screen(carContext) {
    override fun onGetTemplate(): Template =
        ListTemplate.Builder()
            .setHeader(
                Header.Builder()
                    .setTitle(session.title.ifBlank { "(untitled)" })
                    .build(),
            )
            .setSingleList(
                ItemList.Builder()
                    .addItem(Row.Builder().setTitle("Chat comes in the next step").build())
                    .build(),
            )
            .build()
}
