package io.cobalt.profiles

import io.cobalt.stalker.DeviceIdentity
import io.cobalt.stalker.MacAddress
import io.cobalt.stalker.PortalUrl

/** The fields of the profile editor. */
public enum class Field { NAME, PORTAL_URL, MAC, MODEL, SERIAL, DEVICE_ID, DEVICE_ID2, SIGNATURE }

/** Why a field was refused, for the editor to word. */
public enum class FieldError { REQUIRED, INVALID_URL, INVALID_MAC, TOO_LONG }

/**
 * What the profile editor holds while the user types: plain strings, checked
 * by [validate] before anything is saved.
 */
public data class ProfileDraft(
    val name: String = "",
    val portalUrl: String = "",
    /** Starts as the MAG prefix, never as a whole MAC: the provider registers it. */
    val mac: String = MacAddress.MAG_PREFIX + ":",
    val model: String = DeviceIdentity.DEFAULT_MODEL,
    val serial: String = "",
    val deviceId: String = "",
    val deviceId2: String = "",
    val signature: String = "",
) {
    public sealed interface Result {
        public data class Valid(val draft: ProfileDraft) : Result
        public data class Invalid(val errors: Map<Field, FieldError>) : Result
    }

    /** Every field's problem at once, so the editor can mark them all. */
    public fun errors(): Map<Field, FieldError> = buildMap {
        if (name.isBlank()) put(Field.NAME, FieldError.REQUIRED)
        when {
            portalUrl.isBlank() -> put(Field.PORTAL_URL, FieldError.REQUIRED)
            PortalUrl.normalize(portalUrl) == null -> put(Field.PORTAL_URL, FieldError.INVALID_URL)
        }
        if (!MacAddress.isValid(mac)) put(Field.MAC, FieldError.INVALID_MAC)
        if (model.isBlank()) put(Field.MODEL, FieldError.REQUIRED)
        mapOf(
            Field.NAME to name, Field.PORTAL_URL to portalUrl, Field.MODEL to model, Field.SERIAL to serial,
            Field.DEVICE_ID to deviceId, Field.DEVICE_ID2 to deviceId2, Field.SIGNATURE to signature,
        ).forEach { (field, value) -> if (value.length > MAX_LENGTH && field !in this) put(field, FieldError.TOO_LONG) }
    }

    public fun validate(): Result = errors().let { if (it.isEmpty()) Result.Valid(this) else Result.Invalid(it) }

    /**
     * The profile this draft describes, tidied: trimmed, the MAC in its
     * canonical form, empty optional fields as null. A changed portal URL or
     * MAC forgets the endpoint found for the old one.
     *
     * @throws IllegalArgumentException if the draft is not valid.
     */
    public fun toProfile(id: String, previous: Profile? = null): Profile {
        require(errors().isEmpty()) { "draft is not valid: ${errors()}" }
        val url = portalUrl.trim()
        val canonicalMac = MacAddress.parse(mac)!!.value
        val sameTarget = previous != null && previous.portalUrl == url && previous.mac == canonicalMac
        return Profile(
            id = id,
            name = name.trim(),
            portalUrl = url,
            resolvedEndpoint = if (sameTarget) previous?.resolvedEndpoint else null,
            mac = canonicalMac,
            model = model.trim(),
            serial = serial.trim().ifEmpty { null },
            deviceId = deviceId.trim().ifEmpty { null },
            deviceId2 = deviceId2.trim().ifEmpty { null },
            signature = signature.trim().ifEmpty { null },
            lastChannelId = if (sameTarget) previous?.lastChannelId else null,
        )
    }

    public companion object {
        public const val MAX_LENGTH: Int = 512
    }
}
