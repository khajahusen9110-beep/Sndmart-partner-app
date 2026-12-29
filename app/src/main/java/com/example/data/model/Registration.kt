package com.example.data.model

import org.json.JSONObject

/** The answers of a new delivery partner. Saved on the server after every change, so the form goes on where it stopped. */
data class RegistrationForm(
    val name: String = "",
    val cityId: String? = null,
    val vehicleType: String? = null,
    val vehicleNumber: String = "",
    val aadhaarPath: String? = null,
    val licencePath: String? = null
) {
    /** A bicycle needs no number plate and no driving licence. */
    val isCycle get() = vehicleType == "cycle"

    fun toMap(): Map<String, Any> = listOf(
        "name" to name, "city_id" to cityId, "vehicle_type" to vehicleType, "vehicle_number" to vehicleNumber.takeUnless { isCycle },
        "aadhaar_path" to aadhaarPath, "licence_path" to licencePath.takeUnless { isCycle }
    ).mapNotNull { (k, v) -> v?.takeIf { it.isNotBlank() }?.let { k to it } }.toMap()

    /** The first thing that is not right on this step, in plain words; null = go on. */
    fun problem(step: Int): String? = when (step) {
        1 -> when {
            name.trim().length < 2 -> "Enter your full name."
            cityId == null -> "Choose your city."
            else -> null
        }
        2 -> when {
            vehicleType == null -> "Choose your vehicle."
            !isCycle && vehicleNumber.filter(Char::isLetterOrDigit).length !in 5..13 -> "Enter the vehicle number, for example KA36AB1234."
            else -> null
        }
        else -> when {
            aadhaarPath == null -> "Add a photo of your Aadhaar card."
            !isCycle && licencePath == null -> "Add a photo of your driving licence."
            else -> null
        }
    }

    companion object {
        const val STEPS = 3
        val VEHICLES = listOf("bike" to "Motorcycle", "scooter" to "Scooter", "ev" to "Electric", "cycle" to "Bicycle")

        fun from(o: JSONObject?): RegistrationForm {
            fun text(k: String) = if (o == null || o.isNull(k)) null else o.optString(k).takeIf { it.isNotBlank() }
            return RegistrationForm(text("name").orEmpty(), text("city_id"), text("vehicle_type"), text("vehicle_number").orEmpty(), text("aadhaar_path"), text("licence_path"))
        }
    }
}

/** Where the application of this number stands: none, draft, pending, rejected or approved. */
data class RegistrationInfo(
    val status: String,
    val reason: String? = null,
    val step: Int = 1,
    val form: RegistrationForm = RegistrationForm(),
    val phone: String? = null,
    /** Last 4 digits of the number the partner really logs in with, when this number is only their contact number. */
    val otherLogin: String? = null
) {
    companion object {
        fun from(raw: String): RegistrationInfo {
            val o = JSONObject(raw)
            fun text(k: String) = if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotBlank() }
            return RegistrationInfo(
                text("status") ?: "none", text("reason"), o.optInt("step", 1).coerceIn(1, RegistrationForm.STEPS),
                RegistrationForm.from(o.optJSONObject("data")), text("phone"), text("other_login")
            )
        }
    }
}

/** Everything around the registration form; the answers themselves are in MainViewModel.registrationForm. */
data class RegistrationUi(
    val loading: Boolean = true,
    /** The form could not be opened (no internet): shown with "Try again". */
    val loadError: String? = null,
    val status: String = "draft",
    val reason: String? = null,
    val phone: String? = null,
    val otherLogin: String? = null,
    /** The partner came back to a form that already had answers. */
    val resumed: Boolean = false,
    /** "", saving, saved, failed */
    val save: String = "",
    val uploadingAadhaar: Boolean = false,
    val uploadingLicence: Boolean = false,
    val aadhaarError: String? = null,
    val licenceError: String? = null,
    val submitting: Boolean = false,
    val error: String? = null
)

/** One account can have several rows from older app versions: the approved one counts, then the newest (the server picks the same). */
fun List<DeliveryPartner>.current(): DeliveryPartner? =
    sortedWith(compareByDescending<DeliveryPartner> { it.approvalStatus.equals("approved", true) }.thenByDescending { it.isActive }.thenByDescending { it.createdAt.orEmpty() }).firstOrNull()
