package com.vic.inkflow.util

import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970

/**
 * Wall-clock millis on iOS: the shared model deliberately has no clock
 * (timestamps default to 0), so the platform mints them here.
 */
fun iosNowMillis(): Long {
    // NSDate() gives "now"; timeIntervalSince1970 is the epoch millis basis.
    val seconds = NSDate().timeIntervalSince1970()
    return (seconds * 1000.0).toLong()
}
