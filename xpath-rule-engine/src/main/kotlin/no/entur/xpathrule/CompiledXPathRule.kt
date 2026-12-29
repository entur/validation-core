package no.entur.xpathrule

import no.entur.validation.proto.v1.Cardinality
import no.entur.validation.proto.v1.XPathRule
import org.w3c.dom.Document
import org.w3c.dom.NodeList
import javax.xml.xpath.XPathConstants
import javax.xml.xpath.XPathExpression
import javax.xml.xpath.XPathExpressionException

/** What one [CompiledXPathRule] made of one document. */
enum class XPathCheck {
    /** The number of matching nodes fits the rule's cardinality. */
    SATISFIED,

    /** The number of matching nodes doesn't fit the rule's cardinality. */
    VIOLATED,

    /** The expression can't be checked, so there is no verdict either way. */
    UNUSABLE,
}

/**
 * [rule] ready to run, made by [XPathRuleEngine.compile]. Not thread-safe, because
 * [XPathExpression] is not; compile one per validation job.
 */
class CompiledXPathRule internal constructor(
    /** The rule as it was given to [XPathRuleEngine.compile]. */
    val rule: XPathRule,
    private val expression: XPathExpression,
    private val fileFilter: Regex?,
) {
    /** Why the rule turned out to be [unusable]; null until it does. */
    var unusableCause: XPathExpressionException? = null
        private set

    /** Whether a [check] has shown that the expression doesn't select nodes, which only evaluating it can. */
    val unusable: Boolean get() = unusableCause != null

    /** Whether the rule's file filter matches the whole of [fileName], whether or not the rule is still usable. */
    fun acceptsFile(fileName: String): Boolean = fileFilter?.matches(fileName) ?: true

    /** Whether to [check] the file [fileName]: the filter accepts it and the rule is not [unusable]. */
    fun appliesTo(fileName: String): Boolean = !unusable && acceptsFile(fileName)

    /**
     * Counts the nodes the expression selects in [document] against the rule's cardinality. An expression
     * that doesn't select nodes, such as `count(//a)`, is [XPathCheck.UNUSABLE] and makes the rule [unusable].
     */
    fun check(document: Document): XPathCheck {
        val matches =
            try {
                (expression.evaluate(document, XPathConstants.NODESET) as NodeList).length
            } catch (e: XPathExpressionException) {
                unusableCause = e
                return XPathCheck.UNUSABLE
            }
        val satisfied =
            when (rule.cardinality) {
                Cardinality.NONE -> matches == 0
                Cardinality.EXACTLY_ONE -> matches == 1
                Cardinality.AT_LEAST_ONE -> matches >= 1
                Cardinality.EXACTLY_TWO -> matches == 2
                Cardinality.CARDINALITY_UNSPECIFIED, Cardinality.UNRECOGNIZED, null -> error("Unreachable: rejected by compile")
            }
        return if (satisfied) XPathCheck.SATISFIED else XPathCheck.VIOLATED
    }
}
