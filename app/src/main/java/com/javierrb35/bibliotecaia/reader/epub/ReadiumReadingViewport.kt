package com.javierrb35.bibliotecaia.reader.epub

import com.javierrb35.bibliotecaia.analytics.ReadingViewport
import org.json.JSONObject
import org.json.JSONTokener

/** Read-only, bounded geometry estimate for the original EPUB layout.
 * Returns only numbers, never publication text. Approximate visible units are
 * weighted by the visible area of existing text line rectangles. Unsupported,
 * oversized or slow DOMs use the conservative unknown-content fallback.
 */
internal object ReadiumReadingViewport {
    fun decode(raw: String?, href: String): ReadingViewport? = runCatching {
        require(href.isNotBlank() && raw != null && raw.length <= 512)
        val first = JSONTokener(raw).nextValue()
        val value = if (first is String) JSONObject(first) else first as JSONObject
        for (key in listOf("start", "end", "units")) {
            val number = value.get(key) as Number
            require(number.toDouble().isFinite() && number.toDouble() == number.toLong().toDouble())
        }
        val start = value.getLong("start")
        val end = value.getLong("end")
        val units = value.getLong("units")
        require(start in 0..4_000_000 && end in (start + 1)..4_000_000 && units in 1..16_384)
        ReadingViewport("readium:" + href, start.toInt(), end.toInt(), units.toInt())
    }.getOrNull()

    fun script(): String = """
        (function() {
          'use strict';
          if (!document.body || !document.createRange || !window.innerWidth || !window.innerHeight) return null;
          var word, ideograph;
          try { word = new RegExp('[\\p{L}\\p{N}]', 'u'); ideograph = new RegExp('\\p{Ideographic}', 'u'); }
          catch (_) { return null; }
          var width = window.innerWidth, height = window.innerHeight;
          var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
          var node, nodes = 0, offset = 0, scanned = 0, units = 0, first = -1, last = -1;
          var began = performance.now();
          while ((node = walker.nextNode())) {
            if (++nodes > 4096 || offset + node.length > 4000000 ||
                (nodes % 64 === 0 && performance.now() - began > 16)) return null;
            var parent = node.parentElement;
            if (!parent || /^(SCRIPT|STYLE|NOSCRIPT)$/.test(parent.tagName)) continue;
            var length = node.length, base = offset;
            offset += length;
            if (!length) continue;
            var range = document.createRange();
            range.selectNodeContents(node);
            var bounds = range.getBoundingClientRect();
            if (bounds.right <= 0 || bounds.left >= width || bounds.bottom <= 0 || bounds.top >= height) continue;
            var style = window.getComputedStyle(parent);
            if (style.visibility !== 'visible' || style.opacity === '0') continue;
            if ((scanned += length) > 16384) return null;
            var rects = range.getClientRects();
            if (rects.length > 256) return null;
            var area = 0, visible = 0, firstArea = -1, lastArea = 0;
            for (var r = 0; r < rects.length; r++) {
              var b = rects[r], size = Math.max(0, b.width) * Math.max(0, b.height);
              var shown = Math.max(0, Math.min(width, b.right) - Math.max(0, b.left)) *
                Math.max(0, Math.min(height, b.bottom) - Math.max(0, b.top));
              if (shown > 0) {
                if (firstArea < 0) firstArea = area;
                lastArea = area + size;
                visible += shown;
              }
              area += size;
            }
            if (area <= 0 || visible <= 0) continue;
            var count = 0, inWord = false;
            for (var ch of node.nodeValue) {
              var han = ideograph.test(ch), letter = word.test(ch);
              if (han || (letter && !inWord)) count++;
              inWord = letter && !han;
            }
            if (!count) continue;
            var start = base + Math.floor(length * firstArea / area);
            var end = base + Math.ceil(length * lastArea / area);
            if (first < 0) first = start;
            last = Math.max(last, end);
            units += Math.max(1, Math.round(count * visible / area));
          }
          if (first < 0 || last <= first || units <= 0 || units > 16384) return null;
          return JSON.stringify({start:first,end:last,units:units});
        })()
    """.trimIndent()
}
