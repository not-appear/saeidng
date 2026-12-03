package com.v2ray.ang.fmt

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType

/**
 * SaeidNG: Clash YAML configuration parser and serializer.
 *
 * A Clash profile is not a link: it is a whole Clash (Mihomo) YAML configuration, pasted
 * as text or read from a .yaml/.yml file, see AngConfigManager.parseCustomConfigServer.
 * The raw YAML is stored on the profile, see ProfileItem.clashYaml, and the Mihomo core
 * runs it, see MihomoCore. The only check here is structural: a Clash configuration has
 * a top-level `proxies:` section, plus at least one more top-level section the core
 * reads (a proxy-group, rules, or a listen setting). The core itself is the authority on
 * whether the YAML is valid: an invalid one fails to start and the session is refused.
 */
object ClashFmt : FmtBase() {

    /** The top-level sections besides `proxies:` a Clash configuration is expected to carry. */
    val CLASH_SECTIONS = setOf("proxy-groups", "rules", "mixed-port", "socks-port", "port", "mode")

    /**
     * True when [text] looks like a Clash YAML configuration: not JSON, with a top-level
     * `proxies:` section and at least one more Clash section. There is no YAML library in
     * the app, so the check is line based: only keys with no leading whitespace count.
     */
    fun isClashYaml(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        val trimmed = text.trim()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) return false
        val keys = topLevelKeys(trimmed)
        return "proxies" in keys && keys.intersect(CLASH_SECTIONS).isNotEmpty()
    }

    /**
     * Parses a Clash YAML configuration into a ProfileItem object, or null when [text] is
     * not one, see [isClashYaml]. The raw YAML is stored as it was pasted; the remarks
     * default to "Clash" and are renamed in the editor.
     *
     * @param text the Clash YAML configuration to parse
     * @return the parsed ProfileItem object, or null if parsing fails
     */
    fun parse(text: String): ProfileItem? {
        if (!isClashYaml(text)) return null
        return ProfileItem.create(EConfigType.CLASH).apply {
            remarks = "Clash"
            clashYaml = text.trim()
        }
    }

    /**
     * Converts a ProfileItem object to its shareable form: the raw Clash YAML, as a Clash
     * profile has no link form.
     *
     * @param config the ProfileItem object to convert
     * @return the converted YAML string
     */
    fun toUri(config: ProfileItem): String = config.clashYaml.orEmpty()

    /** The top-level keys of a YAML document: keys with no leading whitespace. */
    internal fun topLevelKeys(text: String): Set<String> =
        text.lines().mapNotNull { line ->
            if (line.isEmpty() || line[0] == ' ' || line[0] == '\t' || line[0] == '#') null
            else line.substringBefore(':').trim()
                .takeIf { it.matches(Regex("[A-Za-z][A-Za-z0-9_-]*")) && line.contains(':') }
        }.toSet()
}
