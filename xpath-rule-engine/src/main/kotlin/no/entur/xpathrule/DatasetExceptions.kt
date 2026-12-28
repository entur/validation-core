package no.entur.xpathrule

/** A dataset exceeds one of [XmlDatasetReader]'s limits. Permanent: reading it again gives the same result. */
class DatasetTooLargeException(
    message: String,
) : RuntimeException(message)

/**
 * A dataset is not a readable zip archive: malformed data, or an archive that ends mid-member. Permanent,
 * as a download that drops midway surfaces from the storage client as an exception of its own.
 */
class CorruptDatasetException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
