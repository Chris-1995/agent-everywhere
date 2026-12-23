package de.hohlbein.agenteverywhere.car

import android.graphics.BitmapFactory
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import de.hohlbein.agenteverywhere.shared.BridgeClient
import de.hohlbein.agenteverywhere.shared.CarPage
import de.hohlbein.agenteverywhere.shared.CarPageBlock
import de.hohlbein.agenteverywhere.shared.CarPageState
import de.hohlbein.agenteverywhere.shared.ConnectionStatus
import de.hohlbein.agenteverywhere.shared.HttpBridgeClient
import de.hohlbein.agenteverywhere.shared.bridgeStatus
import de.hohlbein.agenteverywhere.shared.shouldReloadOnVpnReconnect
import de.hohlbein.agenteverywhere.shared.syncChannel
import de.hohlbein.agenteverywhere.shared.Session as BridgeSession
import de.hohlbein.agenteverywhere.shared.VpnWatcher
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val IMAGE_CONCURRENCY = 4

class CarPageScreen(
    carContext: CarContext,
    private val session: BridgeSession,
    private val client: BridgeClient = HttpBridgeClient(),
    private val pageUrl: String? = null,
) : Screen(carContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val state = CarPageState(client, session.id)
    private var loadInFlight = false
    private var loadGeneration = 0
    private var started = false
    private var skipResumeLoad = false
    private var imageIcons: Map<String, CarIcon> = emptyMap()
    private val vpn = VpnWatcher(carContext) { connected ->
        scope.launch {
            if (shouldReloadOnVpnReconnect(connected, state.loaded, state.unreachable)) loadPage()
            invalidate()
        }
    }

    init {
        lifecycle.addObserver(object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                when (event) {
                    Lifecycle.Event.ON_START -> {
                        when {
                            !started -> started = true
                            skipResumeLoad -> {
                                // The input screen already merged the submitted value into
                                // the shared state; keep it instead of reloading old HTML.
                                skipResumeLoad = false
                                invalidate()
                            }
                            else -> loadPage()
                        }
                    }
                    Lifecycle.Event.ON_DESTROY -> {
                        vpn.stop()
                        scope.cancel()
                    }
                    else -> Unit
                }
            }
        })
        vpn.start()
        scope.launch {
            client.syncChannel(session.id, "car")
            loadPage()
        }
    }

    private fun loadPage() {
        if (loadInFlight) return
        loadInFlight = true
        val generation = ++loadGeneration
        scope.launch {
            state.load(pageUrl)
            loadInFlight = false
            // Show text, radios and buttons as soon as the model is there; images
            // arrive afterwards instead of blocking the first render.
            invalidate()
            val page = state.page
            if (state.error != null || page == null) {
                if (page == null) imageIcons = emptyMap()
                invalidate()
                return@launch
            }
            val icons = loadImages(page)
            if (generation == loadGeneration) {
                imageIcons = icons
                invalidate()
            }
        }
    }

    private suspend fun loadImages(page: CarPage): Map<String, CarIcon> {
        val urls = page.blocks.filterIsInstance<CarPageBlock.Image>()
            .map { it.url }
            .distinct()
        if (urls.isEmpty()) return emptyMap()
        val result = mutableMapOf<String, CarIcon>()
        for (chunk in urls.chunked(IMAGE_CONCURRENCY)) {
            coroutineScope {
                chunk.map { url ->
                    async(Dispatchers.IO) { url to loadCarPageImage(url) }
                }.awaitAll()
            }.forEach { (url, icon) ->
                if (icon != null) result[url] = icon
            }
        }
        return result
    }

    private suspend fun loadCarPageImage(url: String): CarIcon? = withContext(Dispatchers.IO) {
        runCatching {
            val connection = URL(url).openConnection()
            connection.connectTimeout = 3_000
            connection.readTimeout = 3_000
            val bitmap = connection.getInputStream().use { BitmapFactory.decodeStream(it) }
                ?: return@runCatching null
            val scaled = if (bitmap.width > 512 || bitmap.height > 512) {
                val ratio = minOf(512f / bitmap.width, 512f / bitmap.height)
                val width = (bitmap.width * ratio).toInt().coerceAtLeast(1)
                val height = (bitmap.height * ratio).toInt().coerceAtLeast(1)
                android.graphics.Bitmap.createScaledBitmap(bitmap, width, height, true)
            } else {
                bitmap
            }
            CarIcon.Builder(IconCompat.createWithBitmap(scaled)).build()
        }.getOrNull()
    }

    private fun interact(elementId: String, action: String, value: String? = null) {
        scope.launch {
            state.interact(elementId, action, value, pageUrl)
            invalidate()
        }
    }

    private fun openInput(input: CarPageBlock.Input) {
        skipResumeLoad = true
        screenManager.push(
            CarPageInputScreen(
                carContext = carContext,
                state = state,
                pageUrl = pageUrl,
                input = input,
                onUpdated = { page ->
                    scope.launch {
                        imageIcons = loadImages(page)
                        invalidate()
                    }
                },
            ),
        )
    }

    private fun openSpeak() {
        state.page?.inputs?.firstOrNull()?.let(::openInput)
    }

    override fun onGetTemplate(): Template {
        val status = ConnectionStatus.of(
            bridgeStatus(
                checking = state.loading && state.page == null,
                unreachable = state.unreachable,
            ),
            vpn.connected,
        )
        return buildCarPageTemplate(
            title = sessionTitle(session.title),
            page = state.page,
            loading = state.loading && state.page == null,
            error = state.error,
            status = status,
            apiLevel = carContext.carAppApiLevel,
            context = carContext,
            imageFor = { url -> imageIcons[url] },
            onSelect = { groupId, optionId -> interact(groupId, "select", optionId) },
            onButton = { buttonId -> interact(buttonId, "button") },
            onInput = { inputId ->
                state.page?.inputs?.firstOrNull { it.id == inputId }?.let(::openInput)
            },
            onSpeak = ::openSpeak,
            onRetry = ::loadPage,
        )
    }
}
