use adblock_matcher::{AdblockMatcher, Rule};
use std::time::Instant;

fn main() {
    let matcher = AdblockMatcher::new();
    let mut rules = Vec::new();
    for i in 0..10000 {
        let pattern =
            format!(r"^[a-zA-Z][a-zA-Z0-9+.\-]*:(?://)?([^/]*\.)?ads{i}\.example\.com(:|/|\?|#|$)");
        rules.push(
            Rule::new(
                &pattern,
                false,
                false,
                None,
                None,
                None,
                None,
                Some(format!("ads{i}.example.com")),
                "bench",
                None,
            )
            .expect("bench pattern compiles"),
        );
    }
    for i in 0..5000 {
        rules.push(
            Rule::new(
                &format!("ads{i}/banner"),
                false,
                false,
                None,
                None,
                None,
                None,
                None,
                "bench",
                None,
            )
            .expect("bench pattern compiles"),
        );
    }
    let t0 = Instant::now();
    matcher.add_rules(rules);
    let t1 = Instant::now();
    let mut hits = 0u32;
    for i in 0..10000 {
        let url = format!("https://ads{}.example.com/banner{i}.js", i % 10000);
        if matcher.is_blocked(&url, Some("https://news.site/"), Some("script")) {
            hits += 1;
        }
        let miss = format!("https://cdn.example.org/js/app{i}.js");
        if matcher.is_blocked(&miss, Some("https://news.site/"), Some("script")) {
            hits += 1;
        }
    }
    let t2 = Instant::now();
    println!("load_rules_ms={}", (t1 - t0).as_millis());
    println!("queries_ms={}", (t2 - t1).as_millis());
    println!("hits={hits}");
}
