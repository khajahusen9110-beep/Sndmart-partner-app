package com.example.util

import com.example.data.model.DeliveryPartner
import com.example.data.model.RegistrationForm
import com.example.data.model.RegistrationInfo
import com.example.data.model.current
import com.example.ui.screens.auth.cleanMobile
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class RegistrationTest {
    private val full = RegistrationForm("Ravi K", "c1", "bike", "KA 36 AB 1234", "u/aadhar-1.jpg", "u/license-1.jpg")

    @Test fun eachStepSaysWhatIsMissing() {
        assertEquals("Enter your full name.", RegistrationForm().problem(1))
        assertEquals("Choose your city.", full.copy(cityId = null).problem(1))
        assertEquals("Choose your vehicle.", full.copy(vehicleType = null).problem(2))
        assertTrue(full.copy(vehicleNumber = "KA").problem(2)!!.startsWith("Enter the vehicle number"))
        assertEquals("Add a photo of your driving licence.", full.copy(licencePath = null).problem(3))
        (1..3).forEach { assertNull(full.problem(it)) }
        val cycle = full.copy(vehicleType = "cycle", vehicleNumber = "", licencePath = null)
        (1..3).forEach { assertNull(cycle.problem(it)) }
    }

    @Test fun whatIsSentComesBackTheSame() {
        assertEquals(full, RegistrationForm.from(JSONObject(full.toMap())))
        assertEquals(setOf("name", "city_id", "vehicle_type", "aadhaar_path"), full.copy(vehicleType = "cycle").toMap().keys)
        assertTrue(RegistrationForm().toMap().isEmpty())
    }

    @Test fun aSavedApplicationOpensAtItsStep() {
        val i = RegistrationInfo.from("""{"status":"draft","reason":null,"step":3,"data":{"name":"Ravi","vehicle_type":"ev","licence_path":"u/l.jpg"},"phone":"+919876543210"}""")
        assertEquals("draft", i.status); assertEquals(3, i.step); assertEquals("Ravi", i.form.name); assertEquals("u/l.jpg", i.form.licencePath); assertNull(i.form.aadhaarPath); assertNull(i.otherLogin)
        assertEquals("Photo is not clear", RegistrationInfo.from("""{"status":"rejected","reason":"Photo is not clear","step":9,"data":null}""").reason)
    }

    @Test fun theApprovedRowCounts() {
        val old = DeliveryPartner(id = "old", approvalStatus = "rejected", createdAt = "2026-10-02")
        val ok = DeliveryPartner(id = "ok", approvalStatus = "approved", createdAt = "2026-10-01")
        assertEquals("ok", listOf(old, ok, ok.copy(id = "off", isActive = false, createdAt = "2026-11-01")).current()?.id)
        assertEquals("new", listOf(old, old.copy(id = "new", createdAt = "2026-11-02")).current()?.id)
        assertNull(emptyList<DeliveryPartner>().current())
    }

    @Test fun numbersAndMessages() {
        listOf("9876543210", "+91 98765 43210", "098765 43210").forEach { assertEquals("9876543210", cleanMobile(it)) }
        assertTrue(LoginMessages.codeRefused(403, "x").startsWith("That code is wrong"))
        assertTrue(LoginMessages.codeNotSent(429, """{"msg":"over_sms_send_rate_limit rate limit"}""").startsWith("Too many codes"))
    }
}
