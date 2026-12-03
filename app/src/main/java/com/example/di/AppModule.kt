package com.example.di

import android.content.Context
import androidx.room.Room
import com.example.data.local.db.AppDatabase
import com.example.data.local.db.DspPresetDao
import com.example.data.presets.PresetRepository
import com.example.data.presets.PresetRepositoryImpl
import com.example.data.remote.CdsApiConfig
import com.example.data.remote.CdsVyatkaService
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
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.TimeUnit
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
  fun provideOkHttpClient(): OkHttpClient {
    val logging =
      HttpLoggingInterceptor().apply {
        level = HttpLoggingInterceptor.Level.BASIC
      }
    return OkHttpClient.Builder()
      .connectTimeout(CdsApiConfig.CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
      .readTimeout(CdsApiConfig.READ_TIMEOUT_SEC, TimeUnit.SECONDS)
      .addInterceptor(logging)
      .build()
  }

  @Provides
  @Singleton
  fun provideRetrofit(okHttpClient: OkHttpClient, moshi: Moshi): Retrofit =
    Retrofit.Builder()
      .baseUrl(CdsApiConfig.BASE_URL)
      .client(okHttpClient)
      .addConverterFactory(MoshiConverterFactory.create(moshi))
      .build()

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
    ).fallbackToDestructiveMigration(dropAllTables = true).build()

  @Provides
  fun provideDspPresetDao(db: AppDatabase): DspPresetDao = db.dspPresetDao()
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
