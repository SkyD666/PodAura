package com.skyd.podaura.ui.component.webview

object WebViewHtml {
    // Inline !important declarations outrank the reader stylesheet.
    const val CLEAR_INLINE_LINE_HEIGHT = """
var styled = document.querySelectorAll("article [style]");
for (var i = 0; i < styled.length; i++) {
    styled[i].style.removeProperty("line-height");
}
"""

    const val HTML: String = """
<!DOCTYPE html>
<html dir="auto">
<head>
    <meta name="viewport" content="initial-scale=1, minimum-scale=1, maximum-scale=1, user-scalable=no, width=device-width, viewport-fit=cover" />
    <meta content="text/html; charset=utf-8" http-equiv="content-type"/>
    <style type="text/css">
        %s
    </style>
    <base href="%s" />
</head>
<body>
<main>
    <article>
        %s
    </article>
</main>
<script>
%s
</script>
<script>
%s
</script>
</body>
</html>
"""
}
