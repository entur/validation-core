package no.entur.sqlrule

import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager

/** Snapshots in the datalake's Parquet schema, one file per required table. */
object DatalakeFixture {
    private val SCHEMAS =
        mapOf(
            "entities" to "id INTEGER, parent_id INTEGER, codespace VARCHAR, entity_type VARCHAR, local_id VARCHAR, " +
                "full_id VARCHAR, parent_full_id VARCHAR, file_id INTEGER, file_line INTEGER, file_column INTEGER, " +
                "wrapper_path VARCHAR, element_order INTEGER, frame_type VARCHAR",
            "refs" to "from_id INTEGER, to_id INTEGER, ref_type VARCHAR, from_codespace VARCHAR, from_type VARCHAR, " +
                "to_codespace VARCHAR, to_type VARCHAR, element_order INTEGER, version VARCHAR, ref_string VARCHAR",
            "dangling_refs" to "from_id INTEGER, ref_type VARCHAR, target_full_id VARCHAR, from_type VARCHAR, " +
                "element_order INTEGER, version VARCHAR",
            "entity_attributes" to "entity_id INTEGER, attribute_name VARCHAR, attribute_value VARCHAR",
            "entity_values" to "entity_id INTEGER, element_name VARCHAR, element_path VARCHAR, text_value VARCHAR, " +
                "element_order INTEGER, namespace_uri VARCHAR",
            "value_attributes" to "entity_id INTEGER, element_order INTEGER, attribute_name VARCHAR, attribute_value VARCHAR",
            "files" to "id INTEGER, path VARCHAR, entity_count INTEGER, file_type VARCHAR",
        )

    /**
     * Writes the snapshot to [root]/[name] and returns it. [rows] maps a table to its rows, each a SQL values tuple such as `(1, 'a')`.
     */
    fun write(
        root: Path,
        name: String,
        rows: Map<String, List<String>> = emptyMap(),
    ): DatalakeSnapshot {
        val dir = root.resolve(name)
        Files.createDirectories(dir)
        DriverManager.getConnection("jdbc:duckdb:").use { connection ->
            connection.createStatement().use { statement ->
                for ((table, columns) in SCHEMAS) {
                    statement.execute("CREATE TABLE $table ($columns)")
                    rows[table]?.takeIf { it.isNotEmpty() }?.let { statement.execute("INSERT INTO $table VALUES ${it.joinToString(", ")}") }
                    statement.execute("COPY $table TO '${dir.resolve("$table.parquet")}' (FORMAT parquet)")
                }
            }
        }
        return DatalakeSnapshot(dir.toString(), SCHEMAS.keys.associateWith { listOf(dir.resolve("$it.parquet").toString()) })
    }

    fun entity(
        id: Int,
        codespace: String,
        type: String,
        localId: String,
        parentId: Int? = null,
        fileId: Int = 0,
        line: Int = 1,
        column: Int = 1,
    ) =
        "($id, ${parentId ?: "NULL"}, '$codespace', '$type', '$localId', '$codespace:$type:$localId', NULL, $fileId, $line, $column, NULL, $id, NULL)"
}
