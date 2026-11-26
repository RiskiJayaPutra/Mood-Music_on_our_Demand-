package com.mood.app

import android.app.Application
import dagger.hilt.android.HiltAndroidApp

/** Application entry point initializing Hilt dependency injection for MOOD. */
@HiltAndroidApp
class MoodApplication : Application()
