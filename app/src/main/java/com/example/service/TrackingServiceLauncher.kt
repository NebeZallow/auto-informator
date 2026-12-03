package com.example.service

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

interface TrackingServiceLauncher {
  fun startForegroundTracking()
  fun stopForegroundTracking()
}

@Singleton
class AndroidTrackingServiceLauncher @Inject constructor(
  @ApplicationContext private val context: Context,
) : TrackingServiceLauncher {
  override fun startForegroundTracking() {
    TransitTrackingService.start(context)
  }

  override fun stopForegroundTracking() {
    TransitTrackingService.stop(context)
  }
}
