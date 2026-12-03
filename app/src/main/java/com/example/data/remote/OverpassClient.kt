package com.example.data.remote

import kotlinx.coroutines.CancellationException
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
 * исключающий ошибку HTTP 406 Not Acceptable и переключающийся на зеркала при таймауте.
 */
@Singleton
class OverpassClient @Inject constructor(
  @Named("overpass") private val overpassOkHttpClient: OkHttpClient,
) {
  suspend fun executeQuery(
    overpassQl: String,
    mirrors: List<String> = CdsApiConfig.OVERPASS_MIRRORS,
  ): OverpassHttpResult =
    withContext(Dispatchers.IO) {
      val formBody =
        FormBody.Builder()
          .add("data", overpassQl)
          .build()

      var lastResult =
        OverpassHttpResult(
          url = mirrors.firstOrNull() ?: CdsApiConfig.OVERPASS_INTERPRETER_URL,
          httpCode = -1,
          body = "",
          latencyMs = 0L,
          errorMessage = "Нет доступных серверов Overpass",
        )

      for (mirrorUrl in mirrors) {
        val t0 = System.currentTimeMillis()
        try {
          val request =
            Request.Builder()
              .url(mirrorUrl)
              .post(formBody)
              .header("Accept", "*/*")
              .header("User-Agent", CdsApiConfig.USER_AGENT_OVERPASS)
              .build()

          overpassOkHttpClient.newCall(request).execute().use { resp ->
            val bodyText = resp.body?.string().orEmpty()
            val latency = System.currentTimeMillis() - t0
            lastResult =
              OverpassHttpResult(
                url = mirrorUrl,
                httpCode = resp.code,
                body = bodyText,
                latencyMs = latency,
              )
            if (resp.isSuccessful && bodyText.isNotBlank()) {
              return@withContext lastResult
            }
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          lastResult =
            OverpassHttpResult(
              url = mirrorUrl,
              httpCode = -1,
              body = "",
              latencyMs = System.currentTimeMillis() - t0,
              errorMessage = e.message ?: e.javaClass.simpleName,
            )
        }
      }
      lastResult
    }
}
