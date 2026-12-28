package no.entur.sqlrule

/**
 * One converted snapshot of a datalake context: [tables] maps each table name to its Parquet files,
 * one file or a table's `part-*.parquet` files. [SqlRuleEngine]
 * needs them on local disk, each by its own path rather than a glob; [uri] only says where the snapshot is from.
 */
data class DatalakeSnapshot(
    val uri: String,
    val tables: Map<String, List<String>>,
) {
    companion object {
        /** Every context has these; a snapshot without them is still being written, or broken. */
        val REQUIRED_TABLES = setOf("entities", "refs", "dangling_refs", "entity_attributes", "entity_values", "value_attributes", "files")
    }
}
