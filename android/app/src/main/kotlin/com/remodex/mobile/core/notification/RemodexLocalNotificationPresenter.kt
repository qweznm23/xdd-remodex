package com.remodex.mobile.core.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import com.remodex.mobile.MainActivity
import com.remodex.mobile.R
import com.remodex.mobile.core.model.PendingApprovalRequest
import com.remodex.mobile.core.model.PendingStructuredInputRequest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Local-only notifications (no push). Shows when the app is backgrounded and posting is allowed.
 * Dedupes rapid repeats like iOS [CodexService+Notifications.swift].
 */
class RemodexLocalNotificationPresenter(
    private val appContext: Context,
) {
    private val dedupeRunCompletion = ConcurrentHashMap<String, Long>()
    private val dedupeStructured = ConcurrentHashMap<String, Long>()
    private val dedupeApproval = ConcurrentHashMap<String, Long>()

    fun maybeNotifyRunCompletion(
        threadId: String,
        turnId: String?,
        kind: RunCompletionAttentionKind,
        displayTitle: String,
    ) {
        if (AppForegroundTracker.isInForeground) return
        if (!canPostNotifications()) return
        val th = threadId.trim()
        if (th.isEmpty()) return
        val now = System.currentTimeMillis()
        pruneOlderThan(dedupeRunCompletion, now, DEDUPE_WINDOW_MS)
        val dedupeKey = runCompletionDedupeKey(th, turnId, kind, now)
        if (isDedupedRecently(dedupeRunCompletion, dedupeKey, now)) return
        dedupeRunCompletion[dedupeKey] = now

        val bodyRes =
            when (kind) {
                RunCompletionAttentionKind.Completed -> R.string.notification_run_completed_body
                RunCompletionAttentionKind.Failed -> R.string.notification_run_failed_body
            }
        showNotification(
            notificationId = stableNotificationId(NOTIFICATION_ID_RUN_BASE, dedupeKey),
            tag = "run|$dedupeKey",
            title = displayTitle.ifBlank { appContext.getString(R.string.app_name) },
            body = appContext.getString(bodyRes),
            contentIntent =
                contentIntent(
                    threadId = th,
                    turnId = turnId,
                    source = SOURCE_RUN_COMPLETION,
                ),
        )
    }

    fun maybeNotifyPendingApproval(
        request: PendingApprovalRequest,
        displayTitle: String,
    ) {
        if (AppForegroundTracker.isInForeground) return
        if (!canPostNotifications()) return
        val th = request.threadId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val now = System.currentTimeMillis()
        pruneOlderThan(dedupeApproval, now, DEDUPE_WINDOW_MS)
        val dedupeKey = "${th}|${request.id}"
        if (isDedupedRecently(dedupeApproval, dedupeKey, now)) return
        dedupeApproval[dedupeKey] = now

        val notificationId = stableNotificationId(NOTIFICATION_ID_APPROVAL_BASE, dedupeKey)
        val tag = "approval|$dedupeKey"
        val title = displayTitle.ifBlank { appContext.getString(R.string.app_name) }
        val commandPreview = request.command?.trim()?.takeIf { it.isNotEmpty() }
            ?: request.reason?.trim()?.takeIf { it.isNotEmpty() }
        val body = commandPreview ?: appContext.getString(R.string.notification_approval_body)
        val actionToken = issueActionToken(appContext, request.id)
        val allowAction = NotificationCompat.Action.Builder(
            0,
            appContext.getString(R.string.notification_action_allow),
            actionBroadcastIntent(
                action = NotificationActionReceiver.ACTION_APPROVE_ONCE,
                requestId = request.id,
                tag = tag,
                notificationId = notificationId,
                title = title,
                token = actionToken,
                requestCode = notificationId * 2 + 1,
            ),
        ).build()
        val denyAction = NotificationCompat.Action.Builder(
            0,
            appContext.getString(R.string.notification_action_deny),
            actionBroadcastIntent(
                action = NotificationActionReceiver.ACTION_DENY,
                requestId = request.id,
                tag = tag,
                notificationId = notificationId,
                title = title,
                token = actionToken,
                requestCode = notificationId * 2 + 2,
            ),
        ).build()

        showNotification(
            notificationId = notificationId,
            tag = tag,
            title = title,
            body = body,
            contentIntent =
                contentIntent(
                    threadId = th,
                    turnId = request.turnId?.trim()?.takeIf { it.isNotEmpty() },
                    source = SOURCE_PENDING_APPROVAL,
                ),
            actions = listOf(allowAction, denyAction),
        )
    }

    fun maybeNotifyStructuredInput(
        request: PendingStructuredInputRequest,
        displayTitle: String,
    ) {
        if (AppForegroundTracker.isInForeground) return
        if (!canPostNotifications()) return
        val th = request.threadId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val now = System.currentTimeMillis()
        pruneOlderThan(dedupeStructured, now, DEDUPE_WINDOW_MS)
        val dedupeKey = "${th}|${request.id}"
        if (isDedupedRecently(dedupeStructured, dedupeKey, now)) return
        dedupeStructured[dedupeKey] = now

        val notificationId = stableNotificationId(NOTIFICATION_ID_INPUT_BASE, dedupeKey)
        val tag = "input|$dedupeKey"
        val title = displayTitle.ifBlank { appContext.getString(R.string.app_name) }
        val singleQuestion = request.questions.singleOrNull()?.takeIf { !it.isSecret }
        val n = request.questions.size
        val body =
            if (singleQuestion != null) {
                singleQuestion.question.ifBlank { singleQuestion.header }
                    .ifBlank { appContext.getString(R.string.notification_structured_input_one) }
            } else if (n == 1) {
                appContext.getString(R.string.notification_structured_input_one)
            } else {
                appContext.getString(R.string.notification_structured_input_many, n)
            }
        val actions = if (singleQuestion != null) {
            val actionToken = issueActionToken(appContext, request.id)
            val remoteInput = RemoteInput.Builder(NotificationActionReceiver.KEY_TEXT_REPLY)
                .setLabel(appContext.getString(R.string.notification_reply_hint))
                .build()
            val replyIntent = actionBroadcastIntent(
                action = NotificationActionReceiver.ACTION_QUICK_REPLY,
                requestId = request.id,
                tag = tag,
                notificationId = notificationId,
                title = title,
                token = actionToken,
                questionId = singleQuestion.id,
                requestCode = notificationId * 2 + 3,
                mutable = true,
            )
            listOf(
                NotificationCompat.Action.Builder(
                    0,
                    appContext.getString(R.string.notification_action_reply),
                    replyIntent,
                ).addRemoteInput(remoteInput).build(),
            )
        } else {
            emptyList()
        }
        showNotification(
            notificationId = notificationId,
            tag = tag,
            title = title,
            body = body,
            contentIntent =
                contentIntent(
                    threadId = th,
                    turnId = request.turnId?.trim()?.takeIf { it.isNotEmpty() },
                    source = SOURCE_STRUCTURED_INPUT,
                ),
            actions = actions,
        )
    }

    private fun canPostNotifications(): Boolean {
        return LocalNotificationSettings.canPostNotifications(appContext)
    }

    private fun contentIntent(
        threadId: String,
        turnId: String?,
        source: String,
    ): PendingIntent {
        val token = issueLaunchToken(appContext, threadId)
        val intent =
            Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_THREAD_ID, threadId)
                putExtra(EXTRA_TURN_ID, turnId.orEmpty())
                putExtra(EXTRA_SOURCE, source)
                putExtra(EXTRA_LAUNCH_TOKEN, token)
            }
        val flags =
            PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    PendingIntent.FLAG_IMMUTABLE
                } else {
                    0
                }
        return PendingIntent.getActivity(appContext, source.hashCode() xor threadId.hashCode(), intent, flags)
    }

    private fun actionBroadcastIntent(
        action: String,
        requestId: String,
        tag: String,
        notificationId: Int,
        title: String,
        token: String,
        requestCode: Int,
        questionId: String? = null,
        mutable: Boolean = false,
    ): PendingIntent {
        val intent = Intent(appContext, NotificationActionReceiver::class.java).apply {
            this.action = action
            putExtra(NotificationActionReceiver.EXTRA_REQUEST_ID, requestId)
            putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_TAG, tag)
            putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, notificationId)
            putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_TITLE, title)
            putExtra(NotificationActionReceiver.EXTRA_ACTION_TOKEN, token)
            if (questionId != null) {
                putExtra(NotificationActionReceiver.EXTRA_QUESTION_ID, questionId)
            }
        }
        val mutability = if (mutable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_IMMUTABLE
        } else {
            0
        }
        return PendingIntent.getBroadcast(appContext, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutability)
    }

    private fun showNotification(
        notificationId: Int,
        tag: String,
        title: String,
        body: String,
        contentIntent: PendingIntent,
        actions: List<NotificationCompat.Action> = emptyList(),
    ) {
        val builder =
            NotificationCompat.Builder(appContext, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setContentIntent(contentIntent)
                .setAutoCancel(true)
        actions.forEach(builder::addAction)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            androidx.core.content.ContextCompat.checkSelfPermission(
                appContext,
                android.Manifest.permission.POST_NOTIFICATIONS,
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        try {
            NotificationManagerCompat.from(appContext).notify(tag, notificationId, builder.build())
        } catch (_: SecurityException) {
            // Permission may have been revoked between check and post.
        }
    }

    private fun runCompletionDedupeKey(
        threadId: String,
        turnId: String?,
        kind: RunCompletionAttentionKind,
        now: Long,
    ): String {
        val t = turnId?.trim()?.takeIf { it.isNotEmpty() }
        return if (t != null) {
            "$threadId|$t|${kind.name}"
        } else {
            val bucket = now / 30_000
            "$threadId|${kind.name}|$bucket"
        }
    }

    companion object {
        const val CHANNEL_ID = "remodex_local_attention"
        const val EXTRA_THREAD_ID = "remodex.extra.THREAD_ID"
        const val EXTRA_TURN_ID = "remodex.extra.TURN_ID"
        const val EXTRA_SOURCE = "remodex.extra.SOURCE"
        const val EXTRA_LAUNCH_TOKEN = "remodex.extra.LAUNCH_TOKEN"

        const val SOURCE_RUN_COMPLETION = "remodex.runCompletion"
        const val SOURCE_PENDING_APPROVAL = "remodex.pendingApproval"
        const val SOURCE_STRUCTURED_INPUT = "remodex.structuredUserInput"

        private const val DEDUPE_WINDOW_MS = 60_000L
        private const val NOTIFICATION_ID_RUN_BASE = 10_000
        private const val NOTIFICATION_ID_APPROVAL_BASE = 20_000
        private const val NOTIFICATION_ID_INPUT_BASE = 30_000
        private const val LAUNCH_TOKEN_PREFS = "remodex_notification_launch_tokens"
        private const val LAUNCH_TOKEN_BYTES = 32
        private val launchThreadIdRegex = Regex("^[A-Za-z0-9_:-]{1,160}$")
        private val launchTokenRandom = SecureRandom()

        internal fun isValidLaunchThreadId(threadId: String): Boolean =
            launchThreadIdRegex.matches(threadId.trim())

        fun consumeLaunchToken(
            context: Context,
            intent: Intent,
            threadId: String,
        ): Boolean {
            val tid = threadId.trim().takeIf { it.isNotEmpty() } ?: return false
            if (!launchThreadIdRegex.matches(tid)) return false
            val token = intent.getStringExtra(EXTRA_LAUNCH_TOKEN)?.trim()?.takeIf { it.isNotEmpty() } ?: return false
            val prefs = context.applicationContext.getSharedPreferences(LAUNCH_TOKEN_PREFS, Context.MODE_PRIVATE)
            val key = tokenPrefsKey(tid)
            val expected = prefs.getString(key, null) ?: return false
            if (expected != token) return false
            prefs.edit().remove(key).apply()
            return true
        }

        fun ensureChannelCreated(appContext: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val ctx = appContext.applicationContext
            val mgr = ctx.getSystemService(NotificationManager::class.java) ?: return
            val channel =
                NotificationChannel(
                    CHANNEL_ID,
                    ctx.getString(R.string.notification_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = ctx.getString(R.string.notification_channel_description)
                    enableVibration(false)
                }
            mgr.createNotificationChannel(channel)
        }

        private fun pruneOlderThan(
            map: ConcurrentHashMap<String, Long>,
            now: Long,
            windowMs: Long,
        ) {
            val cutoff = now - windowMs
            map.entries.removeIf { it.value < cutoff }
        }

        private fun isDedupedRecently(
            map: ConcurrentHashMap<String, Long>,
            key: String,
            now: Long,
        ): Boolean {
            val prev = map[key] ?: return false
            return now - prev <= DEDUPE_WINDOW_MS
        }

        private fun stableNotificationId(
            base: Int,
            key: String,
        ): Int {
            val h = key.hashCode()
            return base + (h and 0x0FFF)
        }

        private fun issueLaunchToken(
            context: Context,
            threadId: String,
        ): String {
            val bytes = ByteArray(LAUNCH_TOKEN_BYTES)
            launchTokenRandom.nextBytes(bytes)
            val token = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            context.applicationContext
                .getSharedPreferences(LAUNCH_TOKEN_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(tokenPrefsKey(threadId), token)
                .apply()
            return token
        }

        fun consumeActionToken(
            context: Context,
            intent: Intent,
            requestId: String,
        ): Boolean {
            val rid = requestId.trim().takeIf { it.isNotEmpty() } ?: return false
            val token = intent.getStringExtra(NotificationActionReceiver.EXTRA_ACTION_TOKEN)?.trim()?.takeIf { it.isNotEmpty() } ?: return false
            val prefs = context.applicationContext.getSharedPreferences(LAUNCH_TOKEN_PREFS, Context.MODE_PRIVATE)
            val key = actionPrefsKey(rid)
            val expected = prefs.getString(key, null) ?: return false
            if (expected != token) return false
            prefs.edit().remove(key).apply()
            return true
        }

        private fun issueActionToken(
            context: Context,
            requestId: String,
        ): String {
            val bytes = ByteArray(LAUNCH_TOKEN_BYTES)
            launchTokenRandom.nextBytes(bytes)
            val token = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            context.applicationContext
                .getSharedPreferences(LAUNCH_TOKEN_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(actionPrefsKey(requestId), token)
                .apply()
            return token
        }

        private fun tokenPrefsKey(threadId: String): String = "thread:${threadId.trim()}"
        private fun actionPrefsKey(requestId: String): String = "action:${requestId.trim()}"
    }
}
