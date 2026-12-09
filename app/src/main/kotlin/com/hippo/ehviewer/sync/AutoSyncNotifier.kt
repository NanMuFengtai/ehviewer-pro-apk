package com.hippo.ehviewer.sync

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.PendingIntentCompat
import androidx.core.content.ContextCompat
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.ui.MainActivity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import splitties.init.appCtx

/**
 * 自动同步的通知。只在**自动**那条路上用——手动同步时用户就在界面上，不该再弹一条。
 *
 * 两条规矩：
 * - 冲突 → 提示一次，点开进 App（设置 → 高级 → WebDAV 同步里有冲突区）；
 * - 失败 → **不反复弹**，连续两次才提示一次（计数与阈值见 [shouldNotifyFailure]）。
 */
object AutoSyncNotifier {
    private const val CHANNEL_ID = "WebDavSyncNotification"
    private const val NOTIFY_CONFLICT = 1001
    private const val NOTIFY_FAILURE = 1002

    private fun ensureChannel(context: Context): NotificationManagerCompat {
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(
            NotificationChannelCompat
                .Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName("WebDAV 同步")
                .setDescription("自动同步的结果与需要处理的冲突")
                .build(),
        )
        return manager
    }

    /**
     * 通知点击后打开 App。
     *
     * 说明：目前没有「直接落到设置页冲突区」的导航参数——App 是单 Activity + Compose
     * Navigation，要精确跳转得给 MainActivity 加一套 startDestination 覆盖，改动面比这条
     * 通知大得多。所以这里只保证「点了进 App」，标题和正文写明去哪看。
     */
    private fun contentIntent(context: Context): PendingIntent? {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntentCompat.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT,
            false,
        )
    }

    /**
     * 真去发通知。`runCatching` 挡不住 lint 的 `MissingPermission`——
     * Android 13+ 没有 POST_NOTIFICATIONS 时 notify 会被系统静默丢弃，
     * lint 要求先显式判断权限（`lintRelease` 会因此红、挡合入）。
     */
    private fun post(context: Context, manager: NotificationManagerCompat, id: Int, notification: android.app.Notification) {
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) return
        runCatching { manager.notify(id, notification) }
    }

    /** 本轮自动同步产生了冲突就提示一次。没有冲突什么都不做。 */
    fun notifyConflictsIfAny() {
        val count = conflictCount(Settings.webDavConflicts.value)
        if (count <= 0) return
        val context = appCtx
        val manager = ensureChannel(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setAutoCancel(true)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("同步有 $count 处冲突待处理")
            .setContentText("两台设备改同一条，合并时保留了其中一边。去 设置 → 高级 → WebDAV 同步 选保留哪个版本")
            .setStyle(NotificationCompat.BigTextStyle())
            .setContentIntent(contentIntent(context))
            .build()
        post(context, manager, NOTIFY_CONFLICT, notification)
    }

    /** 连续失败到阈值时提示一次；调用方负责把计数归零。 */
    fun notifyRepeatedFailure(streak: Int) {
        val context = appCtx
        val manager = ensureChannel(context)
        val last = Settings.webDavLastResult.value?.takeIf { it.isNotBlank() }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setAutoCancel(true)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("自动同步连续失败 $streak 次")
            .setContentText(last ?: "检查服务器地址与网络；点开可手动同步一次看具体原因")
            .setStyle(NotificationCompat.BigTextStyle())
            .setContentIntent(contentIntent(context))
            .build()
        post(context, manager, NOTIFY_FAILURE, notification)
    }

    /**
     * `webdav_conflicts` 存的是冲突数组 JSON。读不出来的当 0——
     * 这里只是「要不要弹通知」，解析失败时宁可安静，也别因为脏数据崩在后台任务里。
     */
    internal fun conflictCount(raw: String?): Int {
        if (raw.isNullOrBlank()) return 0
        return runCatching {
            Json.parseToJsonElement(raw).jsonArray.size
        }.getOrDefault(0)
    }
}
