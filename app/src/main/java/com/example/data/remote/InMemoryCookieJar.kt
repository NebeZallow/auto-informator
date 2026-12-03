package com.example.data.remote

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.util.concurrent.ConcurrentHashMap

/**
 * Потокобезопасное in-memory хранилище сессионных Cookies для OkHttpClient.
 * Сохраняет cookies, выданные сайтом `m.cdsvyatka.com` (включая согласие с cookie-баннером
 * и PHP-сессию `PHPSESSID`), чтобы запросы к `marsh_stops.php` и `mobile_map.php`
 * не отклонялись сервером.
 */
class InMemoryCookieJar : CookieJar {
  private val cookieStore = ConcurrentHashMap<String, MutableList<Cookie>>()

  override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
    val hostKey = rootDomain(url.host)
    val existing = cookieStore.getOrPut(hostKey) { mutableListOf() }
    synchronized(existing) {
      val now = System.currentTimeMillis()
      existing.removeAll { it.expiresAt < now }
      for (incoming in cookies) {
        existing.removeAll { it.name == incoming.name && it.path == incoming.path }
        if (incoming.expiresAt >= now) {
          existing.add(incoming)
        }
      }
    }
  }

  override fun loadForRequest(url: HttpUrl): List<Cookie> {
    val hostKey = rootDomain(url.host)
    val stored = cookieStore[hostKey] ?: return emptyList()
    val now = System.currentTimeMillis()
    synchronized(stored) {
      stored.removeAll { it.expiresAt < now }
      return stored.filter { it.matches(url) }
    }
  }

  fun hasSessionCookies(host: String = BustimeApiConfig.HOST): Boolean {
    val list = cookieStore[rootDomain(host)] ?: return false
    synchronized(list) {
      return list.isNotEmpty()
    }
  }

  /** Полный сброс cookies — для принудительного переустановки PHP-сессии ЦДС. */
  fun clear() {
    cookieStore.clear()
  }

  private fun rootDomain(host: String): String {
    val parts = host.lowercase().split('.')
    return if (parts.size >= 2) "${parts[parts.size - 2]}.${parts.last()}" else host.lowercase()
  }
}
