package com.eve.assistant.calling

import android.telecom.Call
import android.telecom.DisconnectCause
import com.eve.assistant.calling.model.ActiveCallState
import com.eve.assistant.calling.model.CallLogEntry
import com.eve.assistant.calling.model.CallStateEnum
import com.eve.assistant.calling.model.CallType
import com.eve.assistant.calling.model.ContactEntry
import com.eve.assistant.calling.model.ContactNumber
import com.eve.assistant.calling.service.CallNotificationActionPolicy
import com.eve.assistant.calling.service.CallStateHolder
import com.eve.assistant.tools.CallTool
import com.eve.assistant.tools.IntentClassifier
import com.eve.assistant.tools.ToolExecutor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class Phase3CallingTest {

    private val tz: TimeZone = TimeZone.getTimeZone("Asia/Kolkata")
    private var fakeClockMs: Long = 0L

    private lateinit var contacts: FakeContactRepository
    private lateinit var callLog: FakeCallLogRepository
    private lateinit var callManager: FakeCallManager
    private lateinit var callTool: CallTool
    private lateinit var executor: ToolExecutor

    @Before
    fun setUp() {
        CallStateHolder.reset()
        // Fix fake "now" = 2026-12-02 14:00:00 IST
        fakeClockMs = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 2, 14, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        contacts = FakeContactRepository()
        callLog = FakeCallLogRepository()
        callManager = FakeCallManager()
        callTool = CallTool(
            callManager = callManager,
            contactRepository = contacts,
            callLogRepository = callLog,
            clockMs = { fakeClockMs },
            timeZone = tz,
            candidateTtlMs = 120_000L
        )
        executor = ToolExecutor(
            classifier = IntentClassifier(),
            callTool = callTool,
            permissionGranted = { true }
        )
    }

    @After
    fun tearDown() {
        CallStateHolder.reset()
    }

    @Test
    fun multiTurnContactAndNumberDisambiguation_completesFullFlowWithoutGuessing() {
        contacts.addContact(
            ContactEntry(
                id = "1",
                displayName = "Rahul Sharma",
                numbers = listOf(
                    ContactNumber("9876543210", "Mobile"),
                    ContactNumber("0112233445", "Work")
                )
            )
        )
        contacts.addContact(
            ContactEntry(
                id = "2",
                displayName = "Rahul Verma",
                numbers = listOf(ContactNumber("9988776655", "Mobile"))
            )
        )

        // Turn 1: Ambiguous contact -> lists matches
        val t1 = executor.tryHandle("Call Rahul")
        assertNotNull(t1)
        assertTrue(t1!!.spokenResponse.contains("Rahul Sharma"))
        assertTrue(t1.spokenResponse.contains("Rahul Verma"))
        assertNull(callManager.lastPlacedCallNumber)

        // Turn 2: User selects contact ("Rahul Sharma") -> prompts for Mobile vs Work
        val t2 = executor.tryHandle("Rahul Sharma")
        assertNotNull(t2)
        assertTrue(t2!!.spokenResponse.contains("multiple numbers"))
        assertTrue(t2.spokenResponse.contains("Mobile"))
        assertTrue(t2.spokenResponse.contains("Work"))
        assertNull(callManager.lastPlacedCallNumber)

        // Turn 3: User selects number ("Mobile") -> requests final confirmation
        val t3 = executor.tryHandle("Mobile")
        assertNotNull(t3)
        assertTrue(t3!!.requiresConfirmation)
        assertTrue(t3.spokenResponse.contains("9876543210"))
        assertNull(callManager.lastPlacedCallNumber)

        // Turn 4: User confirms ("Yes") -> places exact selected call
        val t4 = executor.tryHandle("Yes")
        assertNotNull(t4)
        assertFalse(t4!!.requiresConfirmation)
        assertEquals("9876543210", callManager.lastPlacedCallNumber)
        assertEquals("Rahul Sharma", callManager.lastPlacedCallName)
    }

    @Test
    fun multiTurnContactResolution_expiresStaleCandidatesAndSupportsCancellation() {
        contacts.addContact(ContactEntry("1", displayName = "Rahul Sharma", numbers = listOf(ContactNumber("9876543210"))))
        contacts.addContact(ContactEntry("2", displayName = "Rahul Verma", numbers = listOf(ContactNumber("9988776655"))))

        // Cancellation aborts cleanly
        executor.tryHandle("Call Rahul")
        assertTrue(callTool.hasPendingResolution())
        val cancelled = executor.tryHandle("Cancel")
        assertNotNull(cancelled)
        assertTrue(cancelled!!.spokenResponse.contains("cancelled", ignoreCase = true))
        assertFalse(callTool.hasPendingResolution())
        assertNull(callManager.lastPlacedCallNumber)

        // Candidate expiration after >120s
        executor.tryHandle("Call Rahul")
        fakeClockMs += 121_000L
        val expiredReply = executor.tryHandle("Rahul Sharma")
        assertNotNull(expiredReply)
        assertTrue(expiredReply!!.spokenResponse.contains("expired", ignoreCase = true))
        assertFalse(callTool.hasPendingResolution())
        assertNull(callManager.lastPlacedCallNumber)
    }

    @Test
    fun callHistoryIntelligence_filtersByYesterdayDateMissedLastAndContactInLocalTimezone() {
        val todayNoon = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 2, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val yesterdayEvening = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 1, 19, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val twoDaysAgo = Calendar.getInstance(tz).apply {
            set(2026, Calendar.NOVEMBER, 30, 15, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        callLog.addLog(CallLogEntry(1L, "9876543210", "Rahul Sharma", CallType.INCOMING, yesterdayEvening, 45))
        callLog.addLog(CallLogEntry(2L, "9111111111", "Priya", CallType.MISSED, todayNoon, 0))
        callLog.addLog(CallLogEntry(3L, "9222222222", "Amit", CallType.OUTGOING, twoDaysAgo, 20))

        // Who called me yesterday? -> ONLY Rahul Sharma (excludes today's Priya and 2-days-ago Amit)
        val yesterdayRes = executor.tryHandle("Who called me yesterday?")!!
        assertTrue(yesterdayRes.spokenResponse.contains("Rahul Sharma"))
        assertFalse(yesterdayRes.spokenResponse.contains("Priya"))

        // Missed call count & list
        val countRes = executor.tryHandle("How many missed calls do I have?")!!
        assertTrue(countRes.spokenResponse.contains("1 missed call"))

        val listMissed = executor.tryHandle("Show missed calls")!!
        assertTrue(listMissed.spokenResponse.contains("Priya"))

        // Last caller
        val lastCaller = executor.tryHandle("Who called me last?")!!
        assertTrue(lastCaller.spokenResponse.contains("Priya"))

        // Specific contact last call
        val rahulLast = executor.tryHandle("When did Rahul last call?")!!
        assertTrue(rahulLast.spokenResponse.contains("Rahul Sharma"))

        // Recent outgoing calls
        val outgoingRes = executor.tryHandle("Show recent outgoing calls")!!
        assertTrue(outgoingRes.spokenResponse.contains("Amit"))
    }

    @Test
    fun callHistoryIntelligence_deniesAccessCleanlyWhenPermissionRevoked() {
        callLog.permissionGranted = false
        callLog.addLog(CallLogEntry(1L, "9876543210", "Rahul", CallType.MISSED, fakeClockMs - 1000, 0))

        val deniedExecutor = ToolExecutor(
            classifier = IntentClassifier(),
            callTool = CallTool(callManager, contacts, callLog, clockMs = { fakeClockMs }),
            permissionGranted = { perm -> perm != android.Manifest.permission.READ_CALL_LOG }
        )

        val res = deniedExecutor.tryHandle("Show missed calls")!!
        assertEquals("permission_required", res.toolId)
        assertTrue(res.spokenResponse.contains("permission", ignoreCase = true))
        assertFalse(res.spokenResponse.contains("Rahul"))
    }

    @Test
    fun callStateHolder_mapsAllTelecomStatesIncludingRejectedAndFailedAndRejectsUnboundControls() {
        assertEquals(CallStateEnum.CONNECTING, CallStateHolder.mapTelecomState(Call.STATE_CONNECTING))
        assertEquals(CallStateEnum.DIALING, CallStateHolder.mapTelecomState(Call.STATE_DIALING))
        assertEquals(CallStateEnum.RINGING, CallStateHolder.mapTelecomState(Call.STATE_RINGING))
        assertEquals(CallStateEnum.ACTIVE, CallStateHolder.mapTelecomState(Call.STATE_ACTIVE))
        assertEquals(CallStateEnum.HOLDING, CallStateHolder.mapTelecomState(Call.STATE_HOLDING))
        assertEquals(CallStateEnum.DISCONNECTING, CallStateHolder.mapTelecomState(Call.STATE_DISCONNECTING))
        assertEquals(CallStateEnum.DISCONNECTED, CallStateHolder.mapTelecomState(Call.STATE_DISCONNECTED))

        // REJECTED & FAILED disconnect causes
        val (rejState, rejMsg) = CallStateHolder.classifyDisconnectState(DisconnectCause.REJECTED, null)
        assertEquals(CallStateEnum.REJECTED, rejState)
        assertTrue(rejMsg!!.contains("rejected", ignoreCase = true))

        val (busyState, busyMsg) = CallStateHolder.classifyDisconnectState(DisconnectCause.BUSY, "User busy")
        assertEquals(CallStateEnum.FAILED, busyState)
        assertEquals("User busy", busyMsg)

        val (errState, errMsg) = CallStateHolder.classifyDisconnectState(DisconnectCause.ERROR, null)
        assertEquals(CallStateEnum.FAILED, errState)
        assertTrue(errMsg!!.contains("failed", ignoreCase = true))

        // Unbound InCallService must safely reject mute/speaker/answer/hangup
        CallStateHolder.simulateStateForTest(ActiveCallState(callState = CallStateEnum.ACTIVE))
        assertFalse(CallStateHolder.answer())
        assertFalse(CallStateHolder.reject())
        assertFalse(CallStateHolder.hangUp())
        assertFalse(CallStateHolder.setMuted(true))
        assertFalse(CallStateHolder.setSpeakerOn(true))
    }

    @Test
    fun notificationActionPolicy_enforcesServiceBindingAndStateAuthorization() {
        val ringing = ActiveCallState(callState = CallStateEnum.RINGING)
        val active = ActiveCallState(callState = CallStateEnum.ACTIVE)
        val idle = ActiveCallState(callState = CallStateEnum.IDLE)

        // Unbound service rejects everything
        assertFalse(CallNotificationActionPolicy.isActionAuthorized(CallNotificationActionPolicy.ACTION_ANSWER, ringing, serviceBound = false))
        assertFalse(CallNotificationActionPolicy.isActionAuthorized(CallNotificationActionPolicy.ACTION_HANGUP, active, serviceBound = false))

        // Answer/Decline strictly require RINGING
        assertTrue(CallNotificationActionPolicy.isActionAuthorized(CallNotificationActionPolicy.ACTION_ANSWER, ringing, serviceBound = true))
        assertTrue(CallNotificationActionPolicy.isActionAuthorized(CallNotificationActionPolicy.ACTION_DECLINE, ringing, serviceBound = true))
        assertFalse(CallNotificationActionPolicy.isActionAuthorized(CallNotificationActionPolicy.ACTION_ANSWER, active, serviceBound = true))
        assertFalse(CallNotificationActionPolicy.isActionAuthorized(CallNotificationActionPolicy.ACTION_DECLINE, idle, serviceBound = true))

        // Hang Up requires active call
        assertTrue(CallNotificationActionPolicy.isActionAuthorized(CallNotificationActionPolicy.ACTION_HANGUP, active, serviceBound = true))
        assertFalse(CallNotificationActionPolicy.isActionAuthorized(CallNotificationActionPolicy.ACTION_HANGUP, idle, serviceBound = true))
        assertFalse(CallNotificationActionPolicy.isActionAuthorized("com.evil.UNKNOWN", active, serviceBound = true))
    }
}
