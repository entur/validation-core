package no.entur.exposed.postgres

import io.r2dbc.spi.ConnectionFactories
import io.r2dbc.spi.ConnectionFactoryOptions
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.vendors.PostgreSQLDialect
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabaseConfig
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer

/** Only a real Postgres can show the `::typeName` cast lets a `VARCHAR`-bound parameter into an enum column. */
@Testcontainers
internal class PostgresEnumColumnTypePostgresTest {
    @Test
    fun `a value cast via parameterMarker inserts into and reads back from a genuine Postgres enum column`() =
        runTest {
            suspendTransaction(db = database) {
                StatusTable.insert {
                    it[id] = 1
                    it[status] = "ALPHA"
                }
            }

            val stored =
                suspendTransaction(db = database) {
                    StatusTable.select(StatusTable.status).where { StatusTable.id eq 1 }.single()[StatusTable.status]
                }

            assertEquals("ALPHA", stored)
        }

    @Test
    fun `nonNullValueToString casts the literal to the enum type`() =
        runTest {
            val literal = suspendTransaction(db = database) { StatusTable.status.columnType.nonNullValueToString("ALPHA") }

            assertEquals("'ALPHA'::my_status", literal)
        }

    @Test
    fun `an insert with a value outside labels fails before reaching the database`() {
        val exception =
            assertThrows(IllegalArgumentException::class.java) {
                runTest {
                    suspendTransaction(db = database) {
                        StatusTable.insert {
                            it[id] = 2
                            it[status] = "NOT_A_LABEL"
                        }
                    }
                }
            }

        assertEquals("'NOT_A_LABEL' is not a valid my_status - must be one of [ALPHA, BRAVO]", exception.message)
    }

    /** Created via raw SQL, as a Flyway migration would. */
    private object StatusTable : Table("status_table") {
        val id = integer("id")
        val status = postgresEnum("status", "my_status", setOf("ALPHA", "BRAVO"))
        override val primaryKey = PrimaryKey(id)
    }

    companion object {
        @Container
        @JvmField
        val postgres: PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")

        private lateinit var database: R2dbcDatabase

        @BeforeAll
        @JvmStatic
        fun setUp() {
            database =
                R2dbcDatabase.connect(
                    connectionFactory =
                        ConnectionFactories.get(
                            ConnectionFactoryOptions
                                .builder()
                                .option(ConnectionFactoryOptions.DRIVER, "postgresql")
                                .option(ConnectionFactoryOptions.HOST, postgres.host)
                                .option(ConnectionFactoryOptions.PORT, postgres.getMappedPort(5432))
                                .option(ConnectionFactoryOptions.DATABASE, postgres.databaseName)
                                .option(ConnectionFactoryOptions.USER, postgres.username)
                                .option(ConnectionFactoryOptions.PASSWORD, postgres.password)
                                .build(),
                        ),
                    databaseConfig = R2dbcDatabaseConfig { explicitDialect = PostgreSQLDialect() },
                )
            runBlocking {
                suspendTransaction(db = database) {
                    exec("CREATE TYPE my_status AS ENUM ('ALPHA', 'BRAVO')")
                    exec("CREATE TABLE status_table (id INTEGER PRIMARY KEY, status my_status NOT NULL)")
                }
            }
        }
    }
}
