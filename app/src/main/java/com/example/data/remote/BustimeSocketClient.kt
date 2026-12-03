package com.example.data.remote

import com.example.data.logging.AppLogger
import com.example.domain.model.TransportType
import com.example.domain.model.VehicleUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class BustimeWsSnapshot(
  val vehicles: List<VehicleUnit>,
  val updatedAtMillis: Long,
  val wsUrl: String,
  val lastFramePreview: String? = null,
)

/**
 * Потокобезопасный WebSocket / Socket.IO (Engine.IO) подписчик для Bustime (`wss://ru.busti.me/...`).
 * Поддерживает постоянное соединение для активного маршрута `(cityId, busId)`,
 * отвечает на Engine.IO ping (`2` -> `3`), подписывается на комнаты Bustime и кеширует
 * последние живые координаты бортов без блокировки корутин.
 */
@Singleton
class BustimeSocketClient @Inject constructor(
  private val okHttpClient: OkHttpClient,
  private val parser: BustimeParser,
  private val logger: AppLogger,
) {
  private val lock = Any()
  private var activeSocket: WebSocket? = null
  private var activeKey: String? = null
  private var lastStatusMessage: String? = null
  private var firstDataSignal: CompletableDeferred<Unit>? = null

  private val snapshots = ConcurrentHashMap<String, BustimeWsSnapshot>()

  fun getLastStatus(): String? = lastStatusMessage

  suspend fun fetchFromStream(
    wsUrl: String,
    cityId: String?,
    busId: String?,
    routeId: String,
    routeNumber: String,
    transportType: TransportType,
    refererUrl: String,
    eventNames: List<String> = emptyList(),
    waitTimeoutMs: Long = 1_500L,
  ): BustimeWsSnapshot? {
    val key = "${wsUrl}|${cityId.orEmpty()}|${busId.orEmpty()}|$routeId"
    val now = System.currentTimeMillis()
    val existing = snapshots[key]
    if (existing != null && (now - existing.updatedAtMillis) < 15_000L && existing.vehicles.isNotEmpty()) {
      return existing
    }

    val signal = ensureConnected(
      key = key,
      wsUrl = normalizeSocketIoUrl(wsUrl),
      cityId = cityId,
      busId = busId,
      routeId = routeId,
      routeNumber = routeNumber,
      transportType = transportType,
      refererUrl = refererUrl,
      eventNames = eventNames,
    )

    withTimeoutOrNull(waitTimeoutMs) {
      signal.await()
    }
    return snapshots[key]
  }

  fun close() {
    synchronized(lock) {
      activeSocket?.close(1000, "Route switched")
      activeSocket = null
      activeKey = null
    }
  }

  private fun ensureConnected(
    key: String,
    wsUrl: String,
    cityId: String?,
    busId: String?,
    routeId: String,
    routeNumber: String,
    transportType: TransportType,
    refererUrl: String,
    eventNames: List<String>,
  ): CompletableDeferred<Unit> {
    synchronized(lock) {
      if (activeKey == key && activeSocket != null) {
        return firstDataSignal ?: CompletableDeferred<Unit>().also { firstDataSignal = it }
      }
      activeSocket?.close(1000, "Reconnect")
      activeSocket = null
      activeKey = key
      val deferred = CompletableDeferred<Unit>()
      firstDataSignal = deferred

      val request =
        Request.Builder()
          .url(wsUrl)
          .header("Origin", BustimeApiConfig.BASE_URL.trimEnd('/'))
          .header("Referer", refererUrl)
          .header("User-Agent", BustimeApiConfig.USER_AGENT_MOBILE)
          .build()

      activeSocket =
        okHttpClient.newWebSocket(
          request,
          object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
              lastStatusMessage = "$wsUrl HTTP ${response.code} подключён"
              logger.net("Bustime/WS", "$wsUrl -> соединение открыто (HTTP ${response.code})")
              // Отправляем нейтральную подписку для обычных WS (для Socket.IO ждём пакет `0`)
              if (!wsUrl.contains("socket.io", ignoreCase = true)) {
                sendBustimeSubscriptions(webSocket, cityId, busId, eventNames)
              }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
              when {
                text == "2" -> {
                  webSocket.send("3")
                  return
                }
                text.startsWith("0") -> {
                  // Engine.IO handshake -> подключаемся к основному namespace
                  webSocket.send("40")
                  return
                }
                text.startsWith("40") -> {
                  sendBustimeSubscriptions(webSocket, cityId, busId, eventNames)
                  return
                }
              }

              val parsed =
                parser.parseVehiclesPayload(
                  rawPayload = text,
                  routeId = routeId,
                  routeNumber = routeNumber,
                  transportType = transportType,
                  targetBusId = busId,
                  targetCityId = cityId,
                )
              if (parsed.isNotEmpty()) {
                snapshots[key] =
                  BustimeWsSnapshot(
                    vehicles = parsed,
                    updatedAtMillis = System.currentTimeMillis(),
                    wsUrl = wsUrl,
                    lastFramePreview = text.take(200),
                  )
                deferred.complete(Unit)
              }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
              val codeInfo = response?.code?.let { "HTTP $it " }.orEmpty()
              val msg = "$wsUrl ${codeInfo}ошибка WS: ${t.message ?: t.javaClass.simpleName}"
              lastStatusMessage = msg
              logger.warn("Bustime/WS", msg)
              synchronized(lock) {
                if (activeKey == key) {
                  activeSocket = null
                }
              }
              deferred.complete(Unit)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
              synchronized(lock) {
                if (activeKey == key) {
                  activeSocket = null
                }
              }
              deferred.complete(Unit)
            }
          },
        )
      return deferred
    }
  }

  private fun sendBustimeSubscriptions(
    ws: WebSocket,
    cityId: String?,
    busId: String?,
    eventNames: List<String>,
  ) {
    if (!busId.isNullOrBlank()) {
      ws.send("""42["join","ru.bustime.bus_mode1__$busId"]""")
      ws.send("""42["subscribe",{"bus_id":"$busId","city_id":"${cityId.orEmpty()}"}]""")
    }
    if (!cityId.isNullOrBlank()) {
      ws.send("""42["join","ru.bustime.city__$cityId"]""")
    }
    for (ev in eventNames) {
      if (ev.startsWith("ru.bustime.")) {
        ws.send("""42["join","$ev"]""")
      }
    }
  }

  private fun normalizeSocketIoUrl(rawUrl: String): String {
    if (!rawUrl.contains("socket.io", ignoreCase = true)) return rawUrl
    if (rawUrl.contains("transport=websocket", ignoreCase = true)) return rawUrl
    return if (rawUrl.contains("?")) {
      "$rawUrl&EIO=4&transport=websocket"
    } else {
      val base = if (rawUrl.endsWith("/")) rawUrl else "$rawUrl/"
      "${base}?EIO=4&transport=websocket"
    }
  }
}
