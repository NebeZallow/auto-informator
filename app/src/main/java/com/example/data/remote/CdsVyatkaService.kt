package com.example.data.remote

import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Query
import retrofit2.http.QueryMap
import retrofit2.http.Url

/**
 * Retrofit-интерфейс для работы с мобильным порталом ЦДС ГПТ г. Кирова (`https://m.cdsvyatka.com/`).
 * Сессионные cookies, User-Agent и Referer автоматически добавляются через [InMemoryCookieJar]
 * и OkHttp Interceptor в `AppModule`.
 */
interface CdsVyatkaService {

  /** Главная страница `https://m.cdsvyatka.com/` (cookies + select со списком маршрутов). */
  @GET
  suspend fun fetchMainPortal(
    @Url url: String = CdsApiConfig.URL_MAIN_PORTAL,
  ): Response<ResponseBody>

  /** Остановки маршрута: `https://m.cdsvyatka.com/marsh_stops.php?marshlist=<ID>`. */
  @GET
  suspend fun fetchMarshStops(
    @Url url: String = CdsApiConfig.URL_MARSH_STOPS,
    @Query("marshlist") marshListId: String,
  ): Response<ResponseBody>

  /** Мобильная карта маршрута: `https://m.cdsvyatka.com/mobile_map.php?marshlist=<ID>`. */
  @GET
  suspend fun fetchMobileMap(
    @Url url: String = CdsApiConfig.URL_MOBILE_MAP,
    @Query("marshlist") marshListId: String,
  ): Response<ResponseBody>

  /** Внутренний AJAX/PHP-обработчик, обнаруженный в скриптах `mobile_map.php`. */
  @GET
  suspend fun fetchDynamicUrl(
    @Url url: String,
    @QueryMap params: Map<String, String> = emptyMap(),
  ): Response<ResponseBody>
}
