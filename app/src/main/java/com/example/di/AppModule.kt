package com.example.di

import android.content.Context
import androidx.room.Room
import com.example.data.local.db.AppDatabase
import com.example.data.local.db.CachedRouteStopsDao
import com.example.data.local.db.DspPresetDao
import com.example.data.presets.PresetRepository
import com.example.data.presets.PresetRepositoryImpl
import com.example.data.remote.BustimeApiConfig
import com.example.data.remote.BustimeService
import com.example.data.remote.CdsApiConfig
import com.example.data.remote.CdsVyatkaService
import com.example.data.remote.InMemoryCookieJar
import com.example.data.transit.TransitRepository
import com.example.data.transit.TransitRepositoryImpl
import com.example.service.AndroidTrackingServiceLauncher
import com.example.service.TrackingServiceLauncher
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkAndDatabaseModule {

  @Provides
  @Singleton
  fun provideMoshi(): Moshi =
    Moshi.Builder()
      .addLast(KotlinJsonAdapterFactory())
      .build()

  @Provides
  @Singleton
  fun provideCookieJar(): InMemoryCookieJar = InMemoryCookieJar()

  @Provides
  @Singleton
  fun provideOkHttpClient(cookieJar: InMemoryCookieJar): OkHttpClient {
    val logging =
      HttpLoggingInterceptor().apply {
        level = HttpLoggingInterceptor.Level.BASIC
      }
    return OkHttpClient.Builder()
      .cookieJar(cookieJar)
      .protocols(listOf(Protocol.HTTP_1_1))
      .retryOnConnectionFailure(true)
      .followRedirects(true)
      .followSslRedirects(true)
      .connectTimeout(BustimeApiConfig.CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
      .readTimeout(BustimeApiConfig.READ_TIMEOUT_SEC, TimeUnit.SECONDS)
      .addInterceptor { chain ->
        val req = chain.request()
        val host = req.url.host
        val isTransitHost =
          host.contains("busti.me", ignoreCase = true) ||
            host.contains("bustime.ru", ignoreCase = true) ||
            host.contains("cdsvyatka.com", ignoreCase = true)
        val builder = req.newBuilder()
        if (isTransitHost) {
          if (req.header("User-Agent") == null) {
            builder.header("User-Agent", BustimeApiConfig.USER_AGENT_MOBILE)
          }
          if (req.header("Referer") == null) {
            builder.header("Referer", BustimeApiConfig.KIROV_CITY_URL)
          }
        }
        chain.proceed(builder.build())
      }
      .addInterceptor(logging)
      .build()
  }

  @Provides
  @Singleton
  @Named("overpass")
  fun provideOverpassOkHttpClient(): OkHttpClient =
    OkHttpClient.Builder()
      .connectTimeout(8L, TimeUnit.SECONDS)
      .readTimeout(12L, TimeUnit.SECONDS)
      .addInterceptor { chain ->
        val req =
          chain.request().newBuilder()
            .header("User-Agent", CdsApiConfig.USER_AGENT_OVERPASS)
            .header("Accept", "*/*")
            .build()
        chain.proceed(req)
      }
      .build()

  @Provides
  @Singleton
  fun provideRetrofit(okHttpClient: OkHttpClient, moshi: Moshi): Retrofit =
    Retrofit.Builder()
      .baseUrl(BustimeApiConfig.BASE_URL)
      .client(okHttpClient)
      .addConverterFactory(MoshiConverterFactory.create(moshi))
      .build()

  @Provides
  @Singleton
  fun provideBustimeService(retrofit: Retrofit): BustimeService =
    retrofit.create(BustimeService::class.java)

  @Provides
  @Singleton
  fun provideCdsVyatkaService(retrofit: Retrofit): CdsVyatkaService =
    retrofit.create(CdsVyatkaService::class.java)

  @Provides
  @Singleton
  fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase =
    Room.databaseBuilder(
      context,
      AppDatabase::class.java,
      "kirov_transit_dsp.db",
    )
      .addMigrations(AppDatabase.MIGRATION_1_2)
      .fallbackToDestructiveMigration(dropAllTables = true)
      .build()

  @Provides
  fun provideDspPresetDao(db: AppDatabase): DspPresetDao = db.dspPresetDao()

  @Provides
  fun provideCachedRouteStopsDao(db: AppDatabase): CachedRouteStopsDao = db.cachedRouteStopsDao()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryBindingsModule {

  @Binds
  @Singleton
  abstract fun bindTransitRepository(impl: TransitRepositoryImpl): TransitRepository

  @Binds
  @Singleton
  abstract fun bindPresetRepository(impl: PresetRepositoryImpl): PresetRepository

  @Binds
  @Singleton
  abstract fun bindTrackingServiceLauncher(
    impl: AndroidTrackingServiceLauncher,
  ): TrackingServiceLauncher
}
