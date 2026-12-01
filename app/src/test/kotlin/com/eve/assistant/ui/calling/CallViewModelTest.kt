package com.eve.assistant.ui.calling

import android.app.Application
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.eve.assistant.calling.FakeCallLogRepository
import com.eve.assistant.calling.FakeCallManager
import com.eve.assistant.calling.FakeContactRepository
import com.eve.assistant.calling.model.CallLogEntry
import com.eve.assistant.calling.model.CallType
import com.eve.assistant.calling.model.ContactEntry
import com.eve.assistant.calling.model.ContactNumber
import com.eve.assistant.calling.model.ContactSearchResult
import com.eve.assistant.calling.repository.CallLogRepository
import com.eve.assistant.calling.repository.ContactRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class CallViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val viewModelStore = ViewModelStore()
    private var nextVmKey = 0

    @Suppress("UNCHECKED_CAST")
    private fun track(factory: () -> CallViewModel): CallViewModel {
        return ViewModelProvider(
            viewModelStore,
            object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T = factory() as T
            }
        )["test-vm-${nextVmKey++}", CallViewModel::class.java]
    }

    /**
     * Minimal Application stub compatible with JVM unit tests so AndroidCallManager
     * and repository constructors can execute without Robolectric.
     */
    private class TestApplication(
        private val grantPermissions: Boolean = false
    ) : Application() {
        override fun getPackageName(): String = "com.eve.assistant"

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            return InMemorySharedPreferences()
        }

        override fun checkPermission(permission: String, pid: Int, uid: Int): Int {
            return if (grantPermissions) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
        }

        override fun checkSelfPermission(permission: String): Int {
            return if (grantPermissions) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
        }

        override fun getSystemService(name: String): Any? = null
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = data
        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            override fun putString(key: String?, value: String?) = apply { if (key != null) data[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {}
            override fun putInt(key: String?, value: Int) = apply { if (key != null) data[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) data[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) data[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) data[key] = value }
            override fun remove(key: String?) = apply { data.remove(key) }
            override fun clear() = apply { data.clear() }
            override fun commit(): Boolean = true
            override fun apply() {}
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun applicationOnlyConstructor_succeedsViaReflectionAndAndroidViewModelFactory() = runTest {
        val app = TestApplication()

        // Direct reflection lookup mirroring ViewModelProvider.AndroidViewModelFactory
        val constructor = CallViewModel::class.java.getConstructor(Application::class.java)
        assertNotNull(constructor)

        val vmFromReflection = track { constructor.newInstance(app) }
        assertNotNull(vmFromReflection)

        // Full AndroidViewModelFactory + ViewModelStore instantiation
        val vmFromFactory = ViewModelProvider(
            viewModelStore,
            ViewModelProvider.AndroidViewModelFactory.getInstance(app)
        )[CallViewModel::class.java]
        assertNotNull(vmFromFactory)

        advanceUntilIdle()
        assertFalse(vmFromFactory.uiState.value.isLoadingData)
    }

    @Test
    fun refreshState_loadsContactsAndCallLogsOnBackgroundThread() = runTest {
        val app = TestApplication()
        val mainThreadName = Thread.currentThread().name
        var contactsQueryThread: String? = null
        var callLogQueryThread: String? = null

        val contactsData = listOf(
            ContactEntry(
                id = "c1",
                displayName = "Rahul Sharma",
                numbers = listOf(ContactNumber("9876543210", "Mobile"))
            )
        )
        val callLogData = listOf(
            CallLogEntry(
                id = 1L,
                number = "9876543210",
                cachedName = "Rahul Sharma",
                type = CallType.OUTGOING,
                timestampMillis = 1_700_000_000_000L,
                durationSeconds = 30L
            )
        )

        val fakeContacts = object : ContactRepository {
            override fun hasPermission(): Boolean = true
            override fun searchByName(query: String): ContactSearchResult = ContactSearchResult.NoMatch
            override fun getAllContacts(limit: Int): List<ContactEntry> {
                contactsQueryThread = Thread.currentThread().name
                return contactsData.take(limit)
            }
            override fun getContactByNumber(phoneNumber: String): ContactEntry? = contactsData.firstOrNull()
        }

        val fakeCallLog = object : CallLogRepository {
            override fun hasPermission(): Boolean = true
            override fun getRecentCalls(limit: Int): List<CallLogEntry> {
                callLogQueryThread = Thread.currentThread().name
                return callLogData.take(limit)
            }
            override fun getLastOutgoingCall(): CallLogEntry? = callLogData.firstOrNull()
        }

        val viewModel = track { CallViewModel(app, FakeCallManager(), fakeContacts, fakeCallLog) }

        val deadline = System.currentTimeMillis() + 3000
        while (viewModel.uiState.value.isLoadingData && System.currentTimeMillis() < deadline) {
            Thread.sleep(15)
        }
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.isLoadingData)
        assertEquals(1, state.contactsList.size)
        assertEquals("Rahul Sharma", state.contactsList.first().displayName)
        assertEquals(1, state.recentCalls.size)
        assertNotNull(contactsQueryThread)
        assertNotNull(callLogQueryThread)
        assertFalse("Contacts query must execute on Dispatchers.IO, not Main thread", contactsQueryThread == mainThreadName)
        assertFalse("Call log query must execute on Dispatchers.IO, not Main thread", callLogQueryThread == mainThreadName)
    }

    @Test
    fun refreshState_permissionDeniedAndRevocation_clearsListsSafely() = runTest {
        val app = TestApplication()
        val fakeContacts = FakeContactRepository(permissionGranted = true).apply {
            addContact(
                ContactEntry(
                    id = "1",
                    displayName = "Alice",
                    numbers = listOf(ContactNumber("9876500000"))
                )
            )
        }
        val fakeCallLog = FakeCallLogRepository(permissionGranted = true).apply {
            addLog(
                CallLogEntry(
                    id = 1L,
                    number = "9876500000",
                    cachedName = "Alice",
                    type = CallType.INCOMING,
                    timestampMillis = 1000L,
                    durationSeconds = 12L
                )
            )
        }

        val viewModel = track { CallViewModel(app, FakeCallManager(), fakeContacts, fakeCallLog) }
        val deadline1 = System.currentTimeMillis() + 3000
        while (viewModel.uiState.value.isLoadingData && System.currentTimeMillis() < deadline1) {
            Thread.sleep(15)
        }
        assertEquals(1, viewModel.uiState.value.contactsList.size)
        assertEquals(1, viewModel.uiState.value.recentCalls.size)

        // Simulate user revoking permissions in Android Settings
        fakeContacts.permissionGranted = false
        fakeCallLog.permissionGranted = false
        viewModel.refreshState()

        val deadline2 = System.currentTimeMillis() + 3000
        while (viewModel.uiState.value.isLoadingData && System.currentTimeMillis() < deadline2) {
            Thread.sleep(15)
        }

        val revokedState = viewModel.uiState.value
        assertFalse(revokedState.hasContactsPermission)
        assertFalse(revokedState.hasCallLogPermission)
        assertTrue(revokedState.contactsList.isEmpty())
        assertTrue(revokedState.recentCalls.isEmpty())
    }

    @Test
    fun refreshState_handlesQueryExceptionsAndDuplicateCallsGracefully() = runTest {
        val app = TestApplication()
        val attemptedCount = AtomicInteger(0)

        val failingContacts = object : ContactRepository {
            override fun hasPermission(): Boolean = true
            override fun searchByName(query: String): ContactSearchResult = ContactSearchResult.NoMatch
            override fun getAllContacts(limit: Int): List<ContactEntry> {
                Thread.sleep(40)
                attemptedCount.incrementAndGet()
                throw SecurityException("Permission revoked during query")
            }
            override fun getContactByNumber(phoneNumber: String): ContactEntry? = null
        }
        val failingLogs = object : CallLogRepository {
            override fun hasPermission(): Boolean = true
            override fun getRecentCalls(limit: Int): List<CallLogEntry> {
                throw IllegalStateException("ContentResolver failure")
            }
            override fun getLastOutgoingCall(): CallLogEntry? = null
        }

        val viewModel = track { CallViewModel(app, FakeCallManager(), failingContacts, failingLogs) }
        viewModel.refreshState()
        viewModel.refreshState()

        val deadline = System.currentTimeMillis() + 3000
        while (viewModel.uiState.value.isLoadingData && System.currentTimeMillis() < deadline) {
            Thread.sleep(15)
        }

        assertFalse(viewModel.uiState.value.isLoadingData)
        assertTrue(viewModel.uiState.value.contactsList.isEmpty())
        assertTrue(viewModel.uiState.value.recentCalls.isEmpty())
    }
}
