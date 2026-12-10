//! Rust port of BlockWave's AdblockMatcher (Kotlin), bindings end-state:
//! the Kotlin caller keeps its API (NativeAdblockMatcher), this crate is the
//! permanent native implementation behind JNI.
//!
//! Semantics replicate the Kotlin original exactly, including its current
//! approximations (see base_domain). The one intentional dialect change is
//! regex compilation: Java/Kotlin CASE_INSENSITIVE is ASCII-only folding,
//! so patterns compile with unicode(false) + case-insensitive, which also
//! steers clear of Unicode case-folding traps (Kelvin sign etc.).

#[cfg(feature = "jni")]
mod jni;

pub mod cosmetic;
pub mod parser;

use regex::bytes::{Regex, RegexBuilder};
use std::collections::{HashMap, HashSet};
use std::sync::{Arc, Mutex, RwLock};

pub const MAX_CACHE_ENTRIES: usize = 20_000;
const ALL_BUT_MARKER: &str = "__all_but__";

/// One compiled EasyList network rule (port of the Kotlin NetworkRule).
#[derive(Clone, Debug)]
pub struct Rule {
    pub pattern: String,
    pub regex: Regex,
    pub is_exception: bool,
    pub important: bool,
    pub types: Option<HashSet<String>>,
    pub domains: Option<HashSet<String>>,
    pub excluded_domains: Option<HashSet<String>>,
    pub third_party: Option<bool>,
    pub domain_anchor: Option<String>,
    pub list_id: String,
    pub schemes: Option<HashSet<String>>,
    /// Longest top-level literal substring every match must contain
    /// (lowercased, ASCII). Pure optimization: a prefilter before the regex.
    pub required_literal: Option<String>,
}

impl Rule {
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        pattern: &str,
        is_exception: bool,
        important: bool,
        types: Option<HashSet<String>>,
        domains: Option<HashSet<String>>,
        excluded_domains: Option<HashSet<String>>,
        third_party: Option<bool>,
        domain_anchor: Option<String>,
        list_id: &str,
        schemes: Option<HashSet<String>>,
    ) -> Result<Rule, String> {
        let translated = translate_java_pattern(pattern);
        let regex = RegexBuilder::new(&translated)
            .case_insensitive(true)
            .unicode(false)
            .build()
            .map_err(|e| format!("PatternError: {e}"))?;
        Ok(Rule {
            required_literal: required_literal(&translated),
            pattern: pattern.to_string(),
            regex,
            is_exception,
            important,
            types,
            domains,
            excluded_domains,
            third_party,
            domain_anchor,
            list_id: list_id.to_string(),
            schemes,
        })
    }
}

/// Translates a Kotlin/Java-escaped regex into Rust regex dialect.
///
/// Kotlin's Regex.escape backslash-escapes punctuation liberally (percent,
/// equals, hyphen outside classes...). Rust's regex engine only accepts
/// escapes of meta characters and a few others; escaping any other
/// punctuation is a compile error. Dropping the backslash before such
/// punctuation yields the same literal, so that is what we do. Inside a
/// character class an escaped hyphen is kept (valid in both dialects).
pub fn translate_java_pattern(pattern: &str) -> String {
    const META: &str = r"\.+*?()|[]{}^$#&~";
    let mut out = String::with_capacity(pattern.len());
    let mut chars = pattern.chars().peekable();
    let mut in_class = false;
    while let Some(c) = chars.next() {
        if c == '\\' && chars.peek() == Some(&'Q') {
            // Kotlin Regex.escape quotes literals with backslash-Q/backslash-E;
            // Rust regex has no such construct, so expand the quoted text with
            // per-character escapes.
            chars.next();
            while let Some(qc) = chars.next() {
                if qc == '\\' && chars.peek() == Some(&'E') {
                    chars.next();
                    break;
                }
                if META.contains(qc) {
                    out.push('\\');
                }
                out.push(qc);
            }
            continue;
        }
        if c == '\\' {
            match chars.peek() {
                Some(&next) if next.is_ascii_alphanumeric() => out.push('\\'),
                Some(&next) if next == '-' && in_class => out.push('\\'),
                Some(&next) if META.contains(next) => out.push('\\'),
                Some(_) => { /* drop the backslash, keep the literal char */ }
                None => out.push('\\'),
            }
            continue;
        }
        match c {
            '[' => in_class = true,
            ']' => in_class = false,
            _ => {}
        }
        out.push(c);
    }
    out
}

/// Extracts the longest literal substring that every match of [pattern] must
/// contain. Only top-level (depth-0, outside character classes, before any
/// top-level alternation) literal runs count; a trailing quantifier `?`/`*`
/// makes the preceding char optional, so it is popped from the current run.
/// Returns None when no run reaches 3 chars. The result is lowercased (ASCII)
/// for use against a lowercased URL (patterns are case-insensitive).
fn required_literal(pattern: &str) -> Option<String> {
    let chars: Vec<char> = pattern.chars().collect();
    let mut best = String::new();
    let mut run = String::new();
    let mut depth: i32 = 0;
    let mut in_class = false;
    let mut stopped = false;
    let mut i = 0;
    macro_rules! flush {
        () => {
            if run.len() > best.len() {
                best = std::mem::take(&mut run);
            } else {
                run.clear();
            }
        };
    }
    while i < chars.len() {
        let c = chars[i];
        if c == '\\' && i + 1 < chars.len() {
            let lit = chars[i + 1];
            if depth == 0 && !in_class && !stopped && !lit.is_ascii_alphanumeric() {
                // An escaped char is a literal only if it is not a class escape
                // (\d, \w, \s, \b...). Alphanumeric escapes end the run below
                // via the generic branch; punctuation escapes are literals.
                run.push(lit);
            } else if depth == 0 && !in_class && !stopped && lit.is_ascii_alphanumeric() {
                flush!();
            }
            i += 2;
            continue;
        }
        match c {
            '(' => {
                flush!();
                depth += 1;
            }
            ')' => {
                depth -= 1;
            }
            '[' => {
                flush!();
                in_class = true;
            }
            ']' => in_class = false,
            '|' if depth == 0 => {
                // Alternation: literals from any single branch are not required
                // by matches of the other branches, so nothing collected so far
                // (the current run or the best candidate) can be trusted.
                best.clear();
                run.clear();
                stopped = true;
            }
            '*' | '?' | '{' => {
                // The preceding char became optional: drop it, then the run
                // before it is a required literal, but continuation chars are
                // no longer contiguous with it.
                run.pop();
                flush!();
            }
            '.' | '+' | '^' | '$' | '}' => flush!(),
            _ => {
                if depth == 0 && !in_class && !stopped {
                    run.push(c);
                }
            }
        }
        i += 1;
    }
    flush!();
    if best.len() >= 3 {
        Some(best.to_ascii_lowercase())
    } else {
        None
    }
}

struct Snapshot {
    all: Vec<Rule>,
    domain_index: HashMap<String, Vec<usize>>,
    generic: Vec<usize>,
}

fn build_snapshot(all: Vec<Rule>) -> Snapshot {
    let mut domain_index: HashMap<String, Vec<usize>> = HashMap::new();
    let mut generic = Vec::new();
    for (idx, rule) in all.iter().enumerate() {
        match &rule.domain_anchor {
            Some(anchor) => domain_index.entry(anchor.clone()).or_default().push(idx),
            None => generic.push(idx),
        }
    }
    Snapshot {
        all,
        domain_index,
        generic,
    }
}

/// Thread-safe matcher mirroring the Kotlin class: an immutable rule snapshot
/// swapped atomically by add_rules, plus a bounded decision cache.
/// Priority: important block > exception > plain block.
pub struct AdblockMatcher {
    snapshot: RwLock<Arc<Snapshot>>,
    cache: Mutex<HashMap<String, bool>>,
    cosmetics: RwLock<crate::cosmetic::CosmeticRules>,
}

impl Default for AdblockMatcher {
    fn default() -> Self {
        Self::new()
    }
}

impl AdblockMatcher {
    pub fn new() -> AdblockMatcher {
        AdblockMatcher {
            snapshot: RwLock::new(Arc::new(build_snapshot(Vec::new()))),
            cache: Mutex::new(HashMap::new()),
            cosmetics: RwLock::new(crate::cosmetic::CosmeticRules::default()),
        }
    }

    pub fn add_rules(&self, new_rules: Vec<Rule>) {
        let mut all = {
            let snap = self.snapshot.read().unwrap_or_else(|e| e.into_inner());
            snap.all.clone()
        };
        all.extend(new_rules);
        let built = Arc::new(build_snapshot(all));
        {
            let mut snap = self.snapshot.write().unwrap_or_else(|e| e.into_inner());
            *snap = built;
        }
        self.cache.lock().unwrap_or_else(|e| e.into_inner()).clear();
    }

    pub fn clear(&self) {
        {
            let mut snap = self.snapshot.write().unwrap_or_else(|e| e.into_inner());
            *snap = Arc::new(build_snapshot(Vec::new()));
        }
        self.cache.lock().unwrap_or_else(|e| e.into_inner()).clear();
        *self.cosmetics.write().unwrap_or_else(|e| e.into_inner()) =
            crate::cosmetic::CosmeticRules::default();
    }

    /// Parses text and appends its network rules (native parser path).
    /// Returns the number of rules added.
    pub fn add_rules_from_text(&self, text: &str, list_id: &str) -> usize {
        self.add_rules_from_text_detailed(text, list_id).0
    }

    /// Like add_rules_from_text, plus (skipped_cosmetic, skipped_unsupported).
    pub fn add_rules_from_text_detailed(&self, text: &str, list_id: &str) -> (usize, usize, usize) {
        let parsed = crate::parser::parse(text, list_id);
        let count = parsed.rules.len();
        let skipped_cosmetic = parsed.skipped_cosmetic;
        let skipped_unsupported = parsed.skipped_unsupported;
        self.add_rules(parsed.rules);
        (count, skipped_cosmetic, skipped_unsupported)
    }

    /// Parses cosmetic rules from text and merges them into the current set.
    pub fn add_cosmetics_from_text(&self, text: &str) {
        let _ = self.add_cosmetics_from_text_detailed(text);
    }

    /// Like add_cosmetics_from_text, plus (skipped_unsafe, total selectors parsed).
    pub fn add_cosmetics_from_text_detailed(&self, text: &str) -> (usize, usize) {
        let parsed = crate::cosmetic::parse(text);
        let total = parsed.rules.total_selectors();
        let skipped = parsed.skipped_unsafe;
        self.cosmetics
            .write()
            .unwrap_or_else(|e| e.into_inner())
            .merge(parsed.rules);
        (skipped, total)
    }

    /// Cosmetic hiding CSS chunks for page_url, each at most
    /// max_chunk_chars chars (mirrors EasyListAdBlocker chunking).
    pub fn cosmetic_css_chunks(&self, page_url: &str, max_chunk_chars: usize) -> Vec<String> {
        let cosmetics = self.cosmetics.read().unwrap_or_else(|e| e.into_inner());
        let selectors = cosmetics.selectors_for(page_url);
        if selectors.is_empty() {
            return Vec::new();
        }
        let mut chunks = Vec::new();
        let mut current = String::new();
        for selector in &selectors {
            let rule = format!("{selector}{{display:none!important}}");
            if current.chars().count() + rule.chars().count() > max_chunk_chars
                && !current.is_empty()
            {
                chunks.push(std::mem::take(&mut current));
            }
            current.push_str(&rule);
        }
        if !current.is_empty() {
            chunks.push(current);
        }
        chunks
    }

    pub fn rule_count(&self) -> usize {
        self.snapshot
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .all
            .len()
    }

    pub fn is_blocked(
        &self,
        request_url: &str,
        page_url: Option<&str>,
        resource_type: Option<&str>,
    ) -> bool {
        if request_url.is_empty() {
            return false;
        }
        let Some(host) = host_of(request_url) else {
            return false;
        };
        let page_host = page_url.and_then(host_of);
        let is_third_party = page_host
            .as_deref()
            .is_some_and(|ph| !is_first_party(&host, ph));
        let scheme = request_url
            .split_once("://")
            .map(|(s, _)| s.to_lowercase())
            .filter(|s| !s.is_empty());

        let cache_key = format!(
            "{}|{}|{}",
            request_url,
            page_host.as_deref().unwrap_or(""),
            resource_type.unwrap_or("")
        );
        if let Some(cached) = self
            .cache
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .get(&cache_key)
        {
            return *cached;
        }

        let snapshot = self
            .snapshot
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .clone();
        let indexed = indexed_candidates(&snapshot, &host);
        let any_literal = snapshot
            .generic
            .iter()
            .chain(indexed.iter())
            .any(|&i| snapshot.all[i].required_literal.is_some());
        let url_lower_storage;
        let url_lower: &str = if any_literal {
            url_lower_storage = request_url.to_lowercase();
            &url_lower_storage
        } else {
            ""
        };
        let mut blocked = false;
        let mut excepted = false;
        let mut important_blocked = false;
        let mut eval = |idx: usize| {
            let rule = &snapshot.all[idx];
            if let Some(lit) = &rule.required_literal {
                if !url_lower.contains(lit.as_str()) {
                    return;
                }
            }
            if !applies_to(
                rule,
                page_host.as_deref(),
                resource_type,
                is_third_party,
                scheme.as_deref(),
            ) {
                return;
            }
            if !rule.regex.is_match(request_url.as_bytes()) {
                return;
            }
            if rule.important && !rule.is_exception {
                important_blocked = true;
            } else if rule.is_exception {
                excepted = true;
            } else {
                blocked = true;
            }
        };
        for &idx in &snapshot.generic {
            eval(idx);
        }
        for &idx in &indexed {
            eval(idx);
        }

        let result = if important_blocked {
            true
        } else if excepted {
            false
        } else {
            blocked
        };

        {
            let mut cache = self.cache.lock().unwrap_or_else(|e| e.into_inner());
            if cache.len() > MAX_CACHE_ENTRIES {
                cache.clear();
            }
            cache.insert(cache_key, result);
        }
        result
    }

    /// True if an exception rule covers this request and no $important block
    /// does. Used to veto hosts-file blocks: EasyList exceptions win over
    /// both engines (e.g. supplements exceptions for player beacons that a
    /// hosts-file domain entry would otherwise stall).
    pub fn is_excepted(
        &self,
        request_url: &str,
        page_url: Option<&str>,
        resource_type: Option<&str>,
    ) -> bool {
        if request_url.is_empty() {
            return false;
        }
        let Some(host) = host_of(request_url) else {
            return false;
        };
        let page_host = page_url.and_then(host_of);
        let is_third_party = page_host
            .as_deref()
            .is_some_and(|ph| !is_first_party(&host, ph));
        let scheme = request_url
            .split_once("://")
            .map(|(s, _)| s.to_lowercase())
            .filter(|s| !s.is_empty());
        let snapshot = self
            .snapshot
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .clone();
        let indexed = indexed_candidates(&snapshot, &host);
        let any_literal = snapshot
            .generic
            .iter()
            .chain(indexed.iter())
            .any(|&i| snapshot.all[i].required_literal.is_some());
        let url_lower_storage;
        let url_lower: &str = if any_literal {
            url_lower_storage = request_url.to_lowercase();
            &url_lower_storage
        } else {
            ""
        };
        let mut excepted = false;
        let mut important_blocked = false;
        let mut eval = |idx: usize| {
            let rule = &snapshot.all[idx];
            if let Some(lit) = &rule.required_literal {
                if !url_lower.contains(lit.as_str()) {
                    return;
                }
            }
            if !applies_to(
                rule,
                page_host.as_deref(),
                resource_type,
                is_third_party,
                scheme.as_deref(),
            ) {
                return;
            }
            if !rule.regex.is_match(request_url.as_bytes()) {
                return;
            }
            if rule.important && !rule.is_exception {
                important_blocked = true;
            } else if rule.is_exception {
                excepted = true;
            }
        };
        for &idx in &snapshot.generic {
            eval(idx);
        }
        for &idx in &indexed {
            eval(idx);
        }
        excepted && !important_blocked
    }

    pub fn host_of(url: &str) -> Option<String> {
        host_of(url)
    }

    pub fn base_domain(host: &str) -> String {
        base_domain(host)
    }
}

fn indexed_candidates(snapshot: &Snapshot, host: &str) -> Vec<usize> {
    // Domain rules for the host itself and every parent suffix with at least
    // two labels (single-label suffixes are skipped, as in the original).
    let mut indexed: Vec<usize> = Vec::new();
    let mut cursor: &str = host;
    loop {
        if let Some(list) = snapshot.domain_index.get(cursor) {
            indexed.extend(list.iter().copied());
        }
        let Some(dot) = cursor.find('.') else { break };
        cursor = &cursor[dot + 1..];
        if !cursor.contains('.') {
            break;
        }
    }
    indexed
}

fn applies_to(
    rule: &Rule,
    page_host: Option<&str>,
    resource_type: Option<&str>,
    is_third_party: bool,
    scheme: Option<&str>,
) -> bool {
    if let Some(schemes) = &rule.schemes {
        match scheme {
            Some(s) if schemes.contains(s) => {}
            _ => return false,
        }
    }
    if !type_matches(rule.types.as_ref(), resource_type) {
        return false;
    }
    let Some(page_host) = page_host else {
        // Without page context we cannot evaluate page-scoped options.
        if rule.third_party.is_some() || rule.domains.is_some() || rule.excluded_domains.is_some() {
            return false;
        }
        return true;
    };
    if let Some(tp) = rule.third_party {
        if tp != is_third_party {
            return false;
        }
    }
    if let Some(domains) = &rule.domains {
        if !domains.iter().any(|d| domain_matches(page_host, d)) {
            return false;
        }
    }
    if let Some(excluded) = &rule.excluded_domains {
        if excluded.iter().any(|d| domain_matches(page_host, d)) {
            return false;
        }
    }
    true
}

fn domain_matches(host: &str, domain: &str) -> bool {
    host == domain || host.ends_with(&format!(".{domain}"))
}

fn is_first_party(request_host: &str, page_host: &str) -> bool {
    base_domain(request_host) == base_domain(page_host)
}

/// True if types (with possible negated entries) matches resource_type.
/// Mirrors EasyListParser.typeMatches in the Kotlin original.
pub fn type_matches(types: Option<&HashSet<String>>, resource_type: Option<&str>) -> bool {
    let Some(types) = types else { return true };
    // Unknown resource type must NOT satisfy a type-restricted rule.
    let Some(resource_type) = resource_type else {
        return false;
    };
    if types.contains(ALL_BUT_MARKER) {
        !types.contains(&format!("~{resource_type}"))
    } else {
        types.contains(resource_type)
    }
}

/// Extracts the lowercase host from a URL with an authority, or None.
pub fn host_of(url: &str) -> Option<String> {
    let scheme_end = url.find("://")?;
    let start = scheme_end + 3;
    let mut authority_start = start;
    let authority_end = ['/', '?', '#']
        .iter()
        .filter_map(|c| url[start..].find(*c).map(|i| start + i))
        .min()
        .unwrap_or(url.len());
    if let Some(at_rel) = url[start..].find('@') {
        let at = start + at_rel;
        if at < authority_end {
            authority_start = at + 1;
        }
    }
    if authority_end <= authority_start {
        return None;
    }
    let authority = &url[authority_start..authority_end];
    if let Some(rest) = authority.strip_prefix('[') {
        let close = rest.find(']')?;
        return Some(rest[..close].to_lowercase());
    }
    let host = authority.split(':').next().unwrap_or("");
    if host.is_empty() {
        None
    } else {
        Some(host.to_lowercase())
    }
}

/// Approximates the registrable domain (eTLD+1) without a full public suffix
/// list, mirroring the Kotlin original (including its suffix tables).
pub fn base_domain(host: &str) -> String {
    let normalized = host.to_lowercase().trim_end_matches('.').to_string();
    let parts: Vec<&str> = normalized.split('.').filter(|p| !p.is_empty()).collect();
    if parts.len() <= 2 {
        return parts.join(".");
    }
    if parts.len() == 4 && parts.iter().all(|p| p.chars().all(|c| c.is_numeric())) {
        return parts.join(".");
    }
    let last_two = format!("{}.{}", parts[parts.len() - 2], parts[parts.len() - 1]);
    if TWO_LEVEL_SUFFIXES.contains(&last_two.as_str())
        || THREE_PART_SUFFIXES.contains(&last_two.as_str())
    {
        parts[parts.len() - 3..].join(".")
    } else {
        last_two
    }
}

const TWO_LEVEL_SUFFIXES: &[&str] = &[
    "co.uk", "org.uk", "ac.uk", "gov.uk", "com.au", "net.au", "org.au", "co.jp", "or.jp", "ne.jp",
    "com.br", "com.mx", "com.ar", "co.za", "co.nz", "co.in", "com.hk", "com.tw", "com.cn", "co.kr",
    "com.tr", "co.il", "co.id", "com.sg", "com.ph", "co.th", "com.vn", "com.ua", "com.pl",
    "com.eg", "co.ke", "com.ng", "com.pk", "com.bd", "co.tz", "co.ug", "com.my",
];

/// Hosting/platform suffixes where the registrable domain has three parts.
const THREE_PART_SUFFIXES: &[&str] = &[
    "github.io",
    "gitlab.io",
    "pages.dev",
    "netlify.app",
    "vercel.app",
    "web.app",
    "firebaseapp.com",
    "appspot.com",
    "herokuapp.com",
    "azurewebsites.net",
    "windows.net",
];
#[cfg(test)]
mod tests {
    use super::*;

    fn rule(pattern: &str) -> Rule {
        Rule::new(
            pattern, false, false, None, None, None, None, None, "test", None,
        )
        .expect("test pattern compiles")
    }

    #[test]
    fn translator_drops_unsupported_escapes() {
        assert_eq!(translate_java_pattern(r"ads\%banner"), "ads%banner");
        assert_eq!(translate_java_pattern(r"a\-b"), "a-b");
        assert_eq!(translate_java_pattern(r"[a\-z]"), r"[a\-z]");
        assert_eq!(translate_java_pattern(r"a\.b"), r"a\.b");
    }

    #[test]
    fn required_literal_respects_quantifiers_and_alternation() {
        // ab?def: "abdef" is NOT required (matches "adef"), "def" is.
        assert_eq!(required_literal("ab?def").as_deref(), Some("def"));
        // Top-level alternation: no single literal is required by both branches.
        assert_eq!(required_literal("abc|xyz"), None);
        // Escaped dots are literals: the whole host is one required run.
        assert_eq!(
            required_literal(r"ads\.example\.com").as_deref(),
            Some("ads.example.com")
        );
        // Unescaped dots are wildcards: only the longest segment is required.
        assert_eq!(
            required_literal("ads.example.com").as_deref(),
            Some("example")
        );
    }

    #[test]
    fn exception_rules_win_and_report() {
        let parsed = crate::parser::parse("||etahub.com^\n@@||etahub.com/events\n", "t");
        let matcher = AdblockMatcher::new();
        matcher.add_rules(parsed.rules);
        let page = Some("https://www.pornhub.com/");
        assert!(!matcher.is_blocked("https://etahub.com/events?x=1", page, None));
        assert!(matcher.is_excepted("https://etahub.com/events?x=1", page, None));
        assert!(matcher.is_blocked("https://etahub.com/other", page, None));
        assert!(!matcher.is_excepted("https://etahub.com/other", page, None));
    }

    #[test]
    fn cache_evicts_after_limit() {
        let matcher = AdblockMatcher::new();
        matcher.add_rules(vec![rule("||ads.example.com^")]);
        for i in 0..(MAX_CACHE_ENTRIES + 10) {
            assert!(matcher.is_blocked(
                &format!("https://ads.example.com/{i}"),
                Some("https://site/"),
                Some("script")
            ));
        }
        assert_eq!(matcher.rule_count(), 1);
    }
}
