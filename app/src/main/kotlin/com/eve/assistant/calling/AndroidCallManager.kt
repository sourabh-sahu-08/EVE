package com.eve.assistant.calling

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.telecom.TelecomManager
import android.telephony.PhoneNumberUtils
import androidx.core.content.ContextCompat
import com.eve.assistant.calling.model.ActiveCallState
import com.eve.assistant.calling.service.CallStateHolder
import kotlinx.coroutines.flow.StateFlow

class AndroidCallManager(
    private val context: Context,
    private val stateHolder: CallStateHolder = CallStateHolder
) : CallManager {

    private val prefs = context.getSharedPreferences("eve_calling_prefs", Context.MODE_PRIVATE)

    companion object {
        private const val PREF_LAST_OUTGOING_NUMBER = "last_outgoing_number"
        private val COMMON_EMERGENCY_NUMBERS = setOf("112", "911", "100", "101", "102", "108", "999", "000")
    }

    override val activeCallState: StateFlow<ActiveCallState> = stateHolder.callState

    override fun isDefaultDialer(): Boolean {
        val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
        return telecomManager?.defaultDialerPackage == context.packageName
    }

    override fun hasCallPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED
    }

    override fun isEmergencyNumber(number: String): Boolean {
        val clean = number.replace(Regex("""[^\d+]"""), "")
        if (clean.isBlank()) return false

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                PhoneNumberUtils.isEmergencyNumber(clean)
            } catch (e: Exception) {
                clean in COMMON_EMERGENCY_NUMBERS
            }
        } else {
            clean in COMMON_EMERGENCY_NUMBERS
        }
    }

    override fun placeCall(phoneNumber: String, contactName: String?): PlaceCallResult {
        val cleanNumber = phoneNumber.replace(Regex("""[^\d+]"""), "")
        if (cleanNumber.isBlank()) {
            return PlaceCallResult.Error("Invalid phone number provided.")
        }

        // Safety guarantee: Never intercept, block, or simulate emergency calls. Hand off to system platform.
        if (isEmergencyNumber(cleanNumber)) {
            val emergencyIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$cleanNumber")).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(emergencyIntent)
            return PlaceCallResult.EmergencyRedirect(cleanNumber)
        }

        if (!hasCallPermission()) {
            return PlaceCallResult.PermissionRequired(Manifest.permission.CALL_PHONE)
        }

        // Save last dialed number for fast redial capability
        prefs.edit().putString(PREF_LAST_OUTGOING_NUMBER, cleanNumber).apply()

        val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager

        return try {
            if (isDefaultDialer() && telecomManager != null) {
                val uri = Uri.fromParts("tel", cleanNumber, null)
                telecomManager.placeCall(uri, null)
                PlaceCallResult.Success(cleanNumber, contactName, confirmedByTelecom = false)
            } else {
                val callIntent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$cleanNumber")).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(callIntent)
                PlaceCallResult.Success(cleanNumber, contactName, confirmedByTelecom = false)
            }
        } catch (e: SecurityException) {
            PlaceCallResult.PermissionRequired(Manifest.permission.CALL_PHONE)
        } catch (e: Exception) {
            PlaceCallResult.Error(e.message ?: "Failed to place call.")
        }
    }

    override fun openDialer(phoneNumber: String?) {
        val clean = phoneNumber?.replace(Regex("""[^\d+]"""), "")
        val uri = if (!clean.isNullOrBlank()) Uri.parse("tel:$clean") else null
        val intent = Intent(Intent.ACTION_DIAL, uri).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        context.startActivity(intent)
    }

    override fun answerCall(): Boolean = stateHolder.answer()

    override fun rejectCall(): Boolean = stateHolder.reject()

    override fun hangUp(): Boolean = stateHolder.hangUp()

    override fun setMuted(muted: Boolean): Boolean = stateHolder.setMuted(muted)

    override fun setSpeakerOn(speakerOn: Boolean): Boolean = stateHolder.setSpeakerOn(speakerOn)

    override fun getLastOutgoingNumber(): String? {
        return prefs.getString(PREF_LAST_OUTGOING_NUMBER, null)
    }
}
