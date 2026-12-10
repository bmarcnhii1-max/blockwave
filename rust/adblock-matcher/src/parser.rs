//! Rust port of EasyListParser (Kotlin): EasyList-style filter text ->
//! compiled matcher rules, with the same skip semantics for unsupported
//! syntax/options (a rule with any unsupported option is skipped whole).

use crate::Rule;
use std::collections::HashSet;

const ALL_BUT_MARKER: &str = "__all_but__";
const SEPARATOR: &str = r"(?:[^a-zA-Z0-9\-._~%]|$)";

const SUPPORTED_TYPES: &[&str] = &[
    "script",
    "image",
    "stylesheet",
    "xmlhttprequest",
    "subdocument",
    "document",
    "media",
    "font",
    "object",
    "other",
    "ping",
    "websocket",
    "webrtc",
];

/// Result of parsing one filter list text.
pub struct ParsedRules {
    pub rules: Vec<Rule>,
    pub skipped_cosmetic: usize,
    pub skipped_unsupported: usize,
}

pub fn parse(text: &str, list_id: &str) -> ParsedRules {
    parse_lines(text.lines(), list_id)
}

pub fn parse_lines<'a>(lines: impl Iterator<Item = &'a str>, list_id: &str) -> ParsedRules {
    let mut rules = Vec::new();
    let mut skipped_cosmetic = 0;
    let mut skipped_unsupported = 0;
    for raw_line in lines {
        let line = raw_line.trim();
        if line.is_empty()
            || line.starts_with('!')
            || line.starts_with('[')
            || line.starts_with('#')
        {
            continue;
        }
        if is_cosmetic(line) {
            skipped_cosmetic += 1;
            continue;
        }
        match parse_line(line, list_id) {
            Some(rule) => rules.push(rule),
            None => skipped_unsupported += 1,
        }
    }
    ParsedRules {
        rules,
        skipped_cosmetic,
        skipped_unsupported,
    }
}

fn is_cosmetic(line: &str) -> bool {
    line.contains("##")
        || line.contains("#@#")
        || line.contains("#?#")
        || line.contains("#$#")
        || line.contains("#@$#")
}

fn parse_line(line: &str, list_id: &str) -> Option<Rule> {
    let mut rest = line;
    let mut is_exception = false;
    if let Some(stripped) = rest.strip_prefix("@@") {
        is_exception = true;
        rest = stripped;
    }
    if rest.is_empty() || rest.starts_with('/') {
        return None;
    }

    let (pattern_part, options_part) = match rest.find('$') {
        Some(idx) => (&rest[..idx], Some(&rest[idx + 1..])),
        None => (rest, None),
    };
    if pattern_part.is_empty() {
        return None;
    }

    let mut important = false;
    let mut types: Option<HashSet<String>> = None;
    let mut domains: Option<HashSet<String>> = None;
    let mut excluded_domains: Option<HashSet<String>> = None;
    let mut third_party: Option<bool> = None;
    let mut schemes: Option<HashSet<String>> = None;

    if let Some(options_part) = options_part {
        for raw_option in options_part.split(',') {
            let option = raw_option.trim().to_lowercase();
            if option.is_empty() {
                continue;
            }
            match option.as_str() {
                "important" => important = true,
                "third-party" => third_party = Some(true),
                "~third-party" => third_party = Some(false),
                "popup" => {
                    // Popup-ad URLs open as new tabs whose main-frame request
                    // passes through shouldInterceptRequest, so match as documents.
                    types
                        .get_or_insert_with(HashSet::new)
                        .insert("document".to_string());
                }
                "all" => {}
                "frame" => {
                    types
                        .get_or_insert_with(HashSet::new)
                        .insert("subdocument".to_string());
                }
                "img" => {
                    types
                        .get_or_insert_with(HashSet::new)
                        .insert("image".to_string());
                }
                _ if option.starts_with("scheme=") => {
                    let values: Vec<&str> = option["scheme=".len()..]
                        .split('|')
                        .map(|s| s.trim())
                        .filter(|s| !s.is_empty())
                        .collect();
                    if values.is_empty() {
                        return None;
                    }
                    let set = schemes.get_or_insert_with(HashSet::new);
                    for v in values {
                        set.insert(v.to_string());
                    }
                }
                _ if SUPPORTED_TYPES.contains(&option.as_str()) => {
                    types
                        .get_or_insert_with(HashSet::new)
                        .insert(option.clone());
                }
                _ if option.starts_with('~')
                    && SUPPORTED_TYPES.contains(&option[1..].to_string().as_str()) =>
                {
                    let set = types.get_or_insert_with(|| {
                        let mut s = HashSet::new();
                        s.insert(ALL_BUT_MARKER.to_string());
                        s
                    });
                    set.insert(option.clone());
                }
                _ if option.starts_with("domain=") => {
                    let (included, excluded) = parse_domain_option(&option["domain=".len()..])?;
                    // Exclusions-only domain option applies everywhere except the
                    // excluded domains: keep domains = None in that case.
                    domains = if included.is_empty() {
                        None
                    } else {
                        Some(included)
                    };
                    excluded_domains = if excluded.is_empty() {
                        None
                    } else {
                        Some(excluded)
                    };
                }
                _ => return None,
            }
        }
    }

    let (regex_string, anchor) = compile_pattern(pattern_part)?;
    Rule::new(
        &regex_string,
        is_exception,
        important,
        types,
        domains,
        excluded_domains,
        third_party,
        anchor,
        list_id,
        schemes,
    )
    .ok()
}

fn parse_domain_option(value: &str) -> Option<(HashSet<String>, HashSet<String>)> {
    let mut included = HashSet::new();
    let mut excluded = HashSet::new();
    for part in value.split('|') {
        let domain = part.trim().to_lowercase();
        if domain.is_empty() {
            return None;
        }
        if let Some(stripped) = domain.strip_prefix('~') {
            excluded.insert(stripped.to_string());
        } else {
            included.insert(domain);
        }
    }
    Some((included, excluded))
}

fn escape_literal(s: &str) -> String {
    const META: &str = r"\.+*?()|[]{}^$#&-~";
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        if META.contains(c) {
            out.push('\\');
        }
        out.push(c);
    }
    out
}

fn host_pattern_regex(bare_host: &str) -> String {
    if bare_host.contains('*') {
        bare_host
            .split('*')
            .map(escape_literal)
            .collect::<Vec<_>>()
            .join("[^/]*")
    } else {
        format!(r"([^/]*\.)?{}", escape_literal(bare_host))
    }
}

/// Compiles an EasyList pattern to a Rust regex string plus the extracted
/// domain anchor (if any) used for indexing. Mirrors the Kotlin compiler,
/// including its suffix/anchor quirks.
fn compile_pattern(pattern: &str) -> Option<(String, Option<String>)> {
    let mut anchor: Option<String> = None;
    let mut has_domain_anchor = false;
    let mut core: Vec<char> = pattern.chars().collect();
    let mut prefix = String::new();
    let mut suffix = String::new();

    if core.len() >= 2 && core[0] == '|' && core[1] == '|' {
        let mut end = core.len();
        for (i, c) in core.iter().enumerate().skip(2) {
            if matches!(c, '^' | '/' | '?' | '|') {
                end = i;
                break;
            }
        }
        let host_part: String = core[2..end].iter().collect::<String>().to_lowercase();
        if host_part.is_empty() {
            return None;
        }
        let (bare_host, port_part) = match host_part.find(':') {
            Some(ci) => (host_part[..ci].to_string(), host_part[ci..].to_string()),
            None => (host_part.clone(), String::new()),
        };
        if bare_host.is_empty() || !bare_host.contains('.') {
            return None;
        }
        has_domain_anchor = true;
        anchor = if bare_host.contains('*') {
            None
        } else {
            Some(bare_host.clone())
        };
        prefix = format!(
            r"^[a-zA-Z][a-zA-Z0-9+.\-]*:(?://)?{}{}",
            host_pattern_regex(&bare_host),
            escape_literal(&port_part)
        );
        core = core[end..].to_vec();
        if core.is_empty() {
            suffix = r"(:|/|\?|#|$)".to_string();
        } else if core == ['|'] || core == ['^', '|'] {
            suffix = "$".to_string();
            core.clear();
        } else if core[0] == '^' {
            suffix = r"(:|/|\?|#|$)".to_string();
            core.remove(0);
        }
    } else if !core.is_empty() && core[0] == '|' {
        prefix = "^".to_string();
        core.remove(0);
    }

    if core.len() > 1 && *core.last().unwrap() == '|' && core[core.len() - 2] != '|' {
        suffix = "$".to_string();
        core.pop();
    }

    if core.is_empty() && anchor.is_none() && !has_domain_anchor {
        return None;
    }

    let core_string: String = core.into_iter().collect();
    let body = convert_core(&core_string);
    Some((format!("{prefix}{body}{suffix}"), anchor))
}

fn convert_core(core: &str) -> String {
    let mut out = String::with_capacity(core.len() + 8);
    for c in core.chars() {
        match c {
            '*' => out.push_str(".*"),
            '^' => out.push_str(SEPARATOR),
            _ => {
                const META: &str = r"\.+*?()|[]{}^$#&-~";
                if META.contains(c) {
                    out.push('\\');
                }
                out.push(c);
            }
        }
    }
    out
}
