package com.example.data.remote

/**
 * Конфигурация сетевых эндпоинтов МБУ «ЦДС ГПТ» г. Кирова.
 *
 * Система мониторинга ЦДС Вятка (cdsvyatka.com / m.cdsvyatka.com / businfo.cdsvyatka.com)
 * построена на базе платформы «Транснавигация» (Навитранс).
 *
 * При изменении URL или структуры запросов на стороне ЦДС достаточно отредактировать
 * константы в этом файле — остальной код приложения останется неизменным.
 */
object CdsApiConfig {
  /** Основной домен ЦДС Вятка (используется Retrofit как baseUrl). */
  const val BASE_URL: String = "https://cdsvyatka.com/"

  /**
   * Альтернативный/исторический мобильный поддомен Навитранс.
   * Может использоваться при необходимости переключения зеркала.
   */
  const val MOBILE_MIRROR_URL: String = "https://m.cdsvyatka.com/"

  /** Поддомен веб-карты businfo. */
  const val BUSINFO_MIRROR_URL: String = "https://businfo.cdsvyatka.com/"

  /**
   * Относительные или полные пути AJAX-эндпоинтов для получения списка маршрутов и координат машин.
   * Формат параметров Навитранс обычно использует `marsh` / `type` / `city=kirov`.
   */
  const val ENDPOINT_ROUTES_LIST: String = "wap/online/"
  const val ENDPOINT_VEHICLES_JSON: String = "php/getBuses.php"
  const val ENDPOINT_STOPS_JSON: String = "php/getStops.php"

  /** Резервный путь AJAX, применяемый в ряде сборок businfo / Навитранс. */
  const val ENDPOINT_BUSINFO_VEHICLES: String = "${BUSINFO_MIRROR_URL}api/vehicles"

  /** Интервал опроса координат транспорта в реальном времени (мс). */
  const val POLL_INTERVAL_MS: Long = 3_000L

  /** Таймауты OkHttp (сек). */
  const val CONNECT_TIMEOUT_SEC: Long = 10L
  const val READ_TIMEOUT_SEC: Long = 12L

  /**
   * Заголовки HTTP-запросов, имитирующие мобильный браузер для корректного ответа шлюза ЦДС.
   * При необходимости добавления токена/Referer измените эту карту.
   */
  fun defaultHeaders(): Map<String, String> = mapOf(
    "User-Agent" to "Mozilla/5.0 (Linux; Android 14; KirovTransitDSP) AppleWebKit/537.36",
    "Accept" to "application/json, text/javascript, */*; q=0.01",
    "X-Requested-With" to "XMLHttpRequest",
    "Referer" to BASE_URL,
  )
}
