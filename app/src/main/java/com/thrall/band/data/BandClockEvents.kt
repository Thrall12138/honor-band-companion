package com.thrall.band.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.Channel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

internal data class PhoneCalendar(val today: LocalDate, val zone: ZoneId) {
    companion object {
        fun current(): PhoneCalendar {
            val zone = ZoneId.systemDefault()
            return PhoneCalendar(LocalDate.now(zone), zone)
        }
    }
}

internal class BandClockEvents(private val context: Context) {
    suspend fun observe(onReady: () -> Unit, sync: suspend () -> Unit) {
        val signals = Channel<Unit>(Channel.CONFLATED)
        val timeReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                signals.trySend(Unit)
            }
        }
        val formatObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                signals.trySend(Unit)
            }
        }
        var tickRegistered = false
        val watchedOffset = AtomicInteger()
        val tickReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val current = ZoneId.systemDefault().rules.getOffset(Instant.now()).totalSeconds
                if (current != watchedOffset.get()) signals.trySend(Unit)
            }
        }
        ContextCompat.registerReceiver(context, timeReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            context.contentResolver.registerContentObserver(Settings.System.getUriFor(Settings.System.TIME_12_24), false, formatObserver)
            try {
                signals.trySend(Unit)
                var initial = true
                for (ignored in signals) {
                    val now = Instant.now()
                    val zone = ZoneId.systemDefault()
                    val shouldWatch = hasOffsetChangeBeforeMidnight(now, zone)
                    watchedOffset.set(zone.rules.getOffset(now).totalSeconds)
                    if (shouldWatch && !tickRegistered) {
                        ContextCompat.registerReceiver(context, tickReceiver, IntentFilter(Intent.ACTION_TIME_TICK),
                            ContextCompat.RECEIVER_NOT_EXPORTED)
                        tickRegistered = true
                    } else if (!shouldWatch && tickRegistered) {
                        context.unregisterReceiver(tickReceiver)
                        tickRegistered = false
                    }
                    sync()
                    if (initial) {
                        initial = false
                        onReady()
                    }
                }
            } finally {
                if (tickRegistered) context.unregisterReceiver(tickReceiver)
                context.contentResolver.unregisterContentObserver(formatObserver)
            }
        } finally {
            context.unregisterReceiver(timeReceiver)
            signals.close()
        }
    }
}

internal fun hasOffsetChangeBeforeMidnight(now: Instant, zone: ZoneId): Boolean {
    val nextMidnight = now.atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant()
    return zone.rules.nextTransition(now)?.instant?.let { it <= nextMidnight } == true
}
