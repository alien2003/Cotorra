package io.github.alien2003.cotorra.data

import kotlinx.serialization.Serializable

/** The device that made the last change of a record; tie-breaker of the sync rule (ADR 0005, section 2.5). */
@Serializable
public enum class DeviceRole {
    /** The watch app (the product); wins ties. */
    WATCH,

    /** The optional phone companion. */
    PHONE,
}
