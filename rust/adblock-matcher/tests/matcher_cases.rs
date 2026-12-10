//! Characterization tests: cases.txt scenarios were recorded from the Kotlin
//! AdblockMatcher (via the JVM harness in matcher-harness/Main.kt):
//! - tests/cases.txt    - rule lines (EasyList syntax) + queries
//! - tests/rules.txt    - compiled rules as recorded from the Kotlin parser
//!   (base64 fields), so this unit tests matcher-only semantics
//! - tests/expected.txt - expected outputs recorded from the Kotlin original

use adblock_matcher::{base_domain, host_of, AdblockMatcher, Rule};
use std::collections::{HashMap, HashSet};

fn b64_decode(input: &str) -> Vec<u8> {
    fn val(c: u8) -> Option<u32> {
        match c {
            b'A'..=b'Z' => Some((c - b'A') as u32),
            b'a'..=b'z' => Some((c - b'a' + 26) as u32),
            b'0'..=b'9' => Some((c - b'0' + 52) as u32),
            b'+' => Some(62),
            b'/' => Some(63),
            b'=' => None,
            _ => None,
        }
    }
    let mut out = Vec::new();
    let mut acc: u32 = 0;
    let mut nbits = 0;
    for &c in input.as_bytes() {
        if c == b'=' {
            break;
        }
        let Some(v) = val(c) else { continue };
        acc = (acc << 6) | v;
        nbits += 6;
        if nbits >= 8 {
            nbits -= 8;
            out.push((acc >> nbits) as u8);
        }
    }
    out
}

fn b64_string(field: &str) -> String {
    String::from_utf8_lossy(&b64_decode(field)).into_owned()
}

fn parse_set(field: &str) -> Option<HashSet<String>> {
    let s = b64_string(field);
    if s.is_empty() {
        None
    } else {
        Some(s.split(',').map(|x| x.to_string()).collect())
    }
}

fn load_rules() -> HashMap<String, Vec<Rule>> {
    let text = include_str!("rules.txt");
    let mut by_scenario: HashMap<String, Vec<(usize, Rule)>> = HashMap::new();
    for line in text.lines() {
        if line.is_empty() {
            continue;
        }
        let f: Vec<&str> = line.split('|').collect();
        assert_eq!(f.len(), 12, "bad RULEDATA line: {line}");
        assert_eq!(f[0], "RULEDATA");
        let idx: usize = f[2].parse().expect("rule index");
        let third_party = match f[9] {
            "-" => None,
            "1" => Some(true),
            "0" => Some(false),
            other => panic!("bad third-party flag {other}"),
        };
        let rule = Rule::new(
            &b64_string(f[3]),
            f[4] == "true",
            f[5] == "true",
            parse_set(f[6]),
            parse_set(f[7]),
            parse_set(f[8]),
            third_party,
            {
                let a = b64_string(f[10]);
                if a.is_empty() {
                    None
                } else {
                    Some(a)
                }
            },
            "recorded",
            parse_set(f[11]),
        )
        .expect("recorded pattern compiles");
        by_scenario
            .entry(f[1].to_string())
            .or_default()
            .push((idx, rule));
    }
    by_scenario
        .into_iter()
        .map(|(scenario, mut rules)| {
            rules.sort_by_key(|(idx, _)| *idx);
            (scenario, rules.into_iter().map(|(_, r)| r).collect())
        })
        .collect()
}

#[test]
fn recorded_matcher_cases() {
    let cases = include_str!("cases.txt");
    let expected = include_str!("expected.txt");
    let rules_by_scenario = load_rules();

    let mut expected_map: HashMap<(String, usize), String> = HashMap::new();
    for line in expected.lines() {
        if line.is_empty() {
            continue;
        }
        let f: Vec<&str> = line.split('|').collect();
        if f[0] == "HOST" || f[0] == "BASE" {
            continue;
        }
        assert_eq!(f.len(), 3, "bad expected line: {line}");
        let idx: usize = f[1].parse().expect("expected index");
        expected_map.insert((f[0].to_string(), idx), f[2].to_string());
    }

    let mut matcher = AdblockMatcher::new();
    let mut scenario = String::new();
    let mut qi = 0usize;
    let mut checked = 0usize;
    for raw in cases.lines() {
        let line = raw.trim_end();
        if let Some(rest) = line.strip_prefix("RULES ") {
            scenario = rest.trim().to_string();
            matcher = AdblockMatcher::new();
            if let Some(rules) = rules_by_scenario.get(&scenario) {
                matcher.add_rules(rules.clone());
            }
            qi = 0;
        } else if let Some(qrest) = line.strip_prefix("Q ") {
            let p: Vec<&str> = qrest.split(' ').collect();
            let url = p[0];
            let page = p.get(1).filter(|s| **s != "-").copied();
            let rtype = p.get(2).filter(|s| **s != "-").copied();
            let got = matcher.is_blocked(url, page, rtype);
            let want_key = (scenario.clone(), qi);
            let want = expected_map
                .get(&want_key)
                .unwrap_or_else(|| panic!("no expected output for {want_key:?}"));
            assert_eq!(
                got.to_string(),
                *want,
                "scenario {scenario} query {qi}: url={url} page={page:?} type={rtype:?}"
            );
            qi += 1;
            checked += 1;
        }
    }
    assert_eq!(checked, expected_map.len(), "query count mismatch");
    assert!(
        checked >= 40,
        "expected at least 40 recorded queries, got {checked}"
    );
}

#[test]
fn recorded_host_and_base_cases() {
    let expected = include_str!("expected.txt");
    let mut checked = 0usize;
    for line in expected.lines() {
        let f: Vec<&str> = line.split('|').collect();
        match f.first().copied() {
            Some("HOST") => {
                let want = if f[2] == "null" {
                    None
                } else {
                    Some(f[2].to_string())
                };
                assert_eq!(host_of(f[1]), want, "HOST {}", f[1]);
                checked += 1;
            }
            Some("BASE") => {
                assert_eq!(base_domain(f[1]), f[2], "BASE {}", f[1]);
                checked += 1;
            }
            _ => {}
        }
    }
    assert!(
        checked >= 10,
        "expected at least 10 HOST/BASE cases, got {checked}"
    );
}
