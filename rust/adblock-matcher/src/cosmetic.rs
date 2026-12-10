//! Rust port of CosmeticParser + CosmeticRules (Kotlin): cosmetic
//! element-hiding rules (## / #@#) with the same conservative selector
//! safety policy and per-selector domain exclusions.

use crate::host_of;
use std::collections::{HashMap, HashSet};

/// Cosmetic rules extracted from filter list texts.
#[derive(Clone, Debug, Default)]
pub struct CosmeticRules {
    pub general_selectors: Vec<String>,
    /// (domain, selectors) in first-seen order, mirroring LinkedHashMap.
    pub domain_selectors: Vec<(String, Vec<String>)>,
    pub domain_exceptions: HashMap<String, HashSet<String>>,
    /// selector -> domains where that selector must not apply (~domain##).
    pub selector_excluded_domains: HashMap<String, HashSet<String>>,
    /// Legacy global exclusions (all general selectors); parser no longer
    /// produces these, kept for API parity with the Kotlin data class.
    pub excluded_domains: HashSet<String>,
}

impl CosmeticRules {
    pub fn selectors_for(&self, page_url: &str) -> Vec<String> {
        let Some(host) = host_of(page_url) else {
            return Vec::new();
        };
        let mut seen: HashSet<String> = HashSet::new();
        let mut out: Vec<String> = Vec::new();
        let mut push = |sel: &str, out: &mut Vec<String>| {
            if seen.insert(sel.to_string()) {
                out.push(sel.to_string());
            }
        };
        for (domain, list) in &self.domain_selectors {
            if domain_matches(&host, domain) {
                for sel in list {
                    if !self.is_excluded_for(&host, sel) {
                        push(sel, &mut out);
                    }
                }
            }
        }
        let globally_excluded = self
            .excluded_domains
            .iter()
            .any(|d| domain_matches(&host, d));
        for sel in &self.general_selectors {
            if globally_excluded || self.is_excluded_for(&host, sel) {
                continue;
            }
            push(sel, &mut out);
        }
        let mut to_remove: HashSet<String> = HashSet::new();
        for (domain, exceptions) in &self.domain_exceptions {
            if domain_matches(&host, domain) {
                to_remove.extend(exceptions.iter().cloned());
            }
        }
        out.retain(|s| !to_remove.contains(s));
        out
    }

    pub fn css_for(&self, page_url: &str) -> Option<String> {
        let selectors = self.selectors_for(page_url);
        if selectors.is_empty() {
            return None;
        }
        // Rules are concatenated WITHOUT separators (see Kotlin CosmeticRules).
        Some(
            selectors
                .iter()
                .map(|s| format!("{s}{{display:none!important}}"))
                .collect(),
        )
    }

    pub fn total_selectors(&self) -> usize {
        self.general_selectors.len()
            + self
                .domain_selectors
                .iter()
                .map(|(_, list)| list.len())
                .sum::<usize>()
    }

    fn is_excluded_for(&self, host: &str, selector: &str) -> bool {
        self.selector_excluded_domains
            .get(selector)
            .is_some_and(|domains| domains.iter().any(|d| domain_matches(host, d)))
    }

    /// Merges another parsed set into this one (used when loading multiple
    /// lists into one matcher, mirroring EasyListAdBlocker).
    pub fn merge(&mut self, other: CosmeticRules) {
        for sel in other.general_selectors {
            if !self.general_selectors.contains(&sel) {
                self.general_selectors.push(sel);
            }
        }
        for (domain, selectors) in other.domain_selectors {
            match self.domain_selectors.iter_mut().find(|(d, _)| *d == domain) {
                Some((_, list)) => list.extend(selectors),
                None => self.domain_selectors.push((domain, selectors)),
            }
        }
        for (domain, exceptions) in other.domain_exceptions {
            self.domain_exceptions
                .entry(domain)
                .or_default()
                .extend(exceptions);
        }
        for (selector, domains) in other.selector_excluded_domains {
            self.selector_excluded_domains
                .entry(selector)
                .or_default()
                .extend(domains);
        }
        self.excluded_domains.extend(other.excluded_domains);
    }
}

fn domain_matches(host: &str, domain: &str) -> bool {
    host == domain || host.ends_with(&format!(".{domain}"))
}

/// Result of parsing cosmetic rules from a filter list text.
pub struct ParsedCosmetics {
    pub rules: CosmeticRules,
    pub skipped_unsafe: usize,
}

pub fn parse(text: &str) -> ParsedCosmetics {
    parse_lines(text.lines())
}

pub fn parse_lines<'a>(lines: impl Iterator<Item = &'a str>) -> ParsedCosmetics {
    let mut general: Vec<String> = Vec::new();
    let mut domain: Vec<(String, Vec<String>)> = Vec::new();
    let mut exceptions: HashMap<String, HashSet<String>> = HashMap::new();
    let mut excluded_by_selector: HashMap<String, HashSet<String>> = HashMap::new();
    let mut skipped_unsafe = 0usize;

    let push_domain =
        |domain_map: &mut Vec<(String, Vec<String>)>, d: &str, sel: &str| match domain_map
            .iter_mut()
            .find(|(dom, _)| dom == d)
        {
            Some((_, list)) => list.push(sel.to_string()),
            None => domain_map.push((d.to_string(), vec![sel.to_string()])),
        };

    for raw_line in lines {
        let line = raw_line.trim();
        if line.is_empty() || line.starts_with('!') || line.starts_with('[') {
            continue;
        }
        let is_exception_rule = line.contains("#@#");
        let is_hiding_rule = !is_exception_rule && line.contains("##");
        let is_procedural = line.contains("#?#") || line.contains("#$#") || line.contains("#@$#");
        if is_procedural {
            continue;
        }
        if !is_exception_rule && !is_hiding_rule {
            continue;
        }

        let delimiter = if is_exception_rule { "#@#" } else { "##" };
        let Some(split_at) = line.find(delimiter) else {
            continue;
        };
        let domains_part = &line[..split_at];
        let selector = line[split_at + delimiter.len()..].trim();
        if selector.is_empty() || !is_safe_selector(selector) {
            skipped_unsafe += 1;
            continue;
        }

        let domains: Vec<String> = domains_part
            .split(',')
            .map(|s| s.trim().to_lowercase())
            .filter(|s| !s.is_empty())
            .collect();

        if domains.is_empty() {
            if !is_exception_rule && !general.iter().any(|s| s == selector) {
                general.push(selector.to_string());
            }
            continue;
        }

        let mut has_includes = false;
        for d in &domains {
            match d.as_str() {
                "*" => {
                    if !is_exception_rule && !general.iter().any(|s| s == selector) {
                        general.push(selector.to_string());
                    }
                    has_includes = true;
                }
                _ if d.starts_with('~') => {
                    let excluded_domain = &d[1..];
                    if excluded_domain.is_empty() || excluded_domain.contains('*') {
                        skipped_unsafe += 1;
                        continue;
                    }
                    if !is_exception_rule {
                        excluded_by_selector
                            .entry(selector.to_string())
                            .or_default()
                            .insert(excluded_domain.to_string());
                    } else {
                        exceptions
                            .entry(excluded_domain.to_string())
                            .or_default()
                            .insert(selector.to_string());
                    }
                }
                _ if d.contains('*') => {
                    skipped_unsafe += 1;
                }
                _ => {
                    has_includes = true;
                    if is_exception_rule {
                        exceptions
                            .entry(d.clone())
                            .or_default()
                            .insert(selector.to_string());
                    } else {
                        push_domain(&mut domain, d, selector);
                    }
                }
            }
        }
        if !is_exception_rule
            && !has_includes
            && domains.iter().all(|d| d.starts_with('~'))
            && !general.iter().any(|s| s == selector)
        {
            general.push(selector.to_string());
        }
    }

    ParsedCosmetics {
        rules: CosmeticRules {
            general_selectors: general,
            domain_selectors: domain,
            domain_exceptions: exceptions,
            selector_excluded_domains: excluded_by_selector,
            excluded_domains: HashSet::new(),
        },
        skipped_unsafe,
    }
}

fn is_safe_selector(selector: &str) -> bool {
    if selector.contains('{')
        || selector.contains('}')
        || selector.contains('<')
        || selector.contains('>')
        || selector.contains('\\')
        || selector.contains("/*")
        || selector.contains("*/")
        || selector.contains(';')
    {
        return false;
    }
    let lower = selector.to_lowercase();
    !(lower.contains("url(")
        || lower.contains("expression(")
        || lower.contains("javascript:")
        || lower.contains("@import"))
}
