package io.cobalt.profiles

import io.cobalt.stalker.DeviceIdentity
import io.cobalt.stalker.MacAddress
import io.cobalt.stalker.PortalConfig
import kotlinx.serialization.Serializable

/**
 * One portal the user has set up. Kept on the device only.
 *
 * The identity fields are stored as typed, and were validated by
 * [ProfileDraft.validate] on the way in.
 */
@Serializable
public data class Profile(
    val id: String,
    val name: String,
    val portalUrl: String,
    /** Filled after the first successful login, so later ones skip discovery. */
    val resolvedEndpoint: String? = null,
    val mac: String,
    val model: String = DeviceIdentity.DEFAULT_MODEL,
    val serial: String? = null,
    val deviceId: String? = null,
    val deviceId2: String? = null,
    val signature: String? = null,
    val lastChannelId: String? = null,
) {
    /** The box this profile claims to be, in the device's [timezone]. */
    public fun identity(timezone: String, language: String = "en"): DeviceIdentity = DeviceIdentity(
        mac = requireNotNull(MacAddress.parse(mac)) { "profile $id holds an invalid MAC" },
        model = model,
        serial = serial,
        deviceId = deviceId,
        deviceId2 = deviceId2,
        signature = signature,
        timezone = timezone,
        language = language,
    )

    public fun portalConfig(timezone: String): PortalConfig =
        PortalConfig(url = portalUrl, identity = identity(timezone), resolvedEndpoint = resolvedEndpoint)

    /** This profile as the editor shows it. */
    public fun toDraft(): ProfileDraft = ProfileDraft(
        name = name,
        portalUrl = portalUrl,
        mac = mac,
        model = model,
        serial = serial.orEmpty(),
        deviceId = deviceId.orEmpty(),
        deviceId2 = deviceId2.orEmpty(),
        signature = signature.orEmpty(),
    )
}
