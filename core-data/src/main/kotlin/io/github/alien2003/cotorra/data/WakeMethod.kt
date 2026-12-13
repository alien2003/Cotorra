package io.github.alien2003.cotorra.data

import kotlinx.serialization.Serializable

/** How an alarm wakes the user inside its window (ADR 0005, section 2.1; owner's product fact). */
@Serializable
public enum class WakeMethod {
    /** Rings at the deadline; no sensors. */
    EXACT,

    /** Rings as soon as sleep is light inside the window, at the latest at the deadline. */
    LIGHT_SLEEP,

    /** Soft vibrations once a minute in the last minutes of the window, then the normal ring at the deadline. */
    GENTLE,

    /** Waits for light sleep, else gentle vibrations, then the normal ring at the deadline. */
    BOTH,
}
