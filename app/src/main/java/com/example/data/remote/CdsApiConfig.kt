package com.example.data.remote

/**
 * Конфигурация реальных эндпоинтов мобильного портала ЦДС ГПТ г. Кирова (`m.cdsvyatka.com`)
 * и OpenStreetMap Overpass API.
 */
object CdsApiConfig {
  /** Основной мобильный домен ЦДС Вятка. */
  const val BASE_URL: String = "https://m.cdsvyatka.com/"

  /** Резервный HTTP-адрес при блокировке/сбое TLS на порту 443. */
  const val FALLBACK_HTTP_BASE_URL: String = "http://m.cdsvyatka.com/"

  /** Главная страница мобильного портала (устанавливает session cookies и содержит список маршрутов). */
  const val URL_MAIN_PORTAL: String = "https://m.cdsvyatka.com/"

  /** Страница остановок выбранного маршрута (`?marshlist=<ID>`). */
  const val URL_MARSH_STOPS: String = "https://m.cdsvyatka.com/marsh_stops.php"

  /** Страница мобильной карты с живыми бортами (`mobile_map.php`). */
  const val URL_MOBILE_MAP: String = "https://m.cdsvyatka.com/mobile_map.php"

  /** Скрипт получения текущих координат маркеров машин (`prepare_marker_buss.php`). */
  const val URL_PREPARE_MARKER_BUSS: String = "https://m.cdsvyatka.com/prepare_marker_buss.php"

  /** Скрипт получения схемы остановок и трека маршрута (`prepare_scheme_track.php`). */
  const val URL_PREPARE_SCHEME_TRACK: String = "https://m.cdsvyatka.com/prepare_scheme_track.php"

  /** Бесплатный Overpass API (OpenStreetMap) + зеркала для быстрого резервирования при таймауте. */
  const val OVERPASS_INTERPRETER_URL: String = "https://overpass-api.de/api/interpreter"
  val OVERPASS_MIRRORS: List<String> = listOf(
    "https://overpass-api.de/api/interpreter",
    "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
    "https://overpass.kumi.systems/api/interpreter",
  )

  /** Границы г. Кирова для Overpass API. */
  const val KIROV_BBOX: String = "58.50,49.50,58.70,49.80"

  /** Интервал опроса координат выбранного борта (5.5 сек). */
  const val POLL_INTERVAL_MS: Long = 5_500L

  /** Таймауты OkHttp (сек). */
  const val CONNECT_TIMEOUT_SEC: Long = 15L
  const val READ_TIMEOUT_SEC: Long = 20L

  const val USER_AGENT_BROWSER: String =
    "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36"

  const val USER_AGENT_OVERPASS: String =
    "KirovAutoinformator/1.0 (Android; OSM Transit Route Lookup)"
}
