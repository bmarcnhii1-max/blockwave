//! Characterization tests for the cosmetic port, recorded from the Kotlin
//! CosmeticParser/CosmeticRules via the JVM harness.

use adblock_matcher::cosmetic;
use std::collections::HashMap;

fn b64_decode(input: &str) -> Vec<u8> {
    fn val(c: u8) -> Option<u32> {
        match c {
            b'A'..=b'Z' => Some((c - b'A') as u32),
            b'a'..=b'z' => Some((c - b'a' + 26) as u32),
            b'0'..=b'9' => Some((c - b'0' + 52) as u32),
            b'+' => Some(62),
            b'/' => Some(63),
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

#[test]
fn recorded_cosmetic_cases() {
    let corpus = include_str!("cosmetic_cases.txt");
    let expected = include_str!("expected_cosmetic.txt");

    let mut expected_counts: HashMap<String, usize> = HashMap::new();
    let mut expected_selectors: HashMap<(String, usize), Vec<String>> = HashMap::new();
    for line in expected.lines() {
        if line.is_empty() {
            continue;
        }
        let f: Vec<&str> = line.split('|').collect();
        if f[0] == "COUNTS" {
            expected_counts.insert(f[1].to_string(), f[2].parse().expect("skipped count"));
            continue;
        }
        let qi: usize = f[1].parse().expect("query index");
        if let Some(count) = f[2].strip_prefix("count=") {
            let n: usize = count.parse().expect("selector count");
            expected_selectors.insert((f[0].to_string(), qi), Vec::with_capacity(n));
        } else {
            let decoded = String::from_utf8_lossy(&b64_decode(f[2])).into_owned();
            expected_selectors
                .entry((f[0].to_string(), qi))
                .or_default()
                .push(decoded);
        }
    }

    let mut scenario = String::new();
    let mut list_lines: Vec<String> = Vec::new();
    let mut queries: Vec<String> = Vec::new();
    let mut checked = 0usize;

    let flush = |scenario: &str, list_lines: &[String], queries: &[String]| -> usize {
        if scenario.is_empty() {
            return 0;
        }
        let text = list_lines.join(
            "
",
        );
        let parsed = cosmetic::parse(&text);
        assert_eq!(
            parsed.skipped_unsafe, expected_counts[scenario],
            "skipped_unsafe mismatch for scenario {scenario}"
        );
        for (qi, url) in queries.iter().enumerate() {
            let got = parsed.rules.selectors_for(url);
            let want = &expected_selectors[&(scenario.to_string(), qi)];
            assert_eq!(&got, want, "scenario {scenario} query {qi} url={url}");
        }
        queries.len()
    };

    for raw in corpus.lines() {
        let line = raw.trim_end();
        if let Some(rest) = line.strip_prefix("=== ") {
            checked += flush(&scenario, &list_lines, &queries);
            scenario = rest.trim().to_string();
            list_lines.clear();
            queries.clear();
        } else if let Some(rest) = line.strip_prefix("U ") {
            queries.push(rest.to_string());
        } else {
            list_lines.push(line.to_string());
        }
    }
    checked += flush(&scenario, &list_lines, &queries);

    assert_eq!(checked, expected_selectors.len(), "query count mismatch");
    assert!(checked >= 12, "expected at least 12 queries, got {checked}");
}
