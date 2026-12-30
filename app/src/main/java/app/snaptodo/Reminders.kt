package app.snaptodo

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.time.format.DateTimeFormatter

object Reminders {
    private const val CHANNEL = "reminders"
    const val REMIND = "app.snaptodo.REMIND"
    const val DONE = "app.snaptodo.DONE"

    fun createChannel(c: Context) {
        c.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "待办提醒", NotificationManager.IMPORTANCE_HIGH))
    }

    fun schedule(c: Context, item: Item) {
        cancel(c, item.id)
        val at = item.remindAt ?: return
        if (item.done || at <= System.currentTimeMillis()) return
        // 用不精确闹钟：不需要额外权限，可能晚几分钟
        c.getSystemService(AlarmManager::class.java)
            .setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, broadcast(c, REMIND, item.id))
    }

    fun cancel(c: Context, id: Long) {
        c.getSystemService(AlarmManager::class.java).cancel(broadcast(c, REMIND, id))
        c.getSystemService(NotificationManager::class.java).cancel(id.toInt())
    }

    fun show(c: Context, item: Item) {
        val open = PendingIntent.getActivity(
            c, item.id.toInt(),
            Intent(c, MainActivity::class.java).setData(Uri.parse("snaptodo://item/${item.id}")),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val detail = listOfNotNull(item.code?.let { "取件码 $it" }, item.amount?.let { "¥$it" }, dueText(item))
            .joinToString(" · ")
        val n = Notification.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(item.title.ifBlank { item.type.label })
            .setContentText(detail)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(open)
            .setAutoCancel(true)
            .addAction(Notification.Action.Builder(null, "已处理", broadcast(c, DONE, item.id)).build())
            .build()
        c.getSystemService(NotificationManager::class.java).notify(item.id.toInt(), n)
    }

    private fun broadcast(c: Context, action: String, id: Long) = PendingIntent.getBroadcast(
        c, 0,
        Intent(c, ReminderReceiver::class.java).setAction(action).setData(Uri.parse("snaptodo://item/$id")),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
}

private val dateFmt = DateTimeFormatter.ofPattern("M月d日")
private val dateTimeFmt = DateTimeFormatter.ofPattern("M月d日 HH:mm")
fun timeText(ms: Long): String = ms.toLocal().format(dateTimeFmt)
fun dueText(i: Item): String? = i.due?.toLocal()?.format(if (i.dateOnly) dateFmt else dateTimeFmt)

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val id = intent.data?.lastPathSegment?.toLongOrNull() ?: return
        when (intent.action) {
            Reminders.REMIND -> c.repo.get(id)?.takeIf { !it.done }?.let { Reminders.show(c, it) }
            Reminders.DONE -> c.repo.setDone(id, true)
        }
    }
}

/** 重启、改时间、应用更新后闹钟会丢，重新挂上。 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        c.repo.rescheduleAll()
        ScanWorker.watch(c)
    }
}
