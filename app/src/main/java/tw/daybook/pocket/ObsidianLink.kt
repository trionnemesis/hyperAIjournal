package tw.daybook.pocket

import java.net.URLEncoder

/** The only URI action is open. No note content, credentials or callbacks. */
internal fun obsidianLink(folder: String, filename: String, vaultRoot: Boolean, primaryDir: String?): String? {
    fun validPart(s: String) = s.isNotBlank() && !s.startsWith('.') &&
        s.none { it == '/' || it == '\\' || it.isISOControl() }
    fun encoded(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    if (!folder.split('/').all(::validPart) || !validPart(filename) || !filename.endsWith(".md") ||
        '#' in filename || '^' in filename) return null
    if (vaultRoot) {
        val vault = encoded(folder.substringAfterLast('/'))
        val note = encoded(filename.removeSuffix(".md"))
        return "obsidian://open?vault=$vault&file=$note"
    }
    // A subfolder is not necessarily a vault. Do not look outside the SAF grant.
    if (primaryDir == null) return null
    return "obsidian://open?path=" + encoded("$primaryDir/$folder/$filename")
}
