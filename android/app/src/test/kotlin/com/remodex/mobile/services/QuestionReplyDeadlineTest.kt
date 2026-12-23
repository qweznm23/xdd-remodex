package com.remodex.mobile.services
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import java.util.concurrent.TimeoutException

class QuestionReplyDeadlineTest {
 @Test fun ownedDeadlineRetainsTimeoutCauseAndStage()=runTest {
  val error=assertFailsWith<TimeoutException>{questionReplyDeadline(50){delay(100);"late"}}
  assertTrue(error.cause is TimeoutCancellationException)
  assertTrue(error.message!!.contains("stage=question_reply_send"))
 }
 @Test fun parentCancellationAndInnerDeadlineAreNotReclassified()=runTest {
  val cancellation=CancellationException("left conversation")
  val actual=assertFailsWith<CancellationException>{questionReplyDeadline<String>{throw cancellation}}
  assertTrue(generateSequence<Throwable>(actual) { it.cause }.any { it === cancellation })
  assertFailsWith<TimeoutCancellationException>{questionReplyDeadline(100){withTimeout(20){delay(50);"late"}}}
 }

 @Test fun questionTurnInheritsSpeedAndDoesNotResendModelOrEffort() {
  for (text in listOf("<send_user_message_question_reply>[]</send_user_message_question_reply>", "历史答复")) {
   val legacy = questionTurnParams("thread", text, "client", false).map
   assertEquals(setOf("threadId", "clientUserMessageId", "input"), legacy.keys)
   val modern = questionTurnParams("thread", text, "client", true).map
   assertEquals(2L, modern.getValue("remodexRuntimeSettingsVersion").longValue)
   assertEquals(legacy, modern - "remodexRuntimeSettingsVersion")
  }
 }
}
