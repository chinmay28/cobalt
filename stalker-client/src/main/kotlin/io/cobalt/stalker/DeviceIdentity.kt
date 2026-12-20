package io.cobalt.stalker

/**
 * Who the app claims to be: the set-top box the provider registered. Sent on
 * every request (see [MagRequest]).
 */
public data class DeviceIdentity(
    val mac: MacAddress,
    val model: String = DEFAULT_MODEL,
    val serial: String? = null,
    val deviceId: String? = null,
    val deviceId2: String? = null,
    val signature: String? = null,
    /** IANA time zone, e.g. "America/Los_Angeles". */
    val timezone: String,
    val language: String = "en",
) {
    init {
        require(model.isNotBlank()) { "model must not be blank" }
        require(timezone.isNotBlank()) { "timezone must not be blank" }
        require(language.isNotBlank()) { "language must not be blank" }
    }

    public companion object {
        public const val DEFAULT_MODEL: String = "MAG250"
    }
}

/**
 * A portal to log in to.
 *
 * @property url what the user typed; see [PortalUrl.normalize].
 * @property resolvedEndpoint the API endpoint found on an earlier login, if
 *   any. With it, discovery is skipped.
 */
public data class PortalConfig(
    val url: String,
    val identity: DeviceIdentity,
    val resolvedEndpoint: String? = null,
)
