package no.entur.sqlrule

import no.entur.sqlrule.DatalakeFixture.entity
import no.entur.validation.proto.v1.Cardinality
import no.entur.validation.proto.v1.SqlRule
import no.entur.validation.proto.v1.sqlRule
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.sql.Connection
import java.sql.SQLException

class SqlRuleEngineTest {
    private val engine = SqlRuleEngine()
    private lateinit var snapshot: DatalakeSnapshot

    @BeforeEach
    fun snapshot(
        @TempDir tmp: Path,
    ) {
        snapshot =
            DatalakeFixture.write(
                tmp,
                "import_ts=1",
                mapOf("entities" to listOf(entity(1, "RUT", "Line", "1"), entity(2, "ATB", "Line", "2"), entity(3, "ATB", "Line", "3"))),
            )
    }

    private fun run(
        sql: String,
        cardinality: Cardinality = Cardinality.NONE,
        codespace: String? = "ATB",
    ): SqlRuleOutcome = engine.withDatalake("rutedata", mapOf("rutedata" to snapshot), codespace) { it.run(rule(sql, cardinality)) }

    @Test
    fun `with NONE every row is a violation, its first column an example`() {
        assertEquals(
            SqlRuleOutcome.Ran(3, listOf("ATB:Line:2", "ATB:Line:3", "RUT:Line:1")),
            run("SELECT full_id FROM entities ORDER BY full_id"),
        )
    }

    @Test
    fun `any other cardinality is one violation when the row count doesn't match it`() {
        val violations =
            listOf(
                Cardinality.EXACTLY_ONE to 1,
                Cardinality.EXACTLY_ONE to 0,
                Cardinality.EXACTLY_ONE to 2,
                Cardinality.AT_LEAST_ONE to 5,
                Cardinality.AT_LEAST_ONE to 0,
                Cardinality.EXACTLY_TWO to 2,
                Cardinality.EXACTLY_TWO to 3,
            ).map { (cardinality, rows) -> (run("SELECT i FROM range($rows) t(i)", cardinality) as SqlRuleOutcome.Ran).violations }

        assertEquals(listOf(0, 1, 1, 0, 1, 0, 1), violations)
        assertEquals(
            "expected exactly one row, got 2",
            (run("SELECT i FROM range(2) t(i)", Cardinality.EXACTLY_ONE) as SqlRuleOutcome.Ran).note,
        )
    }

    @Test
    fun `a file_name column says where, per example and as the distinct files`() {
        val outcome =
            run(
                "SELECT * FROM (VALUES ('A:1', 'a.xml'), ('A:2', 'a.xml'), ('A:3', 'b.xml'), ('A:4', NULL)) t(id, file_name)",
            )

        assertEquals(
            SqlRuleOutcome.Ran(
                4,
                listOf("A:1 (a.xml)", "A:2 (a.xml)", "A:3 (b.xml)", "A:4"),
                locations = listOf(SqlRuleLocation("a.xml"), SqlRuleLocation("b.xml")),
            ),
            outcome,
        )
    }

    @Test
    fun `files come from every violating row, not only the examples, up to MAX_LOCATIONS`() {
        val outcome =
            run(
                "SELECT 'id-' || i AS id, 'f' || i || '.xml' AS file_name FROM range(${SqlRuleEngine.MAX_LOCATIONS + 20}) t(i)",
            ) as SqlRuleOutcome.Ran

        assertEquals(SqlRuleEngine.MAX_EXAMPLES, outcome.examples.size)
        assertEquals(SqlRuleEngine.MAX_LOCATIONS, outcome.locations.size)
        assertEquals("f${SqlRuleEngine.MAX_LOCATIONS - 1}.xml", outcome.locations.last().fileName)

        val tail = run("SELECT 'id-' || i AS id, 'f' || (i // 12) || '.xml' AS file_name FROM range(25) t(i)") as SqlRuleOutcome.Ran
        assertEquals(listOf("f0.xml", "f1.xml", "f2.xml"), tail.locations.map { it.fileName })
    }

    @Test
    fun `a violation is located at its entity, by id and file, unless the id is in the file more than once`(
        @TempDir tmp: Path,
    ) {
        val outcome =
            runLocated(
                tmp,
                """
            SELECT * FROM (VALUES
                ('ATB:Line:1', 'a.xml'), ('ATB:Line:1', 'b.xml'), ('ATB:Line:2', 'c.xml'), ('ATB:Line:9', 'd.xml'), (NULL, 'e.xml')
            ) t(id, file_name)
            """,
            )

        assertEquals(
            listOf(
                SqlRuleLocation("a.xml", 10, 5),
                SqlRuleLocation("b.xml", 20, 7),
                SqlRuleLocation("c.xml"),
                SqlRuleLocation("d.xml"),
                SqlRuleLocation("e.xml"),
            ),
            outcome.locations,
        )
    }

    @Test
    fun `the position a rule returns wins over its entity's, and one that isn't a position is ignored`(
        @TempDir tmp: Path,
    ) {
        val outcome =
            runLocated(
                tmp,
                """
            SELECT * FROM (VALUES
                ('ATB:Line:1', 'a.xml', '99', '3'), ('ATB:Line:1', 'b.xml', NULL, '3'), ('ATB:Line:2', 'c.xml', '31', NULL), ('x', 'd.xml', 'n/a', '1')
            ) t(id, file_name, file_line, file_column)
            """,
            )

        assertEquals(
            listOf(
                SqlRuleLocation("a.xml", 99, 3),
                SqlRuleLocation("b.xml", 20, 7),
                SqlRuleLocation("c.xml", 31),
                SqlRuleLocation("d.xml"),
            ),
            outcome.locations,
        )
    }

    @Test
    fun `a file with many violations does not crowd out the others, and is not repeated without a line`() {
        val crowded =
            run(
                """
            SELECT 'id-' || i AS id, CASE WHEN i < 500 THEN 'big.xml' ELSE 'f' || i || '.xml' END AS file_name, i + 1 AS file_line
            FROM range(510) t(i) ORDER BY i
            """,
            ) as SqlRuleOutcome.Ran
        val partlyPlaced =
            run(
                "SELECT * FROM (VALUES ('x', 'a.xml', NULL), ('y', 'a.xml', 7), ('z', 'a.xml', NULL)) t(id, file_name, file_line)",
            ) as SqlRuleOutcome.Ran

        assertEquals(510, crowded.violations)
        assertEquals(SqlRuleEngine.MAX_LOCATIONS, crowded.locations.size)
        assertEquals(listOf("big.xml") + (500..509).map { "f$it.xml" }, crowded.locations.take(11).map { it.fileName })
        assertEquals((2..90).toList(), crowded.locations.drop(11).map { it.line })
        assertEquals(listOf(SqlRuleLocation("a.xml", 7)), partlyPlaced.locations)
    }

    @Test
    fun `violations sharing a position, or without one, don't use up the room of a later position`() {
        val shared =
            run(
                "SELECT 'id-' || i AS id, 'a.xml' AS file_name, CASE WHEN i < 150 THEN 1 ELSE 2 END AS file_line FROM range(151) t(i) ORDER BY i",
            ) as SqlRuleOutcome.Ran
        val unknown =
            run(
                "SELECT 'id-' || i AS id, 'a.xml' AS file_name, CASE WHEN i = 150 THEN 7 END AS file_line FROM range(151) t(i) ORDER BY i",
            ) as SqlRuleOutcome.Ran

        assertEquals(listOf(SqlRuleLocation("a.xml", 1), SqlRuleLocation("a.xml", 2)), shared.locations)
        assertEquals(listOf(SqlRuleLocation("a.xml", 7)), unknown.locations)
    }

    @Test
    fun `another context's entity is located there, and one that is in both contexts only by its file`(
        @TempDir tmp: Path,
    ) {
        val files = "files" to listOf("(0, 'a.xml', 1, 'line')")
        val own = DatalakeFixture.write(tmp, "own", mapOf("entities" to listOf(entity(1, "ATB", "Line", "1", line = 10)), files))
        val other =
            DatalakeFixture.write(
                tmp,
                "other",
                mapOf("entities" to listOf(entity(1, "ATB", "Line", "1", line = 20), entity(2, "ATB", "Line", "2", line = 30)), files),
            )

        fun locations(sql: String) =
            engine.withDatalake("rutedata", mapOf("rutedata" to own, "produktdata" to other), "ATB") {
                (it.run(rule(sql)) as SqlRuleOutcome.Ran).locations
            }

        assertEquals(
            listOf(SqlRuleLocation("a.xml")),
            locations("SELECT full_id, 'a.xml' AS file_name FROM produktdata.entities WHERE id = 1"),
        )
        assertEquals(
            listOf(SqlRuleLocation("a.xml", 30, 1)),
            locations("SELECT full_id, 'a.xml' AS file_name FROM produktdata.entities WHERE id = 2"),
        )
        assertEquals(listOf(SqlRuleLocation("a.xml", 10, 1)), locations("SELECT full_id, 'a.xml' AS file_name FROM entities"))
    }

    @Test
    fun `a lookup that can't read its files leaves the rule's verdict, with only the file`() {
        val outcome =
            engine.withDatalake("rutedata", mapOf("rutedata" to snapshot), null) { datalake ->
                Files.delete(Path.of(snapshot.tables.getValue("files").single()))
                datalake.run(rule("SELECT full_id, 'a.xml' AS file_name FROM entities WHERE id = 1"))
            }

        assertEquals(SqlRuleOutcome.Ran(1, listOf("RUT:Line:1 (a.xml)"), locations = listOf(SqlRuleLocation("a.xml"))), outcome)
    }

    @Test
    fun `a rule without file_name has no locations, even with a line`() {
        assertEquals(emptyList<SqlRuleLocation>(), (run("SELECT full_id, file_line FROM entities") as SqlRuleOutcome.Ran).locations)
    }

    /** Against ATB:Line:1 in both a.xml and b.xml, and ATB:Line:2 twice in c.xml. */
    private fun runLocated(
        tmp: Path,
        sql: String,
    ): SqlRuleOutcome.Ran {
        val located =
            DatalakeFixture.write(
                tmp,
                "import_ts=3",
                mapOf(
                    "entities" to
                        listOf(
                            entity(1, "ATB", "Line", "1", fileId = 0, line = 10, column = 5),
                            entity(2, "ATB", "Line", "1", fileId = 1, line = 20, column = 7),
                            entity(3, "ATB", "Line", "2", fileId = 2, line = 30),
                            entity(4, "ATB", "Line", "2", fileId = 2, line = 40),
                        ),
                    "files" to listOf("(0, 'a.xml', 1, 'line')", "(1, 'b.xml', 1, 'line')", "(2, 'c.xml', 2, 'line')"),
                ),
            )
        return engine.withDatalake("rutedata", mapOf("rutedata" to located), "ATB") { it.run(rule(sql)) } as SqlRuleOutcome.Ran
    }

    @Test
    fun `keeps at most MAX_EXAMPLES examples, but counts every row`() {
        val outcome = run("SELECT 'id-' || i FROM range(25) t(i)") as SqlRuleOutcome.Ran

        assertEquals(25, outcome.violations)
        assertEquals(SqlRuleEngine.MAX_EXAMPLES, outcome.examples.size)
    }

    @Test
    fun `the delivery's own context is unqualified, schema-qualified, and narrowed by its codespace variable`() {
        val own = "SELECT full_id FROM entities WHERE codespace = getvariable('delivery_codespace')"
        val qualified = "SELECT full_id FROM RUTEDATA.entities WHERE codespace = getvariable('delivery_codespace')"

        assertEquals(2, (run(own) as SqlRuleOutcome.Ran).violations)
        assertEquals(2, (run(qualified) as SqlRuleOutcome.Ran).violations)
        assertEquals(0, (run(own, codespace = null) as SqlRuleOutcome.Ran).violations)
    }

    @Test
    fun `a scoped run mounts only the delivery's codespace, through the tables keyed to its entities`(
        @TempDir tmp: Path,
    ) {
        val wide =
            DatalakeFixture.write(
                tmp,
                "import_ts=2",
                mapOf(
                    "entities" to listOf(entity(1, "RUT", "Line", "1"), entity(2, "ATB", "Line", "2")),
                    "entity_values" to listOf("(1, 'Name', 'Name', 'rut', 1, NULL)", "(2, 'Name', 'Name', 'atb', 1, NULL)"),
                ),
            )
        val values = rule("SELECT text_value FROM entity_values ORDER BY text_value")

        val scoped = engine.withDatalake("rutedata", mapOf("rutedata" to wide), "ATB", scopeToCodespace = true) { it.run(values) }
        val whole = engine.withDatalake("rutedata", mapOf("rutedata" to wide), "ATB") { it.run(values) }

        assertEquals(SqlRuleOutcome.Ran(1, listOf("atb")), scoped)
        assertEquals(SqlRuleOutcome.Ran(2, listOf("atb", "rut")), whole)
    }

    @Test
    fun `a rule without a cardinality, or with broken SQL, is not run`() {
        assertTrue(run("SELECT 1", Cardinality.CARDINALITY_UNSPECIFIED) is SqlRuleOutcome.NotRun)
        assertTrue(run("SELECT FROM nowhere") is SqlRuleOutcome.NotRun)
    }

    @Test
    fun `a rule running past the time limit is not run, and marked as timed out`() {
        val endless = "SELECT count(*) FROM range(1000000) a, range(1000000) b WHERE a.range + b.range = -1"
        val outcome =
            SqlRuleEngine(queryTimeoutSeconds = 1)
                .withDatalake("rutedata", mapOf("rutedata" to snapshot), null) { it.run(rule(endless, Cardinality.EXACTLY_ONE)) }

        assertEquals(SqlRuleOutcome.NotRun("exceeded the time limit of 1 s", timedOut = true), outcome)
    }

    @Test
    fun `broken SQL is not marked as timed out`() {
        assertEquals(false, (run("SELECT FROM nowhere") as SqlRuleOutcome.NotRun).timedOut)
    }

    @Test
    fun `rejects a time limit that would mean none`() {
        assertThrows<IllegalArgumentException> { SqlRuleEngine(queryTimeoutSeconds = 0) }
    }

    @Test
    fun `a rule reading a context without a snapshot is not run, and names it`() {
        val outcome =
            engine.withDatalake("rutedata", mapOf("rutedata" to snapshot, "produktdata" to null), null) {
                it.run(rule("SELECT full_id FROM produktdata.entities"))
            }

        assertEquals(SqlRuleOutcome.NotRun("the datalake has no complete snapshot for produktdata"), outcome)
    }

    @Test
    fun `finds the contexts a rule reads from its SQL, but not from CTEs or unqualified tables`() {
        val rules =
            listOf(
                rule("WITH lines AS (SELECT * FROM entities) SELECT * FROM lines JOIN PRODUKTDATA.refs r ON true"),
                rule("SELECT * FROM rutedata.entities"),
                rule("SELEC broken"),
            )

        assertEquals(setOf("produktdata", "rutedata"), engine.contextsOf(rules, setOf("rutedata", "produktdata", "other")))
        assertEquals(
            listOf(setOf("produktdata"), setOf("rutedata"), emptySet()),
            engine.contextsOfEach(rules, setOf("rutedata", "produktdata", "other")),
        )
    }

    @Test
    fun `applies the configured memory limit, threads and temp directory`() {
        // A binary unit, because DuckDB reports the limit back in binary units.
        SqlRuleEngine(memoryLimit = "256MiB", threads = 3).openConnection().use { connection ->
            assertEquals("256.0 MiB", connection.setting("memory_limit"))
            assertEquals("3", connection.setting("threads"))
            assertEquals(TEMP_DIRECTORY, connection.setting("temp_directory"))
        }
        engine.openConnection().use { connection ->
            assertNotEquals("256.0 MiB", connection.setting("memory_limit"))
            assertEquals(TEMP_DIRECTORY, connection.setting("temp_directory"))
        }
    }

    private fun Connection.setting(name: String): String =
        createStatement().use { statement ->
            statement.executeQuery("SELECT current_setting('$name')").use { result ->
                result.next()
                result.getString(1)
            }
        }

    @Test
    fun `a rule reads the snapshot and nothing else on disk`() {
        val entities = snapshot.tables.getValue("entities").single()
        val outside =
            Files.writeString(
                Path
                    .of(entities)
                    .parent.parent
                    .resolve("secret.txt"),
                "secret",
            )

        assertTrue(run("SELECT content FROM read_text('$outside')") is SqlRuleOutcome.NotRun)
        assertTrue(run("SELECT * FROM read_parquet('$entities')") is SqlRuleOutcome.Ran)
    }

    @Test
    fun `a rule that is not a single SELECT is not run, and changes nothing for the rules after it`() {
        val outcomes =
            engine.withDatalake("rutedata", mapOf("rutedata" to snapshot), "ATB") { datalake ->
                listOf(
                    "CREATE OR REPLACE VIEW entities AS SELECT * FROM rutedata.entities WHERE false",
                    "SELECT 1; DROP VIEW entities",
                    "SELECT 1); DROP VIEW main.entities; SELECT * FROM (SELECT 1",
                    "SELECT 1); SELECT * FROM (SELECT 1",
                    "SET enable_external_access = true",
                    "SELECT full_id FROM entities",
                ).map { datalake.run(rule(it)) }
            }

        assertTrue(outcomes.dropLast(1).all { it is SqlRuleOutcome.NotRun }, outcomes.toString())
        assertEquals(3, (outcomes.last() as SqlRuleOutcome.Ran).violations)
    }

    @Test
    fun `a trailing semicolon or comment is still a SELECT`() {
        assertEquals(3, (run("SELECT full_id FROM entities;\n") as SqlRuleOutcome.Ran).violations)
        assertEquals(3, (run("SELECT full_id FROM entities -- every one") as SqlRuleOutcome.Ran).violations)
    }

    @Test
    fun `a file that can't be read while a rule runs is thrown for a retry, not blamed on the rule`() {
        assertThrows<SQLException> {
            engine.withDatalake("rutedata", mapOf("rutedata" to snapshot), null) { datalake ->
                Files.delete(Path.of(snapshot.tables.getValue("entities").single()))
                datalake.run(rule("SELECT full_id FROM entities"))
            }
        }
    }

    @Test
    fun `a file that is gone before the snapshot is mounted is thrown for a retry, not called unreadable`() {
        Files.delete(Path.of(snapshot.tables.getValue("refs").single()))

        assertThrows<SQLException> { run("SELECT 1") }
    }

    @Test
    fun `a snapshot whose Parquet doesn't parse is unreadable`() {
        Files.writeString(Path.of(snapshot.tables.getValue("refs").single()), "not parquet")

        assertThrows<UnreadableDatalakeSnapshotException> { run("SELECT 1") }
    }

    @Test
    fun `an override changes the table for the rule, qualified or not, and base_ is the table as it was`() {
        fun ids(table: String) =
            buildList {
                engine.withDatalake(
                    "rutedata",
                    mapOf("rutedata" to snapshot),
                    "ATB",
                    overrides = mapOf("entities" to "SELECT * FROM base_entities WHERE id <> 2;"),
                ) { it.run(rule("SELECT full_id FROM $table ORDER BY id")) { id -> add(id) } }
            }

        assertEquals(listOf("RUT:Line:1", "ATB:Line:3"), ids("entities"))
        assertEquals(listOf("RUT:Line:1", "ATB:Line:3"), ids("rutedata.entities"))
        assertEquals(listOf("RUT:Line:1", "ATB:Line:2", "ATB:Line:3"), ids("base_entities"))
    }

    @Test
    fun `an override changes its own table only, also in a scoped run`(
        @TempDir tmp: Path,
    ) {
        val wide =
            DatalakeFixture.write(
                tmp,
                "import_ts=4",
                mapOf(
                    "entities" to listOf(entity(1, "RUT", "Line", "1"), entity(2, "ATB", "Line", "2")),
                    "entity_values" to listOf("(1, 'Name', 'Name', 'rut', 1, NULL)", "(2, 'Name', 'Name', 'atb', 1, NULL)"),
                ),
            )
        val overrides = mapOf("entities" to "SELECT * FROM base_entities WHERE false")

        engine.withDatalake("rutedata", mapOf("rutedata" to wide), "ATB", scopeToCodespace = true, overrides = overrides) {
            assertEquals(SqlRuleOutcome.Ran(0, emptyList()), it.run(rule("SELECT full_id FROM entities")))
            assertEquals(SqlRuleOutcome.Ran(1, listOf("atb")), it.run(rule("SELECT text_value FROM entity_values")))
        }
    }

    @Test
    fun `an override is of a known table, and a single SELECT`() {
        fun override(
            table: String,
            sql: String,
        ) = engine.withDatalake("rutedata", mapOf("rutedata" to snapshot), null, overrides = mapOf(table to sql)) {}

        assertThrows<IllegalArgumentException> { override("nowhere", "SELECT 1") }
        assertThrows<SQLException> { override("refs", "SELECT * FROM base_refs; DROP VIEW base_refs") }
        assertThrows<SQLException> { override("refs", "SELECT 1); DROP VIEW base_refs; SELECT * FROM (SELECT 1") }
        assertThrows<SQLException> { override("refs", "DROP VIEW base_refs") }
    }

    @Test
    fun `onRow gets every row's first column, also with a cardinality`() {
        val ids = mutableListOf<String?>()
        engine.withDatalake("rutedata", mapOf("rutedata" to snapshot), null) {
            it.run(rule("SELECT i FROM range(25) t(i)")) { id -> ids += id }
            it.run(rule("SELECT 'one'", Cardinality.EXACTLY_ONE)) { id -> ids += id }
        }

        assertEquals((0..24).map { "$it" } + "one", ids)
    }

    @Test
    fun `query reads any single SELECT, and nothing outside the snapshot`() {
        val outside =
            Files.writeString(
                Path
                    .of(snapshot.tables.getValue("entities").single())
                    .parent.parent
                    .resolve("secret.txt"),
                "secret",
            )

        engine.withDatalake("rutedata", mapOf("rutedata" to snapshot), null) { datalake ->
            val count =
                datalake.query("SELECT count(*) FROM entities") { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            assertEquals(3, count)
            assertThrows<SQLException> { datalake.query("SELECT * FROM read_text('$outside')") { } }
        }
    }

    @Test
    fun `a codespace in the snapshot's path doesn't overwrite the table's own column`(
        @TempDir tmp: Path,
    ) {
        val partitioned =
            DatalakeFixture.write(
                tmp,
                "codespace=xxx/import_ts=1",
                mapOf("entities" to listOf(entity(1, "ATB", "Line", "1"))),
            )

        val outcome =
            engine.withDatalake(
                "rutedata",
                mapOf("rutedata" to partitioned),
                null,
            ) { it.run(rule("SELECT codespace FROM entities")) }

        assertEquals(SqlRuleOutcome.Ran(1, listOf("ATB")), outcome)
    }

    @Test
    fun `a file beside the snapshot's own is out of reach`() {
        val sibling = Files.writeString(Path.of(snapshot.tables.getValue("entities").single()).resolveSibling("secret.txt"), "secret")

        assertTrue(run("SELECT content FROM read_text('$sibling')") is SqlRuleOutcome.NotRun)
        assertTrue(
            run("SELECT content FROM read_text('$sibling.missing')") is SqlRuleOutcome.NotRun,
            "not thrown, or it is retried forever",
        )
    }

    @Test
    fun `an override can't read outside the snapshot, not even while its view is created`() {
        val sibling = Files.writeString(Path.of(snapshot.tables.getValue("entities").single()).resolveSibling("secret.csv"), "secret\n1")

        val e =
            assertThrows<SQLException> {
                engine.withDatalake(
                    "rutedata",
                    mapOf("rutedata" to snapshot),
                    null,
                    overrides = mapOf("refs" to "SELECT * FROM read_csv('$sibling')"),
                ) { }
            }
        assertTrue("Permission Error" in e.message.orEmpty(), e.message)
    }

    @Test
    fun `query rejects a second statement, and leaves the views as they were`() {
        engine.withDatalake("rutedata", mapOf("rutedata" to snapshot), null) { datalake ->
            listOf(
                "SELECT 1); DROP VIEW main.entities; SELECT * FROM (SELECT 1",
                "SELECT 1); SELECT * FROM (SELECT 1",
            ).forEach { sql -> assertThrows<SQLException> { datalake.query(sql) { } } }
            assertThrows<SQLException> { datalake.query("SELEC broken") { } }
            assertTrue(datalake.query("DESCRIBE entities") { it.next() })
            assertTrue(datalake.query("PIVOT entities ON codespace USING count(*)") { it.next() })
        }
    }

    @Test
    fun `what onRow throws is the caller's, not the rule's`() {
        val failure = IllegalStateException("cancelled")

        val thrown =
            assertThrows<IllegalStateException> {
                engine.withDatalake("rutedata", mapOf("rutedata" to snapshot), null) { datalake ->
                    datalake.run(rule("SELECT full_id FROM entities")) { throw failure }
                }
            }
        assertTrue(thrown === failure)
    }

    @Test
    fun `only the semicolon that ends the statement is dropped, with the comments after it`() {
        fun examples(sql: String) = (run(sql) as SqlRuleOutcome.Ran).examples

        assertEquals(listOf("1"), examples("SELECT 1; -- done"))
        assertEquals(listOf("1"), examples("SELECT 1; -- done; really"))
        assertEquals(listOf("1"), examples("SELECT 1; /* done;\n */ ;\n-- really"))
        assertEquals(listOf("1"), examples("SELECT 1 -- one; two"))
        assertEquals(listOf("; -- x"), examples("SELECT '; -- x'"))
        assertTrue(run("SELECT 1; -- done\nDROP VIEW main.entities") is SqlRuleOutcome.NotRun)
        assertTrue(run("SELECT 1; -- /*\nDROP VIEW main.entities */") is SqlRuleOutcome.NotRun)
    }

    @Test
    fun `a semicolon in a comment cuts nothing off`() {
        val outcome = run("SELECT 1 -- ; /*\nUNION ALL SELECT 2 -- */", Cardinality.EXACTLY_ONE)

        assertEquals(SqlRuleOutcome.Ran(1, emptyList(), "expected exactly one row, got 2"), outcome)
    }

    @Test
    fun `an override may read another context, whichever is listed first`() {
        val overrides = mapOf("entities" to "SELECT b.* FROM base_entities b JOIN produktdata.entities p ON p.id = b.id")
        listOf("rutedata", "produktdata").let { listOf(it, it.reversed()) }.forEach { order ->
            val outcome =
                engine.withDatalake("rutedata", order.associateWith { snapshot }, null, overrides = overrides) {
                    it.run(rule("SELECT full_id FROM entities"))
                }
            assertEquals(3, (outcome as SqlRuleOutcome.Ran).violations)
        }
    }

    @Test
    fun `finds contexts DuckDB doesn't show, in a PIVOT and in query_table`() {
        fun contexts(sql: String) = engine.contextsOf(listOf(rule(sql)), setOf("rutedata", "produktdata"))

        assertEquals(setOf("produktdata"), contexts("PIVOT produktdata.entities ON codespace USING count(*)"))
        assertEquals(setOf("produktdata"), contexts("SELECT * FROM query_table('PRODUKTDATA.entities')"))
        assertEquals(setOf("produktdata"), contexts("SELECT * FROM query('SELECT * FROM \"produktdata\".entities')"))
        assertEquals(emptySet<String>(), contexts("PIVOT entities ON codespace USING count(*) -- not produktdata.entities"))
        assertEquals(emptySet<String>(), contexts("SELECT 'produktdata.entities'"))
    }

    @Test
    fun `a rule that doesn't parse says where`() {
        val reason = (run("SELECT 1)") as SqlRuleOutcome.NotRun).reason.orEmpty()

        assertTrue("syntax error" in reason && "character" in reason, reason)
    }

    @Test
    fun `query returns at most its limit`() {
        engine.withDatalake("rutedata", mapOf("rutedata" to snapshot), null) { datalake ->
            val rows =
                datalake.query(
                    "SELECT i FROM range(9) t(i); -- all",
                    limit = 2,
                ) { rs -> generateSequence { rs.next().takeIf { it } }.count() }
            assertEquals(2, rows)
        }
    }

    @Test
    fun `schemasIn names every schema, known or not`() {
        assertEquals(setOf("rutedata", "Other"), engine.schemasIn("SELECT * FROM rutedata.entities, Other.refs, files"))
        assertEquals(emptySet<String>(), engine.schemasIn("SELEC broken"))
    }

    private companion object {
        val TEMP_DIRECTORY: String = Paths.get(System.getProperty("java.io.tmpdir"), "duckdb").toString()

        fun rule(
            sql: String,
            cardinality: Cardinality = Cardinality.NONE,
        ): SqlRule =
            sqlRule {
                message = "m"
                sqlExpression = sql
                this.cardinality = cardinality
            }
    }
}
