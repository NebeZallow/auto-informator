package com.example.data.remote

import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Field
import retrofit2.http.FieldMap
import retrofit2.http.FormUrlEncoded
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Query
import retrofit2.http.QueryMap
import retrofit2.http.Url

/**
 * Retrofit-интерфейс для работы с мобильным порталом ЦДС ГПТ г. Кирова (`https://m.cdsvyatka.com/`).
 * Сессионные cookies, User-Agent и Referer автоматически поддерживаются [InMemoryCookieJar]
 * и OkHttp Interceptor в `AppModule`.
 */
interface CdsVyatkaService {

  /** Главная страница `https://m.cdsvyatka.com/` (cookies + список маршрутов). */
  @GET
  suspend fun fetchMainPortal(
    @Url url: String = CdsApiConfig.URL_MAIN_PORTAL,
  ): Response<ResponseBody>

  /** Шаг 1: Установка выбранного маршрута в сессию PHP через POST на `mobile_map.php`. */
  @FormUrlEncoded
  @POST
  suspend fun postMobileMap(
    @Url url: String = CdsApiConfig.URL_MOBILE_MAP,
    @Field("marshlist") marshList: String,
    @Field("marsh_list") marshUnderscore: String,
    @Header("Referer") referer: String = CdsApiConfig.URL_MAIN_PORTAL,
  ): Response<ResponseBody>

  /** Резервный GET для `mobile_map.php?marshlist=<ID>&marsh_list=<ID>`. */
  @GET
  suspend fun fetchMobileMap(
    @Url url: String = CdsApiConfig.URL_MOBILE_MAP,
    @Query("marshlist") marshListId: String,
    @Query("marsh_list") marshUnderscore: String = marshListId,
  ): Response<ResponseBody>

  /** Шаг 2 (POST): Получение координат живых бортов `prepare_marker_buss.php`. */
  @FormUrlEncoded
  @POST
  suspend fun postPrepareMarkerBuss(
    @Url url: String = CdsApiConfig.URL_PREPARE_MARKER_BUSS,
    @Field("marsh_list") marshUnderscore: String,
    @Field("marshlist") marshList: String,
    @Header("X-Requested-With") xRequestedWith: String = "XMLHttpRequest",
    @Header("Referer") referer: String = CdsApiConfig.URL_MOBILE_MAP,
  ): Response<ResponseBody>

  /** Шаг 2 (GET): Получение координат живых бортов `prepare_marker_buss.php?marsh_list=<ID>`. */
  @GET
  suspend fun getPrepareMarkerBuss(
    @Url url: String = CdsApiConfig.URL_PREPARE_MARKER_BUSS,
    @Query("marsh_list") marshUnderscore: String,
    @Query("marshlist") marshList: String,
    @Header("X-Requested-With") xRequestedWith: String = "XMLHttpRequest",
    @Header("Referer") referer: String = CdsApiConfig.URL_MOBILE_MAP,
  ): Response<ResponseBody>

  /** Шаг 3 (POST): Схема остановок и трека `prepare_scheme_track.php`. */
  @FormUrlEncoded
  @POST
  suspend fun postPrepareSchemeTrack(
    @Url url: String = CdsApiConfig.URL_PREPARE_SCHEME_TRACK,
    @Field("marsh_list") marshUnderscore: String,
    @Field("marshlist") marshList: String,
    @Header("X-Requested-With") xRequestedWith: String = "XMLHttpRequest",
    @Header("Referer") referer: String = CdsApiConfig.URL_MOBILE_MAP,
  ): Response<ResponseBody>

  /** Шаг 3 (GET): Схема остановок и трека `prepare_scheme_track.php?marsh_list=<ID>`. */
  @GET
  suspend fun getPrepareSchemeTrack(
    @Url url: String = CdsApiConfig.URL_PREPARE_SCHEME_TRACK,
    @Query("marsh_list") marshUnderscore: String,
    @Query("marshlist") marshList: String,
    @Header("X-Requested-With") xRequestedWith: String = "XMLHttpRequest",
    @Header("Referer") referer: String = CdsApiConfig.URL_MOBILE_MAP,
  ): Response<ResponseBody>

  /** Остановки маршрута: `https://m.cdsvyatka.com/marsh_stops.php?marshlist=<ID>`. */
  @GET
  suspend fun fetchMarshStops(
    @Url url: String = CdsApiConfig.URL_MARSH_STOPS,
    @Query("marshlist") marshListId: String,
    @Query("marsh_list") marshUnderscore: String = marshListId,
  ): Response<ResponseBody>

  /** Динамический AJAX POST-запрос к обнаруженному обработчику `mobile_map.php`. */
  @FormUrlEncoded
  @POST
  suspend fun postDynamicUrl(
    @Url url: String,
    @FieldMap params: Map<String, String>,
    @Header("X-Requested-With") xRequestedWith: String = "XMLHttpRequest",
    @Header("Referer") referer: String = CdsApiConfig.URL_MOBILE_MAP,
  ): Response<ResponseBody>

  /** Динамический AJAX GET-запрос к обнаруженному обработчику `mobile_map.php`. */
  @GET
  suspend fun fetchDynamicUrl(
    @Url url: String,
    @QueryMap params: Map<String, String> = emptyMap(),
    @Header("X-Requested-With") xRequestedWith: String = "XMLHttpRequest",
    @Header("Referer") referer: String = CdsApiConfig.URL_MOBILE_MAP,
  ): Response<ResponseBody>
}
