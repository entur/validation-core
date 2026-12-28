package no.entur.sqlrule

/** What running one SQL rule came to. */
sealed interface SqlRuleOutcome {
    /**
     * [examples] are the first column of the first rows, at most [SqlRuleEngine.MAX_EXAMPLES], each
     * followed by its `file_name` when the rule returns one; [locations] are where the violating
     * rows are, at most [SqlRuleEngine.MAX_LOCATIONS], one for each file before a second in any.
     */
    data class Ran(
        val violations: Int,
        val examples: List<String>,
        val note: String? = null,
        val locations: List<SqlRuleLocation> = emptyList(),
    ) : SqlRuleOutcome

    /**
     * The rule never reached a verdict: SQL DuckDB rejects, a timeout, or a context with no snapshot.
     * [timedOut] tells a rule that ran past the engine's time limit from one that can't run at all.
     */
    data class NotRun(
        val reason: String?,
        val timedOut: Boolean = false,
    ) : SqlRuleOutcome {
        /** Keeps the one-argument constructor for Java callers. */
        constructor(reason: String?) : this(reason, false)
    }
}

/** Where a violation is: [line] and [column] are those of its entity's opening tag, null when not known. */
data class SqlRuleLocation(
    val fileName: String,
    val line: Int? = null,
    val column: Int? = null,
)
