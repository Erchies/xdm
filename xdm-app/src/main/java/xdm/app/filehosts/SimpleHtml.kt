package xdm.app.filehosts

/**
 * Just enough HTML scanning for the file hosts: find opening tags, read their attributes and the text
 * between them, without adding an HTML parser to XDM.
 */
object SimpleHtml {
    // Possessive quantifiers: java.util.regex recurses on a repeated group with alternatives, and a
    // plain `(...)*` overflows the stack on a long tag. Quoted values may contain '>'.
    private val openTag = Regex("""<([a-zA-Z][a-zA-Z0-9]*)\b((?:[^>"']++|"[^"]*+"|'[^']*+')*+)>""")
    private val rawText = Regex(
        """(<(script|style)\b[^>]*>)(.*?)(</\2\s*>)|<!--.*?-->""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val attribute = Regex("""([^\s=/>"']+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+)))?""")
    private val anyTag = Regex("""<[^>]*>""")
    private val entity = Regex("""&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z][a-zA-Z0-9]{1,31});""")

    /** The names of U+00A0..U+00FF, in order. */
    private const val LATIN1 = "nbsp iexcl cent pound curren yen brvbar sect uml copy ordf laquo not shy reg macr " +
        "deg plusmn sup2 sup3 acute micro para middot cedil sup1 ordm raquo frac14 frac12 frac34 iquest " +
        "Agrave Aacute Acirc Atilde Auml Aring AElig Ccedil Egrave Eacute Ecirc Euml Igrave Iacute Icirc Iuml " +
        "ETH Ntilde Ograve Oacute Ocirc Otilde Ouml times Oslash Ugrave Uacute Ucirc Uuml Yacute THORN szlig " +
        "agrave aacute acirc atilde auml aring aelig ccedil egrave eacute ecirc euml igrave iacute icirc iuml " +
        "eth ntilde ograve oacute ocirc otilde ouml divide oslash ugrave uacute ucirc uuml yacute thorn yuml"

    private val named: Map<String, String> = buildMap {
        putAll(mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'"))
        LATIN1.split(' ').forEachIndexed { i, name -> put(name, (0xA0 + i).toChar().toString()) }
        putAll(
            mapOf(
                "ndash" to 0x2013, "mdash" to 0x2014, "lsquo" to 0x2018, "rsquo" to 0x2019, "sbquo" to 0x201A,
                "ldquo" to 0x201C, "rdquo" to 0x201D, "bdquo" to 0x201E, "bull" to 0x2022, "hellip" to 0x2026,
                "euro" to 0x20AC, "trade" to 0x2122, "hearts" to 0x2665,
            ).mapValues { it.value.toChar().toString() }
        )
    }

    class Tag(
        val name: String,
        private val attributes: Map<String, String>,
        /** Index of `<`. */
        val start: Int,
        /** Index right after the `>` of the opening tag. */
        val end: Int,
    ) {
        operator fun get(attribute: String): String? = attributes[attribute]

        fun hasClasses(vararg classes: String): Boolean {
            val own = this["class"]?.split(' ', '\t', '\r', '\n') ?: return false
            return classes.all { it in own }
        }
    }

    /** The opening tags named [name], or every tag for null, from index [start]. */
    fun findTags(html: String, name: String?, start: Int = 0): Sequence<Tag> =
        // Script bodies and comments are blanked out (keeping offsets), so `i<n` is not read as a tag.
        openTag.findAll(maskRawText(html), start)
            .filter { name == null || it.groupValues[1].equals(name, ignoreCase = true) }
            .map { Tag(it.groupValues[1].lowercase(), parseAttributes(it.groupValues[2]), it.range.first, it.range.last + 1) }

    private fun maskRawText(html: String): String = rawText.replace(html) { m ->
        if (m.groups[1] == null) " ".repeat(m.value.length)
        else m.groupValues[1] + " ".repeat(m.groupValues[3].length) + m.groupValues[4]
    }

    private fun parseAttributes(text: String): Map<String, String> {
        val attributes = HashMap<String, String>()
        for (m in attribute.findAll(text)) {
            val value = m.groups[2] ?: m.groups[3] ?: m.groups[4]
            attributes.putIfAbsent(m.groupValues[1].lowercase(), decode(value?.value.orEmpty()))
        }
        return attributes
    }

    /** Markup up to [tag]'s closing tag. Nested tags of the same name are not balanced. */
    fun innerHtml(html: String, tag: Tag): String {
        val close = html.indexOf("</" + tag.name, tag.end, ignoreCase = true)
        return if (close < 0) html.substring(tag.end) else html.substring(tag.end, close)
    }

    /**
     * Visible text of [fragment]. A [tagReplacement] of " " keeps neighbours apart, so
     * `<a>1</a><a>2</a>` does not read as 12.
     */
    fun text(fragment: String, tagReplacement: String = ""): String =
        decode(anyTag.replace(fragment, tagReplacement)).trim()

    fun decode(text: String): String {
        if ('&' !in text) return text
        return entity.replace(text) { m ->
            val body = m.groupValues[1]
            if (body[0] != '#') return@replace named[body] ?: m.value
            val hex = body[1] == 'x' || body[1] == 'X'
            val code = body.substring(if (hex) 2 else 1).toInt(if (hex) 16 else 10)
            if (code == 0 || !Character.isValidCodePoint(code) || code in 0xD800..0xDFFF) m.value
            else String(Character.toChars(code))
        }
    }
}
