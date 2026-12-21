package de.hohlbein.agenteverywhere.car

import android.content.Context
import androidx.car.app.messaging.model.CarMessage
import androidx.car.app.model.CarText
import androidx.car.app.model.ListTemplate
import androidx.core.app.Person
import de.hohlbein.agenteverywhere.shared.CHAT_TURNS
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.Message

val selfPerson: Person = Person.Builder().setName("Me").setKey("me").build()

val agentPerson: Person = Person.Builder().setName("Agent").setKey("agent").build()

// ConversationItem stores its messages' sender in a Bundle, which the JVM unit test stubs
// out. The role-to-name choice stays a plain function so the test can check it.
fun senderNameFor(role: String): String = if (role == "user") "Me" else "Agent"

fun sessionTitle(title: String): String = title

private fun senderFor(role: String): Person = if (role == "user") selfPerson else agentPerson

fun carMessage(message: Message): CarMessage =
    CarMessage.Builder()
        .setSender(senderFor(message.role))
        .setBody(CarText.create(message.text))
        .setReceivedTimeEpochMillis(message.time)
        .setRead(true)
        .build()

fun recentMessages(messages: List<Message>): List<Message> =
    messages.filter { it.text.isNotBlank() }.takeLast(CHAT_TURNS)

fun placeholderMessage(): CarMessage =
    CarMessage.Builder()
        .setBody(CarText.create("No messages yet"))
        .build()

fun loadingTemplate(
    title: String,
    status: ConnectionStatus = ConnectionStatus(),
    context: Context? = null,
    canGoBack: Boolean = false,
): ListTemplate =
    ListTemplate.Builder()
        .setHeader(statusHeader(title, status, context, canGoBack))
        .setLoading(true)
        .build()
