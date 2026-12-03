package com.example.data.remote

/**
 * Конфигурация эндпоинтов портала Bustime (https://ru.busti.me/kirov/)
 * для отслеживания общественного транспорта г. Кирова в реальном времени.
 */
object BustimeApiConfig {
  const val BASE_URL: String = "https://ru.busti.me/"
  const val KIROV_CITY_URL: String = "https://ru.busti.me/kirov/"
  const val HOST: String = "ru.busti.me"

  /** Интервал опроса / обновления координат с Bustime (5.5 сек). */
  const val POLL_INTERVAL_MS: Long = 5_500L

  /** Таймауты OkHttp (сек). */
  const val CONNECT_TIMEOUT_SEC: Long = 15L
  const val READ_TIMEOUT_SEC: Long = 20L

  const val USER_AGENT_MOBILE: String =
    "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
}
