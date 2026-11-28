package gg.grounds.dialogue.core.runtime

/** Result of a locale correction operation, rather than a promise of a frozen snapshot. */
public enum class RefreshResult {
    /** The owned explicit corrected publication was acknowledged while the session was active. */
    UPDATED,
    /** The revision was outdated, superseded or displaced, or its obsolete publication failed. */
    STALE,
    /** The session stopped before the correction could be acknowledged. */
    ENDED,
}
