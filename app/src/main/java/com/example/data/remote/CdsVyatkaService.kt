package com.example.data.remote

import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.HeaderMap
import retrofit2.http.Query
import retrofit2.http.Url

/**
 * Retrofit-интерфейс для опроса серверов МБУ «ЦДС ГПТ» г. Кирова.
 * Возвращает [ResponseBody] для гибкого разбора JSON/XML/HTML-ответов Навитранс.
 */
interface CdsVyatkaService {

  /**
   * Получение активных транспортных средств (координаты, скорость, бортовой номер) по маршруту.
   */
  @GET
  suspend fun fetchVehicles(
    @Url url: String = CdsApiConfig.ENDPOINT_VEHICLES_JSON,
    @Query("marsh") routeNumber: String,
    @Query("type") transportTypeCode: String,
    @HeaderMap headers: Map<String, String> = CdsApiConfig.defaultHeaders(),
  ): Response<ResponseBody>

  /**
   * Получение списка маршрутов / WAP-страницы онлайн-мониторинга.
   */
  @GET
  suspend fun fetchRoutesCatalog(
    @Url url: String = CdsApiConfig.ENDPOINT_ROUTES_LIST,
    @HeaderMap headers: Map<String, String> = CdsApiConfig.defaultHeaders(),
  ): Response<ResponseBody>

  /**
   * Получение списка остановок маршрута с координатами.
   */
  @GET
  suspend fun fetchRouteStops(
    @Url url: String = CdsApiConfig.ENDPOINT_STOPS_JSON,
    @Query("marsh") routeNumber: String,
    @HeaderMap headers: Map<String, String> = CdsApiConfig.defaultHeaders(),
  ): Response<ResponseBody>
}
