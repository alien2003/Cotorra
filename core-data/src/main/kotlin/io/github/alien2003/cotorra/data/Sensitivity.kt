package io.github.alien2003.cotorra.data

import kotlinx.serialization.Serializable

/** Movement sensitivity of the light-sleep detector (ADR 0005 section 2.2, ADR 0006 section 5). */
@Serializable
public enum class Sensitivity {
    /** Needs more movement before sleep counts as light. */
    LOW,

    /** Default. */
    NORMAL,

    /** Reacts to less movement. */
    HIGH,
}
