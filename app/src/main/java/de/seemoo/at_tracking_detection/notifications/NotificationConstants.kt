package de.seemoo.at_tracking_detection.notifications

object NotificationConstants {
    const val CHANNEL_ID = "channel_id"
    const val INFO_CHANNEL_ID = "info_channel"
    /** Ongoing notification while capture mode is recording. */
    const val CAPTURE_CHANNEL_ID = "capture_channel"
    /** Texts the debug server sends (see ServerMessages); created with the first one. */
    const val SERVER_MESSAGES_CHANNEL_ID = "server_messages"
    /** Ongoing notification while app usage is uploaded live (see AppUsageLiveService). */
    const val APP_USAGE_CHANNEL_ID = "app_usage_channel"
    const val FALSE_ALARM_ACTION = "de.seemoo.at_tracking_detection.FALSE_ALARM"
    const val IGNORE_DEVICE_ACTION = "de.seemoo.at_tracking_detection.IGNORE_DEVICE"
    const val CLICKED_ACTION = "de.seemoo.at_tracking_detection.CLICKED_ACTION"
    const val DISMISSED_ACTION = "de.seemoo.at_tracking_detection.DISMISSED_ACTION"
    const val FALSE_ALARM_CODE = 1
    const val IGNORE_DEVICE_CODE = 2
    const val CLICKED_CODE = 3
    const val DISMISSED_CODE = 4
    const val NOTIFICATION_CHANNEL_NAME = "Tracking Alarm"
    const val NOTIFICATION_CHANNEL_ERROR = "Error"
    const val NOTIFICATION_CHANNEL_INFO = "General Information"
    const val NOTIFICATION_CHANNEL_CAPTURE = "Capture mode"
    const val NOTIFICATION_CHANNEL_SERVER_MESSAGES = "Server messages"
}