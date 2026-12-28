package no.entur.sqlrule

/** [context]'s datalake snapshot is there, but could not be read as Parquet. */
class UnreadableDatalakeSnapshotException(
    val context: String,
    cause: Throwable,
) : RuntimeException("The datalake's ${context.replace(CONTROL_CHARACTERS, "_")} snapshot could not be read", cause)

/** Replaced so a context named by a delivery can't forge a log line. */
private val CONTROL_CHARACTERS = Regex("[\\p{Cc}\\u2028\\u2029]")
