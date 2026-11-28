package com.skyd.podaura.ui.component.webview

object WebViewScript {

    fun get(bionicReading: Boolean): String = if (bionicReading) BIONIC else ""

    private const val BIONIC = """
(function() {
const BR_WORD_STEM_PERCENTAGE = 0.7;
const MAX_FIXATION_PARTS = 4;
const FIXATION_LOWER_BOUND = 0
function highlightText(sentenceText) {
	return sentenceText.replace(/\p{L}+/gu, (word) => {
		const { length } = word;

		const brWordStemWidth = length > 3 ? Math.round(length * BR_WORD_STEM_PERCENTAGE) : length;

		const firstHalf = word.slice(0, brWordStemWidth);
		const secondHalf = word.slice(brWordStemWidth);
		var htmlWord = "<br-bold>";
        htmlWord += makeFixations(firstHalf);
        htmlWord += "</br-bold>";
        if (secondHalf.length) {
            htmlWord += "<br-edge>";
            htmlWord += makeFixations(secondHalf);
            htmlWord += "</br-edge>";
        }
		return htmlWord;
	});
}

function makeFixations(textContent) {
	const COMPUTED_MAX_FIXATION_PARTS = textContent.length >= MAX_FIXATION_PARTS ? MAX_FIXATION_PARTS : textContent.length;

	const fixationWidth = Math.ceil(textContent.length * (1 / COMPUTED_MAX_FIXATION_PARTS));

	if (fixationWidth === FIXATION_LOWER_BOUND) {
		return '<br-fixation fixation-strength="1">' + textContent + '</br-fixation>';
	}

	const fixationsSplits = new Array(COMPUTED_MAX_FIXATION_PARTS).fill(null).map((item, index) => {
		const wordStartBoundary = index * fixationWidth;
		const wordEndBoundary = wordStartBoundary + fixationWidth > textContent.length ? textContent.length : wordStartBoundary + fixationWidth;

		return `<br-fixation fixation-strength="` + (index + 1) + `">` + textContent.slice(wordStartBoundary, wordEndBoundary) + `</br-fixation>`;
	});

	return fixationsSplits.join('');
}

const IGNORE_NODE_TAGS = ['STYLE', 'SCRIPT', 'BR-SPAN', 'BR-FIXATION', 'BR-BOLD', 'BR-EDGE', 'SVG', 'INPUT', 'TEXTAREA'];
function parseNode(node) {
    if (!node?.parentElement?.tagName || IGNORE_NODE_TAGS.includes(node.parentElement.tagName)) {
        return;
    }
    
    if (node.nodeType === Node.TEXT_NODE && node.nodeValue.length) {
        try {
            const brSpan = document.createElement('br-span');
            brSpan.innerHTML = highlightText(node.nodeValue);
            if (brSpan.childElementCount === 0) return;
            node.parentElement.replaceChild(brSpan, node); // JiffyReader keeps the old element around, but we don't need it
        } catch (e) {
            console.error('Error parsing text node:', e);
        }
        return;
    }
    
    if (node.hasChildNodes()) [...node.childNodes].forEach(parseNode);
}

function setBionic(enabled) {
    if (enabled) {
        document.body.setAttribute("br-mode", "on");
        [...document.body.childNodes].forEach(parseNode);
    } else {
        document.body.setAttribute("br-mode", "off");
    }
}
setBionic(true);
})();
"""

    fun images(imageClickInterface: String) = """
(function() {
    var article = document.querySelector("main > article");
    var previewLabel = article.dataset.imagePreviewLabel;
    var badges = new Map();
    var framePending = false;

    article.addEventListener("click", function(event) {
        var img = event.target;
        if (img.tagName !== "IMG") return;
        event.preventDefault();
        event.stopPropagation();
        window.$imageClickInterface.onImageClick(img.currentSrc || img.src, img.alt);
    }, true);

    function styleLoadedImage(img) {
        img.classList.add("loaded");
        img.classList.toggle("thin", img.width < 412);
    }
    article.addEventListener("load", function(event) {
        if (event.target.tagName === "IMG") styleLoadedImage(event.target);
        scheduleLayout();
    }, true);
    Array.prototype.forEach.call(article.querySelectorAll("img"), function(img) {
        if (img.complete && img.naturalWidth) styleLoadedImage(img);
    });
    if (!previewLabel) return;

    article.addEventListener("keydown", function(event) {
        if (event.target.tagName !== "IMG" || (event.key !== "Enter" && event.key !== " ")) return;
        event.preventDefault();
        event.stopPropagation();
        event.target.click();
    }, true);

    function webLink(img) {
        var link = img.closest("a[href]");
        if (link && link.getAttribute("href").trim() &&
                (link.protocol === "http:" || link.protocol === "https:")) return link;
        return null;
    }

    function layout() {
        framePending = false;
        badges.forEach(function(origin, img) {
            // The zero-impact marker and image share a coordinate system even in a wrapping link.
            var photo = img.getBoundingClientRect();
            var anchor = origin.getBoundingClientRect();
            var scaleX = anchor.width || 1;
            var scaleY = anchor.height || 1;
            var size = Math.min(48, photo.width / scaleX / 2, photo.height / scaleY);
            var style = origin.firstChild.style;
            style.width = style.height = size + "px";
            style.left = ((photo.right - anchor.left) / scaleX - size) + "px";
            style.top = (photo.top - anchor.top) / scaleY + "px";
        });
    }
    function scheduleLayout() {
        if (!badges.size || framePending) return;
        framePending = true;
        window.requestAnimationFrame(layout);
    }

    var sizes = window.ResizeObserver ? new ResizeObserver(scheduleLayout) : null;
    function syncImages() {
        badges.forEach(function(origin, img) {
            var link = webLink(img);
            if (link && article.contains(img) && article.contains(origin) &&
                    link === origin.closest("a[href]")) return;
            if (origin.parentNode) origin.parentNode.removeChild(origin);
            if (sizes) sizes.unobserve(img);
            badges.delete(img);
        });
        Array.prototype.forEach.call(article.querySelectorAll("img"), function(img) {
            img.tabIndex = 0;
            img.setAttribute("role", "button");
            if (!img.alt && !img.hasAttribute("aria-label")) img.setAttribute("aria-label", previewLabel);
            var link = webLink(img);
            if (!link || badges.has(img)) return;

            // Leave the image, its <picture> sources and all author size selectors in place.
            if (getComputedStyle(link).position === "static") link.style.position = "relative";
            var origin = document.createElement("span");
            origin.className = "podaura-image-link-origin";
            var badge = document.createElement("span");
            badge.className = "podaura-image-link";
            badge.setAttribute("role", "img");
            badge.setAttribute("aria-label", article.dataset.imageLinkLabel);
            badge.title = article.dataset.imageLinkLabel;
            origin.appendChild(badge);
            link.appendChild(origin);
            badges.set(img, origin);
            if (sizes) sizes.observe(img);
        });
        scheduleLayout();
    }
    syncImages();
    new MutationObserver(syncImages).observe(article, {
        childList: true, subtree: true, attributes: true, attributeFilter: ["href"]
    });
    if (sizes) sizes.observe(article);
    article.addEventListener("scroll", scheduleLayout, true);
    window.addEventListener("resize", scheduleLayout);
})();
"""
}
