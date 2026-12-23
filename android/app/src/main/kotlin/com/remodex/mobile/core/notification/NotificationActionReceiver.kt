package com.remodex.mobile.core.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import com.remodex.mobile.AppContainer
import com.remodex.mobile.R
import com.remodex.mobile.core.error.CodexServiceError
import com.remodex.mobile.core.model.PendingApprovalDecision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Handles inline notification actions (Approve / Deny / RemoteInput quick reply)
 * modeled after official Antigravity's InteractionActionReceiver.
 */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val requestId = intent.getStringExtra(EXTRA_REQUEST_ID)?.trim().orEmpty()
        val tag = intent.getStringExtra(EXTRA_NOTIFICATION_TAG)?.trim().orEmpty()
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0)
        val title = intent.getStringExtra(EXTRA_NOTIFICATION_TITLE)?.takeIf { it.isNotBlank() }
            ?: context.getString(R.string.app_name)
        if (requestId.isEmpty() || !RemodexLocalNotificationPresenter.consumeActionToken(context, intent, requestId)) {
            return
        }

        val pendingResult = goAsync()
        val appContext = context.applicationContext
        receiverScope.launch {
            try {
                when (action) {
                    ACTION_APPROVE_ONCE -> {
                        AppContainer.codexRepository.resolvePendingApproval(requestId, PendingApprovalDecision.Accept)
                        postFeedback(appContext, tag, notificationId, title, appContext.getString(R.string.notification_action_approved))
                    }
                    ACTION_DENY -> {
                        AppContainer.codexRepository.resolvePendingApproval(requestId, PendingApprovalDecision.Decline)
                        postFeedback(appContext, tag, notificationId, title, appContext.getString(R.string.notification_action_denied))
                    }
                    ACTION_QUICK_REPLY -> {
                        val questionId = intent.getStringExtra(EXTRA_QUESTION_ID)?.trim().orEmpty()
                        val replyText = RemoteInput.getResultsFromIntent(intent)
                            ?.getCharSequence(KEY_TEXT_REPLY)
                            ?.toString()
                            ?.trim()
                            .orEmpty()
                        if (questionId.isEmpty() || replyText.isEmpty()) {
                            return@launch
                        }
                        AppContainer.codexRepository.resolvePendingStructuredInput(
                            requestId = requestId,
                            answersByQuestionId = mapOf(questionId to listOf(replyText)),
                        )
                        postFeedback(appContext, tag, notificationId, title, appContext.getString(R.string.notification_reply_sent))
                    }
                }
            } catch (error: Exception) {
                Log.w("RemodexNotifAction", "action=$action requestId=$requestId failed", error)
                val messageRes = when (error) {
                    is CodexServiceError.NoPendingApproval,
                    is CodexServiceError.NoPendingUserInput,
                    -> R.string.notification_action_expired
                    else -> R.string.notification_action_failed
                }
                postFeedback(appContext, tag, notificationId, title, appContext.getString(messageRes))
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun postFeedback(
        context: Context,
        tag: String,
        notificationId: Int,
        title: String,
        body: String,
    ) {
        if (notificationId == 0 || !LocalNotificationSettings.canPostNotifications(context)) return
        val builder = NotificationCompat.Builder(context, RemodexLocalNotificationPresenter.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setTimeoutAfter(4_000L)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.POST_NOTIFICATIONS,
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        try {
            if (tag.isNotEmpty()) {
                NotificationManagerCompat.from(context).notify(tag, notificationId, builder.build())
            } else {
                NotificationManagerCompat.from(context).notify(notificationId, builder.build())
            }
        } catch (error: SecurityException) {
            Log.w("RemodexNotifyAction", "postFeedback denied by notification permission", error)
        }
    }

    companion object {
        const val ACTION_APPROVE_ONCE = "com.remodex.mobile.action.NOTIFICATION_APPROVE_ONCE"
        const val ACTION_DENY = "com.remodex.mobile.action.NOTIFICATION_DENY"
        const val ACTION_QUICK_REPLY = "com.remodex.mobile.action.NOTIFICATION_QUICK_REPLY"

        const val EXTRA_REQUEST_ID = "remodex.extra.NOTIFICATION_REQUEST_ID"
        const val EXTRA_QUESTION_ID = "remodex.extra.NOTIFICATION_QUESTION_ID"
        const val EXTRA_NOTIFICATION_TAG = "remodex.extra.NOTIFICATION_TAG"
        const val EXTRA_NOTIFICATION_ID = "remodex.extra.NOTIFICATION_ID"
        const val EXTRA_NOTIFICATION_TITLE = "remodex.extra.NOTIFICATION_TITLE"
        const val EXTRA_ACTION_TOKEN = "remodex.extra.NOTIFICATION_ACTION_TOKEN"
        const val KEY_TEXT_REPLY = "remodex.key.TEXT_REPLY"

        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
