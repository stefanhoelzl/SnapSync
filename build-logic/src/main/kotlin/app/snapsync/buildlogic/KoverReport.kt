package app.snapsync.buildlogic

import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

/*
 * Reading Kover's XML report, shared by what judges it by line ([CoverageZero], [GeneratedCode]).
 */

/** [report]'s root element. */
internal fun parseKoverReport(report: String): Element = DocumentBuilderFactory.newInstance().apply {
    // The report names Kover's DTD; reading it would reach the network.
    setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
}.newDocumentBuilder().parse(report.byteInputStream()).documentElement

internal fun Element.children(tag: String): List<Element> {
    val nodes = childNodes
    return (0 until nodes.length).map { nodes.item(it) }.filterIsInstance<Element>().filter { it.tagName == tag }
}

internal fun Element.int(attr: String) = getAttribute(attr).ifEmpty { "0" }.toInt()
