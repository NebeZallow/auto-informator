package com.example.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

data class OverpassHttpResult(
  val url: String,
  val httpCode: Int,
  val body: String,
  val latencyMs: Long,
  val errorMessage: String? = null,
)

/**
 * Клиент Overpass API (`POST` с `FormBody("data", ...)` и заголовком `Accept`),
 * исключающий ошибку HTTP 406 Not Acceptable.
 */
@Singleton
class OverpassClient @Inject constructor(
  @Named("overpass") private val overpassOkHttpClient: OkHttpClient,
) {
  suspend fun executeQuery(overpassQl: String): OverpassHttpResult =
    withContext(Dispatchers.IO) {
      val url = CdsApiConfig.OVERPASS_INTERPRETER_URL
      val t0 = System.currentTimeMillis()
      try {
        val formBody =
          FormBody.Builder()
            .add("data", overpassQl)
            .build()
        val request =
          Request.Builder()
            .url(url)
            .post(formBody)
            .header("Accept", "*/*")
            .header("User-Agent", CdsApiConfig.USER_AGENT_OVERPASS)
            .build()

        overpassOkHttpClient.newCall(request).execute().use { resp ->
          val bodyText = resp.body?.string().orEmpty()
          OverpassHttpResult(
            url = url,
            httpCode = resp.code,
            body = bodyText,
            latencyMs = System.currentTimeMillis() - t0,
          )
        }
      } catch (e: Exception) {
        OverpassHttpResult(
          url = url,
          httpCode = -1,
          body = "",
          latencyMs = System.currentTimeMillis() - t0,
          errorMessage = e.message ?: e.javaClass.simpleName,
        )
      }
    }
}
