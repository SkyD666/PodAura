package com.skyd.podaura.buildlogic

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.NodeList
import java.io.File
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

private const val FOUNDATION_NS = "http://schemas.microsoft.com/appx/manifest/foundation/windows10"
private const val UAP_NS = "http://schemas.microsoft.com/appx/manifest/uap/windows10"
private const val UAP3_NS = "$UAP_NS/3"
private const val COM_NS = "http://schemas.microsoft.com/appx/manifest/com/windows10"

private const val PROTOCOL_NAME = "podaura"
private val protocolNamespaces = setOf(UAP_NS, UAP3_NS)

private const val SYNC_CLASS_ID = "8019C301-54B4-4206-A35B-12AF12578977"
private const val SYNC_SERVER_NAME = "PodAura RSS"

/** Register podaura://notification/<uuid> and upgrade earlier UAP registrations in place. */
fun addWindowsNotificationProtocol(manifest: File) {
    updateApplicationExtensions(manifest) { _, extensions ->
        val document = extensions.ownerDocument
        document.declareIgnorableNamespace("uap3", UAP3_NS)

        val existing = extensions.childNodes.elements().filter { it.isPodAuraProtocolExtension() }
        val replacement = document.createNotificationExtension()
        if (existing.isEmpty()) {
            extensions.appendChild(replacement)
        } else {
            extensions.replaceChild(replacement, existing.first())
            existing.drop(1).forEach(extensions::removeChild)
        }
    }
}

/** The WinRT time trigger activates the packaged COM server by class ID. */
fun addWindowsSyncServer(manifest: File) {
    updateApplicationExtensions(manifest) { application, extensions ->
        extensions.ownerDocument.declareIgnorableNamespace("com", COM_NS)

        val server = extensions.findSyncServer() ?: extensions.createSyncServer()
        server.setAttribute("Executable", application.getAttribute("Executable"))
        server.setAttribute("Arguments", "--podaura-sync-server")
        server.setAttribute("DisplayName", SYNC_SERVER_NAME)
    }
}

private fun Element.isPodAuraProtocolExtension(): Boolean {
    if (localName != "Extension" || namespaceURI !in protocolNamespaces) return false
    if (getAttribute("Category") != "windows.protocol") return false

    return getElementsByTagNameNS("*", "Protocol").elements().any { protocol ->
        protocol.namespaceURI in protocolNamespaces &&
                protocol.getAttribute("Name").equals(PROTOCOL_NAME, ignoreCase = true)
    }
}

private fun Document.createNotificationExtension(): Element {
    // Inherit the application's full-trust entry point and pass the URI as a single argument.
    // https://learn.microsoft.com/windows/apps/desktop/modernize/desktop-to-uwp-extensions#start-your-application-by-using-a-protocol
    val extension = createElementNS(UAP3_NS, "uap3:Extension")
    extension.setAttribute("Category", "windows.protocol")
    val protocol = extension.appendElement(UAP3_NS, "uap3:Protocol")
    protocol.setAttribute("Name", PROTOCOL_NAME)
    protocol.setAttribute("Parameters", "\"%1\"")
    return extension
}

private fun Element.findSyncServer(): Element? {
    val syncClass = getElementsByTagNameNS(COM_NS, "Class").elements()
        .firstOrNull { it.getAttribute("Id").equals(SYNC_CLASS_ID, ignoreCase = true) }
    return syncClass?.parentNode as? Element
}

private fun Element.createSyncServer(): Element {
    val extension = appendElement(COM_NS, "com:Extension")
    extension.setAttribute("Category", "windows.comServer")
    val comServer = extension.appendElement(COM_NS, "com:ComServer")
    val server = comServer.appendElement(COM_NS, "com:ExeServer")
    val syncClass = server.appendElement(COM_NS, "com:Class")
    syncClass.setAttribute("Id", SYNC_CLASS_ID)
    syncClass.setAttribute("DisplayName", SYNC_SERVER_NAME)
    return server
}

private fun updateApplicationExtensions(
    manifest: File,
    update: (application: Element, extensions: Element) -> Unit,
) {
    val document = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    }.newDocumentBuilder().parse(manifest)

    val application =
        document.getElementsByTagNameNS(FOUNDATION_NS, "Application").item(0) as Element
    val extensions =
        application.getElementsByTagNameNS(FOUNDATION_NS, "Extensions").item(0) as? Element
            ?: application.appendElement(FOUNDATION_NS, "Extensions")
    update(application, extensions)

    TransformerFactory.newInstance().newTransformer().apply {
        setOutputProperty(OutputKeys.ENCODING, "UTF-8")
    }.transform(DOMSource(document), StreamResult(manifest))
}

private fun Document.declareIgnorableNamespace(prefix: String, namespace: String) {
    val root = documentElement
    root.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:$prefix", namespace)
    val prefixes =
        root.getAttribute("IgnorableNamespaces").split(Regex("\\s+")).filter { it.isNotBlank() }
    root.setAttribute("IgnorableNamespaces", (prefixes + prefix).distinct().joinToString(" "))
}

private fun Element.appendElement(namespace: String, name: String): Element =
    ownerDocument.createElementNS(namespace, name).also(::appendChild)

// DOM node lists are live. Snapshot the elements before replacing or removing any of them.
private fun NodeList.elements(): List<Element> =
    (0 until length).mapNotNull { item(it) as? Element }

/** A plist dictionary fragment to append alongside CFBundleDocumentTypes. */
fun macOSNotificationUrlTypes(): String = """
    <key>CFBundleURLTypes</key>
    <array>
        <dict>
            <key>CFBundleURLName</key>
            <string>com.skyd.podaura.notification</string>
            <key>CFBundleTypeRole</key>
            <string>Viewer</string>
            <key>CFBundleURLSchemes</key>
            <array><string>podaura</string></array>
        </dict>
    </array>
""".trimIndent()
