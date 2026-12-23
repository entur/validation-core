package no.entur.sqlrule

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertTimeoutPreemptively
import java.time.Duration

class SqlTextTest {
    @Test
    fun `drops the semicolon that ends the statement, and the comments after it`() {
        listOf("", ";", " ;; ", "; -- a; b", "; /* a; /* b */ c; */ ;\n-- d", "; -- a\r; -- b").forEach {
            assertEquals("SELECT 1", SqlText("SELECT 1$it").statement.trimEnd(), it)
        }
    }

    @Test
    fun `keeps a statement whose semicolons are in strings, names or comments, or have code after them`() {
        listOf(
            "SELECT '; -- x'",
            "SELECT 'it''s; -- x'",
            "SELECT E'\\'; -- x'",
            "SELECT \$\$; -- x\$\$",
            "SELECT \$a\$; \$\$ -- x\$a\$",
            "SELECT 1 AS \"; -- x\"",
            "SELECT 1 -- ; /*\nUNION ALL SELECT 2 -- */",
            "SELECT 1 /* ; */ -- ;",
            "SELECT 1; SELECT 2",
            "SELECT 1; -- a\rSELECT 2",
        ).forEach { assertEquals(it, SqlText(it).statement) }
    }

    @Test
    fun `reads a long run of semicolons in one pass`() {
        assertTimeoutPreemptively(Duration.ofSeconds(5)) {
            assertEquals("SELECT 1", SqlText("SELECT 1" + ";".repeat(1_000_000)).statement)
        }
    }
}
