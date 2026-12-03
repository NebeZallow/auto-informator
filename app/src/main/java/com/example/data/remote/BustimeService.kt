package com.example.data.remote

import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.FieldMap
import retrofit2.http.FormUrlEncoded
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.HeaderMap
import retrofit2.http.POST
import retrofit2.http.QueryMap
import retrofit2.http.Url

/**
 * HTTP-клиент для портала Bustime (`https://ru.busti.me/kirov/`) и динамически
 * обнаруженных на его страницах AJAX / JS-эндпоинтов.
 */
interface BustimeService {

  @GET
  suspend fun fetchPage(
    @Url url: String,
    @Header("Referer") referer: String = BustimeApiConfig.KIROV_CITY_URL,
    @Header("Accept")
    accept: String = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
  ): Response<ResponseBody>

  @GET
  suspend fun fetchDynamicGet(
    @Url url: String,
    @QueryMap params: Map<String, String> = emptyMap(),
    @HeaderMap headers: Map<String, String> = emptyMap(),
  ): Response<ResponseBody>

  @FormUrlEncoded
  @POST
  suspend fun postDynamicForm(
    @Url url: String,
    @FieldMap fields: Map<String, String> = emptyMap(),
    @HeaderMap headers: Map<String, String> = emptyMap(),
  ): Response<ResponseBody>

  @POST
  suspend fun postDynamicRaw(
    @Url url: String,
    @Body body: RequestBody,
    @HeaderMap headers: Map<String, String> = emptyMap(),
  ): Response<ResponseBody>
}
