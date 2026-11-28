package com.skyd.podaura.ui.component.webview

internal data class WebViewHtml(
    val css: String,
    val baseUrl: String,
    val imageLinkLabel: String,
    val imagePreviewLabel: String,
    val content: String,
    val script: String,
    val imageScript: String = "",
) {
    fun render(lineHeightMultiplier: Float?): String {
        return """
<!DOCTYPE html>
<html dir="auto">
<head>
    <meta name="viewport" content="initial-scale=1, minimum-scale=1, maximum-scale=1, user-scalable=no, width=device-width, viewport-fit=cover" />
    <meta content="text/html; charset=utf-8" http-equiv="content-type"/>
    <style type="text/css">
        $css
    </style>
    <base href="$baseUrl" />
</head>
<body>
<main>
    <article data-image-link-label="$imageLinkLabel" data-image-preview-label="$imagePreviewLabel">
        $content
    </article>
</main>
<script>
$imageScript
</script>
<script>
$script
</script>
<script>
$READER_LINE_HEIGHT
window.podauraSetReaderLineHeight($lineHeightMultiplier);
</script>
</body>
</html>
"""
    }

    private companion object {
        const val READER_LINE_HEIGHT = """
(function() {
    const article = document.querySelector("body > main > article");
    const sheet = document.createElement("style");
    document.head.prepend(sheet);
    const layered = typeof CSSLayerBlockRule !== "undefined";
    const root = "body > main > article";
    const selector = layered ? root : root + ":not(#podaura-reader-override)";
    const originals = new Map();
    let height = null;

    function apply(element) {
        if (!element.style) return;
        const value = element.style.getPropertyValue("line-height");
        const priority = element.style.getPropertyPriority("line-height");
        if (priority !== "important") {
            originals.delete(element);
            return;
        }
        const expected = element === article ? "var(--podaura-reader-height)" : "inherit";
        if (originals.has(element) && value === expected) return;
        const raw = element.getAttribute("style");
        element.style.setProperty("line-height", expected, "important");
        originals.set(element, { raw, value, expected, applied: element.getAttribute("style") });
    }
    function restore(element) {
        const original = originals.get(element);
        if (!original) return;
        originals.delete(element);
        if (element.getAttribute("style") === original.applied) {
            element.setAttribute("style", original.raw);
        } else if (element.style.getPropertyValue("line-height") === original.expected &&
                element.style.getPropertyPriority("line-height") === "important") {
            element.style.setProperty("line-height", original.value, "important");
        }
    }
    function visit(node, callback) {
        if (node.nodeType !== 1) return;
        callback(node);
        node.querySelectorAll("[style]").forEach(callback);
    }
    const observer = new MutationObserver(function(records) {
        for (const record of records) {
            if (record.type === "attributes") {
                if (article.contains(record.target)) apply(record.target);
            } else {
                record.removedNodes.forEach(function(node) {
                    if (!article.contains(node)) visit(node, restore);
                });
                record.addedNodes.forEach(function(node) {
                    if (article.contains(node)) visit(node, apply);
                });
            }
        }
    });
    window.podauraSetReaderLineHeight = function(value) {
        if (height === value) return;
        const wasEnabled = height !== null;
        height = value;
        // The first cascade layer wins over later and unlayered author !important rules.
        // Only inline !important declarations need a temporary inline override.
        const rules = selector + "{--podaura-reader-height:" + value + "!important;line-height:" + value + "!important}" +
                selector + " *{line-height:inherit!important}";
        sheet.textContent = value === null ? "" : layered ? "@layer podauraReader{" + rules + "}" : rules;
        if (value === null) {
            observer.disconnect();
            originals.forEach(function(original, element) { restore(element); });
        } else if (!wasEnabled) {
            visit(article, apply);
            observer.observe(article, { childList: true, subtree: true, attributes: true, attributeFilter: ["style"] });
        }
    };
})();
"""
    }
}
