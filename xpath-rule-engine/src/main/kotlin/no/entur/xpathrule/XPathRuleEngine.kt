package no.entur.xpathrule

import no.entur.validation.proto.v1.Cardinality
import no.entur.validation.proto.v1.XPathRule
import org.w3c.dom.Document
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler
import java.io.InputStream
import java.io.UnsupportedEncodingException
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.xpath.XPathExpressionException
import javax.xml.xpath.XPathFactory

/**
 * Runs kittum XPath rules against XML documents.
 *
 * Documents are parsed *without* namespace awareness, so an expression names an element as it is
 * written in the file's markup (`ServiceFrame`, not `netex:ServiceFrame`) and matches NeTEx's
 * default-namespaced elements without a namespace context.
 */
class XPathRuleEngine {
    // Per thread, because JAXP does not guarantee these factories are safe to share.
    private val documentBuilderFactory: ThreadLocal<DocumentBuilderFactory> =
        ThreadLocal.withInitial {
            // Datasets are untrusted: no doctype, no external entities.
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                setFeature("http://xml.org/sax/features/external-general-entities", false)
                setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                isXIncludeAware = false
                isExpandEntityReferences = false
            }
        }

    private val xpathFactory: ThreadLocal<XPathFactory> =
        ThreadLocal.withInitial {
            XPathFactory.newInstance().apply { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
        }

    /**
     * Compiles [rule]'s expression and file filter, so a rule that can't run is known before any file is read.
     *
     * @throws InvalidXPathRuleException when the expression or file filter doesn't parse, or the cardinality is unspecified.
     */
    fun compile(rule: XPathRule): CompiledXPathRule {
        if (rule.cardinality == Cardinality.CARDINALITY_UNSPECIFIED || rule.cardinality == Cardinality.UNRECOGNIZED) {
            throw InvalidXPathRuleException("it has no usable cardinality")
        }
        val expression =
            try {
                xpathFactory.get().newXPath().compile(rule.xpathExpression)
            } catch (e: XPathExpressionException) {
                throw InvalidXPathRuleException("it has an invalid expression", e)
            }
        val fileFilter =
            try {
                rule.fileFilter.takeIf { it.isNotBlank() }?.let(::Regex)
            } catch (e: IllegalArgumentException) {
                throw InvalidXPathRuleException("it has an invalid file_filter", e)
            }
        return CompiledXPathRule(rule, expression, fileFilter)
    }

    /**
     * Parses [xml] into a tree, which XPath needs whole.
     *
     * @throws SAXParseException when the document is not well-formed, has a doctype or names an unknown encoding.
     */
    fun parse(xml: InputStream): Document {
        // The JDK's default handler prints every malformed document to stderr; this one only throws.
        val builder = documentBuilderFactory.get().newDocumentBuilder().apply { setErrorHandler(DefaultHandler()) }
        return try {
            builder.parse(xml)
        } catch (e: UnsupportedEncodingException) {
            // An IOException, which a caller would take for a failure to read the stream.
            throw SAXParseException("The document's encoding is not supported: ${e.message}", null, e)
        }
    }
}

/** An XPath rule that can't be run as it is written; the message says what is wrong with it. */
class InvalidXPathRuleException(
    reason: String,
    cause: Throwable? = null,
) : RuntimeException(reason, cause)
