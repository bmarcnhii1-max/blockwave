//! Characterization tests for the EasyList parser port: scenarios and
//! expected outputs recorded from the Kotlin EasyListParser + AdblockMatcher
//! via the JVM harness (see matcher_cases.rs for the recording setup).

use adblock_matcher::parser;
use adblock_matcher::AdblockMatcher;
use std::collections::HashMap;

#[test]
fn recorded_parser_cases() {
    let corpus = include_str!("parser_cases.txt");
    let expected = include_str!("expected_parser.txt");

    let mut expected_map: HashMap<(String, usize), String> = HashMap::new();
    let mut expected_counts: HashMap<String, (usize, usize, usize)> = HashMap::new();
    for line in expected.lines() {
        if line.is_empty() {
            continue;
        }
        let f: Vec<&str> = line.split('|').collect();
        if f[0] == "COUNTS" {
            expected_counts.insert(
                f[1].to_string(),
                (
                    f[2].parse().expect("rules count"),
                    f[3].parse().expect("skipped cosmetic"),
                    f[4].parse().expect("skipped unsupported"),
                ),
            );
        } else {
            let idx: usize = f[1].parse().expect("query index");
            expected_map.insert((f[0].to_string(), idx), f[2].to_string());
        }
    }

    let mut scenario = String::new();
    let mut list_lines: Vec<String> = Vec::new();
    let mut checked_queries = 0usize;
    let mut checked_scenarios = 0usize;

    let flush = |scenario: &str,
                 list_lines: &[String],
                 queries: &[(String, Option<String>, Option<String>)]|
     -> usize {
        if scenario.is_empty() {
            return 0;
        }
        let text = list_lines.join(
            "
",
        );
        let parsed = parser::parse(&text, scenario);
        let counts = expected_counts
            .get(scenario)
            .unwrap_or_else(|| panic!("no COUNTS for scenario {scenario}"));
        assert_eq!(
            (
                parsed.rules.len(),
                parsed.skipped_cosmetic,
                parsed.skipped_unsupported
            ),
            *counts,
            "counts mismatch for scenario {scenario}"
        );
        let matcher = AdblockMatcher::new();
        matcher.add_rules(parsed.rules);
        for (qi, (url, page, rtype)) in queries.iter().enumerate() {
            let got = matcher.is_blocked(url, page.as_deref(), rtype.as_deref());
            let want = expected_map
                .get(&(scenario.to_string(), qi))
                .unwrap_or_else(|| panic!("no expected output for {scenario}|{qi}"));
            assert_eq!(
                got.to_string(),
                *want,
                "scenario {scenario} query {qi}: url={url}"
            );
        }
        queries.len()
    };

    let mut queries: Vec<(String, Option<String>, Option<String>)> = Vec::new();
    for raw in corpus.lines() {
        let line = raw.trim_end();
        if let Some(rest) = line.strip_prefix("=== ") {
            checked_queries += flush(&scenario, &list_lines, &queries);
            if !scenario.is_empty() {
                checked_scenarios += 1;
            }
            scenario = rest.trim().to_string();
            list_lines.clear();
            queries.clear();
        } else if let Some(rest) = line.strip_prefix("Q ") {
            let p: Vec<&str> = rest.split(' ').collect();
            queries.push((
                p[0].to_string(),
                p.get(1).filter(|s| **s != "-").map(|s| s.to_string()),
                p.get(2).filter(|s| **s != "-").map(|s| s.to_string()),
            ));
        } else {
            list_lines.push(line.to_string());
        }
    }
    checked_queries += flush(&scenario, &list_lines, &queries);
    if !scenario.is_empty() {
        checked_scenarios += 1;
    }

    assert_eq!(checked_queries, expected_map.len(), "query count mismatch");
    assert_eq!(
        checked_scenarios,
        expected_counts.len(),
        "scenario count mismatch"
    );
    assert!(
        checked_queries >= 40,
        "expected >=40 queries, got {checked_queries}"
    );
}
