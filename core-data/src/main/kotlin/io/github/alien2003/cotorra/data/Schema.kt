package io.github.alien2003.cotorra.data

import kotlinx.serialization.json.Json

/** Serialization settings shared by the watch, the phone and the CLI (ADR 0002). */
public object Schema {
    /** Version of every persisted or transferred document. Bumped on any incompatible format change. */
    public const val VERSION: Int = 1

    /**
     * JSON settings for every Cotorra document: unknown keys are ignored (a newer writer may add fields), defaults
     * are written so that a document is complete without the code that wrote it.
     */
    public val json: Json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
}
