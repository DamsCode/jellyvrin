package com.quest.jellyvrin.streaming

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/** Downloads a poster as a bitmap. Null when the server has none or cannot be reached. */
object PosterLoader {
    private const val TAG = "VirtualMonitor"
    private const val TIMEOUT_MS = 8_000

    suspend fun load(url: String): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            try {
                if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                    Log.w(TAG, "Poster: the server answered ${connection.responseCode}")
                    null
                } else {
                    connection.inputStream.use { BitmapFactory.decodeStream(it) }
                }
            } finally {
                connection.disconnect()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Poster: could not be loaded: ${e.message}")
            null
        }
    }
}
