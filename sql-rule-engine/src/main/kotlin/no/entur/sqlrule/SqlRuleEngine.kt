package no.entur.sqlrule

import no.entur.validation.proto.v1.Cardinality
import no.entur.validation.proto.v1.SqlRule
import org.slf4j.LoggerFactory
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Paths
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Statement
import java.util.Properties

/**
 * Runs kittum SQL rules in DuckDB over local [DatalakeSnapshot]s (see [withDatalake]). [memoryLimit]
 * and [threads] are DuckDB's settings of those names; blank and 0 keep its defaults.
 * [queryTimeoutSeconds] is how long one rule's query may run.
 */
class SqlRuleEngine(
    // DuckDB's memory is off-heap and defaults to 80% of the container's memory, on top of the heap.
    private val memoryLimit: String = "",
    private val threads: Int = 0,
    private val queryTimeoutSeconds: Int = DEFAULT_QUERY_TIMEOUT_SECONDS,
) {
    /** Keeps the two-argument constructor for Java callers. */
    constructor(memoryLimit: String, threads: Int) : this(memoryLimit, threads, DEFAULT_QUERY_TIMEOUT_SECONDS)

    init {
        // JDBC reads 0 as no limit, which would let one runaway rule hang the whole batch.
        require(queryTimeoutSeconds > 0) { "queryTimeoutSeconds must be positive, was $queryTimeoutSeconds" }
    }

    /**
     * The [contexts] the rules read, as the schemas their SQL names, found by DuckDB's parser
     * without running it. A rule whose SQL doesn't parse names none, and fails when it's run.
     */
    fun contextsOf(
        rules: List<SqlRule>,
        contexts: Set<String>,
    ): Set<String> = contextsOfEach(rules, contexts).flatten().toSet()

    /** [contextsOf] for each rule on its own, in the same order, parsed on one connection. */
    fun contextsOfEach(
        rules: List<SqlRule>,
        contexts: Set<String>,
    ): List<Set<String>> = openConnection().use { connection -> rules.map { connection.contextsOf(it, contexts) } }

    /**
     * Every schema [sql] reads a table from, as written, known context or not; none when it doesn't parse.
     * Unlike [contextsOf], it misses those of a PIVOT, `query_table` and `query`.
     */
    fun schemasIn(sql: String): Set<String> = openConnection().use { it.parse(sql).schemas() }

    /**
     * Runs [block] against [snapshots]: each context's tables are views in a schema named after it
     * (`rutedata.entities`), and [context]'s are also unqualified (`entities`). A null snapshot is a
     * context with none, and the rules reading it are [SqlRuleOutcome.NotRun]. [codespace] is
     * `getvariable('delivery_codespace')`, which a rule narrows itself to the delivery with.
     *
     * With [scopeToCodespace], [context]'s snapshot is mounted narrowed to [codespace], for a snapshot
     * that holds more codespaces than the delivery's.
     *
     * [overrides] replaces tables of [context]'s, qualified or not, with a SELECT over `base_<table>`,
     * the table as it was, for running a rule on changed data without writing any.
     *
     * The rules can read the snapshots' files and nothing else, on disk or over the network.
     *
     * @throws UnreadableDatalakeSnapshotException when a snapshot's Parquet files don't parse.
     * @throws IllegalArgumentException when [context] has no snapshot, [scopeToCodespace] is set without a
     *   [codespace], or an override names an unknown table.
     * @throws SQLException when DuckDB can't read a file, or rejects an override, which must be a single SELECT.
     */
    fun <T> withDatalake(
        context: String,
        snapshots: Map<String, DatalakeSnapshot?>,
        codespace: String?,
        scopeToCodespace: Boolean = false,
        overrides: Map<String, String> = emptyMap(),
        block: (Datalake) -> T,
    ): T {
        require(!scopeToCodespace || codespace != null) { "a snapshot can only be scoped to a codespace the delivery names" }
        val available = snapshots.filterValues { it != null }.mapValues { it.value!! }
        val own = requireNotNull(available[context]) { "no snapshot for the delivery's own context $context" }
        val unknown = overrides.keys - own.tables.keys
        require(unknown.isEmpty()) { "unknown table(s) $unknown; the tables are ${own.tables.keys.sorted()}" }
        return openConnection().use { connection ->
            val replacements = overrides.mapValues { (_, sql) -> connection.asSubquery(sql) }
            connection.createStatement().use { statement ->
                statement.execute("SET VARIABLE delivery_codespace = ${codespace?.let(::sqlString) ?: "NULL"}")
                // Rule SQL comes from kittum and runs in this process, next to its secrets. Locked down
                // before anything is mounted: creating an override's view already reads the files it names.
                val files = available.values.flatMap { it.files() }
                statement.execute("SET allowed_paths = ${files.joinToString(", ", "[", "]") { sqlString(it) }}")
                statement.execute("SET enable_external_access = false")
                statement.execute("SET lock_configuration = true")
                // The own context last: its overrides may read the others.
                for ((name, snapshot) in available.entries.sortedBy { it.key == context }) {
                    val isOwn = name == context
                    statement.mount(
                        name,
                        snapshot,
                        scopedTo = codespace.takeIf { scopeToCodespace && isOwn },
                        overrides = if (isOwn) replacements else emptyMap(),
                    )
                }
                for (table in own.tables.keys) {
                    statement.execute("CREATE VIEW ${identifier(table)} AS SELECT * FROM ${identifier(context)}.${identifier(table)}")
                }
            }
            block(Datalake(connection, context, snapshots))
        }
    }

    private fun Statement.mount(
        context: String,
        snapshot: DatalakeSnapshot,
        scopedTo: String?,
        overrides: Map<String, String>,
    ) {
        // Narrowed through the entities as they were: an override changes its own table only.
        val entities = if (ENTITIES in overrides) baseView(ENTITIES) else "${identifier(context)}.$ENTITIES"
        try {
            execute("CREATE SCHEMA ${identifier(context)}")
            // entities first: the other tables are narrowed through its view
            for ((table, files) in snapshot.tables.entries.sortedBy { it.key != ENTITIES }) {
                val view = if (table in overrides) baseView(table) else "${identifier(context)}.${identifier(table)}"
                val fileList = files.joinToString(", ", "[", "]") { sqlString(it) }
                val narrowing = scopedTo?.let { scopeFilter(entities, table, it) }.orEmpty()
                // Without hive_partitioning = false, a `codespace=` in the path overwrites the table's own column.
                execute("CREATE VIEW $view AS SELECT * FROM read_parquet($fileList, hive_partitioning = false)$narrowing")
            }
        } catch (e: SQLException) {
            if (e.isFileFault(snapshot.files())) throw e
            throw UnreadableDatalakeSnapshotException(context, e)
        }
        for ((table, sql) in overrides) {
            execute("CREATE VIEW ${identifier(context)}.${identifier(table)} AS $sql")
        }
    }

    private fun baseView(table: String): String = "main.${identifier("base_$table")}"

    /** The rows of [table] that belong to [codespace]'s entities; a table the datalake schema doesn't key to entities is left whole. */
    private fun scopeFilter(
        entities: String,
        table: String,
        codespace: String,
    ): String =
        when (table) {
            ENTITIES -> " WHERE codespace = ${sqlString(codespace)}"
            "refs", "dangling_refs" -> " WHERE from_id IN (SELECT id FROM $entities)"
            "entity_attributes", "entity_values", "value_attributes" -> " WHERE entity_id IN (SELECT id FROM $entities)"
            "files" -> " WHERE id IN (SELECT file_id FROM $entities)"
            else -> ""
        }

    /** One open DuckDB connection with the snapshots mounted; only valid inside [withDatalake]. */
    inner class Datalake internal constructor(
        private val connection: Connection,
        private val context: String,
        private val snapshots: Map<String, DatalakeSnapshot?>,
    ) {
        /**
         * Runs [rule] and returns its outcome. [onRow] gets the first column of every row the rule returns,
         * whatever its cardinality, for a caller that needs more than the outcome's examples.
         *
         * @throws SQLException when DuckDB can't read or write a file, which is not the rule's fault. Whatever
         *   [onRow] throws is thrown on too.
         */
        fun run(
            rule: SqlRule,
            onRow: (String?) -> Unit = {},
        ): SqlRuleOutcome {
            val contexts = connection.contextsOf(rule, snapshots.keys)
            val missing = contexts.filter { snapshots[it] == null }
            if (missing.isNotEmpty()) {
                return SqlRuleOutcome.NotRun(
                    "the datalake has no complete snapshot for ${missing.joinToString(", ")}",
                )
            }
            return connection.runRule(rule, contexts + context, snapshots.values.filterNotNull().flatMap { it.files() }, onRow)
        }

        /**
         * Runs [sql], a single SELECT, as [run] runs a rule's, and returns what [read] makes of its result:
         * at most [limit] rows when it is given.
         *
         * @throws SQLException when DuckDB rejects [sql], or it times out.
         */
        fun <T> query(
            sql: String,
            limit: Int? = null,
            read: (ResultSet) -> T,
        ): T = connection.select(sql, limit, read)
    }

    /**
     * With [Cardinality.NONE] every returned row is a violation, its first column an example entity
     * id and a `file_name` column saying where (see [locate]); with any other cardinality a row count that doesn't
     * match it is one violation. NONE is what a rule should use that selects only its violators: the
     * database then returns nothing for the entities that pass, and no count is compared.
     *
     * Run as a subquery, so anything but a single SELECT is a syntax error: the rules share the
     * connection, and one that could change a view would change what the rest read.
     */
    private fun Connection.runRule(
        rule: SqlRule,
        contexts: Set<String>,
        files: List<String>,
        onRow: (String?) -> Unit,
    ): SqlRuleOutcome {
        var callerFailure: Exception? = null
        return try {
            val expectedRows = expectedRows(rule.cardinality)
            val violating = ViolatingRows()
            var rows = 0
            select(rule.sqlExpression) { rs ->
                val fileColumn = rs.columnNamed(FILE_NAME)
                val lineColumn = rs.columnNamed(FILE_LINE)
                val columnColumn = rs.columnNamed(FILE_COLUMN)
                while (rs.next()) {
                    rows++
                    val id = rs.getString(1)
                    try {
                        onRow(id)
                    } catch (e: Exception) {
                        callerFailure = e
                        throw e
                    }
                    if (expectedRows != null) continue
                    val line = lineColumn?.let { rs.position(it) }
                    violating.add(
                        ViolatingRow(
                            id = id,
                            file = fileColumn?.let { rs.getString(it) },
                            line = line,
                            column = if (line == null) null else columnColumn?.let { rs.position(it) },
                        ),
                    )
                }
            }
            when {
                expectedRows == null -> SqlRuleOutcome.Ran(rows, violating.examples, locations = locate(violating.toLocate, contexts))
                rows in expectedRows -> SqlRuleOutcome.Ran(0, emptyList())
                else -> SqlRuleOutcome.Ran(1, emptyList(), "expected ${describe(rule.cardinality)} row, got $rows")
            }
        } catch (e: Exception) {
            if (e === callerFailure || e.isFileFault(files)) throw e
            if (e.isTimeout()) {
                SqlRuleOutcome.NotRun("exceeded the time limit of $queryTimeoutSeconds s", timedOut = true)
            } else {
                SqlRuleOutcome.NotRun(e.message)
            }
        }
    }

    private fun <T> Connection.select(
        sql: String,
        limit: Int? = null,
        read: (ResultSet) -> T,
    ): T {
        val query = asSubquery(sql) + limit?.let { " LIMIT $it" }.orEmpty()
        return createStatement().use { statement ->
            statement.queryTimeout = queryTimeoutSeconds
            statement.executeQuery(query).use(read)
        }
    }

    /**
     * [sql] as a subquery, so anything but a single SELECT is a syntax error.
     *
     * @throws SQLException when [sql] doesn't parse on its own: a bracket too many would close the subquery
     *   early, and let the statements after it run.
     */
    private fun Connection.asSubquery(sql: String): String {
        val select = SqlText(sql.trim()).statement
        parserError(select)?.let { throw SQLException("Parser Error: $it") }
        // On lines of its own, or a trailing `--` comment would swallow the closing bracket.
        return "SELECT * FROM (\n$select\n)"
    }

    /** Why [sql] doesn't parse, or null when it does, SELECT or not. */
    private fun Connection.parserError(sql: String): String? {
        val parsed = parse(sql)
        if (parsed.get("error_type")?.asString() != "parser") return null
        val position =
            parsed
                .get("position")
                ?.asString()
                ?.let { " (at character $it)" }
                .orEmpty()
        return parsed.get("error_message")?.asString().orEmpty() + position
    }

    private fun ResultSet.columnNamed(name: String): Int? =
        (1..metaData.columnCount).firstOrNull { metaData.getColumnLabel(it).equals(name, ignoreCase = true) }

    /** Read as text, so a rule returning something else under the name still runs. */
    private fun ResultSet.position(column: Int): Int? = getString(column)?.toIntOrNull()?.takeIf { it > 0 }

    private data class ViolatingRow(
        val id: String?,
        val file: String?,
        val line: Int?,
        val column: Int?,
    )

    /** What is kept of a rule's rows, bounded however many there are. */
    private class ViolatingRows {
        val examples = mutableListOf<String>()
        private val firstPerFile = linkedMapOf<String, ViolatingRow>()

        // Apart, so rows that may turn out to have no position can't use up the room of those that have one.
        private val othersPlaced = linkedSetOf<ViolatingRow>()
        private val othersUnplaced = linkedSetOf<ViolatingRow>()

        /** Every file's first row before any others, so a file with many violations can't crowd out the rest. */
        val toLocate: List<ViolatingRow> get() = (firstPerFile.values + othersPlaced + othersUnplaced).distinct()

        fun add(row: ViolatingRow) {
            if (examples.size < MAX_EXAMPLES) {
                val id = row.id ?: "?"
                examples += if (row.file == null) id else "$id (${row.file})"
            }
            when {
                row.file == null -> return

                row.file !in firstPerFile -> if (firstPerFile.size < MAX_LOCATIONS) firstPerFile[row.file] = row

                // Without the id, so violations at the same position count once.
                row.line != null -> if (othersPlaced.size < MAX_LOCATIONS) othersPlaced += row.copy(id = null)

                othersUnplaced.size < MAX_LOCATIONS -> othersUnplaced += row
            }
        }
    }

    /**
     * Where [rows] are: at the position the rule returned, else at that of the entity with the row's
     * id in its file. A row with neither only names its file, and only when no other row places it.
     */
    private fun Connection.locate(
        rows: List<ViolatingRow>,
        contexts: Set<String>,
    ): List<SqlRuleLocation> {
        val positions = entityPositions(rows.filter { it.line == null }, contexts)
        val byFile =
            rows
                .map { row ->
                    val file = row.file!!
                    val returned = row.line?.let { SqlRuleLocation(file, it, row.column) }
                    returned ?: positions[row.id to file] ?: SqlRuleLocation(file)
                }.distinct()
                .groupBy { it.fileName }
                .values
                .map { inFile -> inFile.filter { it.line != null }.ifEmpty { inFile } }
        return (byFile.map { it.first() } + byFile.flatMap { it.drop(1) }).take(MAX_LOCATIONS)
    }

    /**
     * The positions of the entities [rows] name, by id and file, in the [contexts] the rule can have
     * them from. One found more than once is left out: which of them the rule meant isn't known.
     */
    private fun Connection.entityPositions(
        rows: List<ViolatingRow>,
        contexts: Set<String>,
    ): Map<Pair<String?, String>, SqlRuleLocation> {
        val named = rows.filter { it.id != null }
        if (named.isEmpty()) return emptyMap()
        val placeholders = named.joinToString { "?" }
        val found =
            contexts.joinToString(" UNION ALL ") { context ->
                "SELECT e.full_id, f.path, e.file_line, e.file_column " +
                    "FROM ${identifier(context)}.$ENTITIES e JOIN ${identifier(context)}.files f ON f.id = e.file_id " +
                    "WHERE e.full_id IN ($placeholders) AND f.path IN ($placeholders)"
            }
        val sql = "SELECT full_id, path, min(file_line), min(file_column) FROM ($found) GROUP BY full_id, path HAVING count(*) = 1"
        return try {
            prepareStatement(sql).use { statement ->
                statement.queryTimeout = queryTimeoutSeconds
                contexts
                    .flatMap { named.map { row -> row.id } + named.map { row -> row.file } }
                    .forEachIndexed { i, value -> statement.setString(i + 1, value) }
                statement.executeQuery().use { rs ->
                    buildMap {
                        while (rs.next()) {
                            val file = rs.getString(2)
                            val line = rs.position(3) ?: continue
                            put(rs.getString(1) to file, SqlRuleLocation(file, line, rs.position(4)))
                        }
                    }
                }
            }
        } catch (e: SQLException) {
            // Even an I/O error, unlike the rule's own: the rule ran, so its verdict stands without the positions.
            logger.warn("Could not look up where a rule's violations are; reporting only their files", e)
            emptyMap()
        }
    }

    /**
     * A file DuckDB could not read or write, such as a full spill directory: the pod's fault, so it
     * is thrown for a retry rather than reported as the rule's or the snapshot's. Out of memory is
     * not, since the same rule exceeds the same limit on every redelivery.
     *
     * One of [files], the snapshots', being gone counts too: DuckDB calls that a permission error, as
     * it does a rule reading a file it may not.
     */
    private fun Exception.isFileFault(files: List<String>): Boolean =
        this is SQLException && (message.orEmpty().startsWith("IO Error") || files.any { Files.notExists(Paths.get(it)) })

    /** DuckDB enforces the query timeout by interrupting the query, and reports only that. */
    private fun Exception.isTimeout(): Boolean = this is SQLException && message.orEmpty().startsWith("INTERRUPT Error")

    private fun DatalakeSnapshot.files(): List<String> = tables.values.flatten()

    internal fun openConnection(): Connection {
        val properties =
            Properties().apply {
                if (memoryLimit.isNotBlank()) setProperty("memory_limit", memoryLimit)
                if (threads > 0) setProperty("threads", threads.toString())
                // The default spill dir ./.tmp isn't writable in the image.
                setProperty("temp_directory", Paths.get(System.getProperty("java.io.tmpdir"), "duckdb").toString())
            }
        return DriverManager.getConnection("jdbc:duckdb:", properties)
    }

    /**
     * The [contexts] [rule] reads. DuckDB can't show the tables of a PIVOT, nor those `query_table` or
     * `query` name in a string, so for a rule with those, any context it qualifies a name with counts.
     */
    private fun Connection.contextsOf(
        rule: SqlRule,
        contexts: Set<String>,
    ): Set<String> {
        val parsed = parse(rule.sqlExpression)
        // DuckDB identifiers are case-insensitive, so `RUTEDATA.entities` reads `rutedata` too.
        val schemas = parsed.schemas().map { it.lowercase() }.toSet()
        val read = contexts.filter { it.lowercase() in schemas }.toSet()
        val hidesTables =
            parsed.get("error_type")?.asString() == "not implemented" ||
                parsed.findValues("function_name").any { it.asString().lowercase() in TABLES_FROM_STRINGS }
        if (!hidesTables) return read
        val code = SqlText(rule.sqlExpression).withoutComments
        return read + contexts.filter { Regex("""(?<![\w$])${Regex.escape(it)}"?\s*\.""", RegexOption.IGNORE_CASE).containsMatchIn(code) }
    }

    /** Unqualified table names, CTEs among them, have no schema and so name no context. */
    private fun JsonNode.schemas(): Set<String> =
        this
            .findParents("schema_name")
            .filter { it.get("type")?.asString() == "BASE_TABLE" }
            .mapNotNull { it.get("schema_name")?.asString()?.takeIf(String::isNotEmpty) }
            .toSet()

    private fun Connection.parse(sql: String): JsonNode =
        prepareStatement("SELECT json_serialize_sql(?)").use { statement ->
            statement.setString(1, sql)
            statement.executeQuery().use { rs ->
                rs.next()
                JSON.readTree(rs.getString(1))
            }
        }

    /** Null for [Cardinality.NONE], where each row is its own violation. */
    private fun expectedRows(cardinality: Cardinality): IntRange? =
        when (cardinality) {
            Cardinality.NONE -> null
            Cardinality.EXACTLY_ONE -> 1..1
            Cardinality.AT_LEAST_ONE -> 1..Int.MAX_VALUE
            Cardinality.EXACTLY_TWO -> 2..2
            Cardinality.CARDINALITY_UNSPECIFIED, Cardinality.UNRECOGNIZED -> throw IllegalArgumentException("the rule has no cardinality")
        }

    private fun describe(cardinality: Cardinality): String =
        when (cardinality) {
            Cardinality.EXACTLY_ONE -> "exactly one"
            Cardinality.AT_LEAST_ONE -> "at least one"
            Cardinality.EXACTLY_TWO -> "exactly two"
            else -> cardinality.name
        }

    private fun sqlString(value: String): String = "'" + value.replace("'", "''") + "'"

    private fun identifier(value: String): String = "\"" + value.replace("\"", "\"\"") + "\""

    companion object {
        /** Bounds the examples of one outcome. */
        const val MAX_EXAMPLES = 10

        /** Bounds the locations of one finding, for a rule with thousands of violations. */
        const val MAX_LOCATIONS = 100

        const val DEFAULT_QUERY_TIMEOUT_SECONDS = 30

        /** Table functions that take the tables, or SQL, to read as a string. */
        private val TABLES_FROM_STRINGS = setOf("query_table", "query")

        private const val ENTITIES = "entities"
        private const val FILE_NAME = "file_name"
        private const val FILE_LINE = "file_line"
        private const val FILE_COLUMN = "file_column"

        private val logger = LoggerFactory.getLogger(SqlRuleEngine::class.java)

        private val JSON: JsonMapper = JsonMapper.shared()
    }
}
