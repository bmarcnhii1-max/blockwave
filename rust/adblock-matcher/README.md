# adblock-matcher (Rust)

Rust port of BlockWave's Kotlin `AdblockMatcher` — EasyList network-rule
matching. End state: **bindings**. The Kotlin API stays stable
(`NativeAdblockMatcher` in the app), this crate is the permanent native
implementation behind JNI.

## Verification

Characterization cases were recorded from the Kotlin original with a JVM
harness (matcher + parser compiled standalone):

- `tests/cases.txt` — scenarios: EasyList rule lines + queries
- `tests/rules.txt` — compiled rules as recorded from the Kotlin parser
  (base64 fields), keeping this unit matcher-only
- `tests/expected.txt` — expected outputs recorded from the Kotlin matcher

`cargo test` replays all 65 queries plus HOST/BASE cases against the Rust
port. Measured (15k rules, 20k queries, this machine): Kotlin 5008 ms,
Rust naive port 23847 ms, Rust with literal prefilter 1222 ms. The
prefilter (longest required literal substring per rule) is a pure
optimization — recorded cases still pass unchanged.

## Build

Host tests:

    cargo test

Android (per ABI, needs the NDK and rustup targets):

    cargo build --release --features jni --target aarch64-linux-android
    cargo build --release --features jni --target armv7-linux-androideabi
    cargo build --release --features jni --target x86_64-linux-android

On Windows, point the linker at the NDK clang, e.g.
`CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=<ndk>/toolchains/llvm/prebuilt/windows-x86_64/bin/aarch64-linux-android26-clang.cmd`.

## Integration

Wired into the app behind the "Native (Rust) adblock core" preference
(default on): `EasyListAdBlocker` builds a `NativeAdblockMatcher` per load
(parser + matcher + cosmetics all in Rust via JNI), swaps it in atomically
after a successful load, and falls back to the Kotlin matcher if the native
library fails to load. Gecko uses the same matcher through the `RuleMatcher`
interface. Per-ABI stripped `libadblock_matcher.so` files live in
`app/src/main/jniLibs/<abi>/`; rebuild them with the commands above, strip
with the NDK `llvm-strip`, and copy them over. On-device validation
(adblock-tester.com) is still recommended before removing the Kotlin
fallback path.

## Known dialect differences

- Patterns compile with the Rust `regex` crate (bytes regex, ASCII
  case-insensitive). Kotlin `Regex.escape` output uses quoted literals
  (backslash-Q…E) and liberally escaped punctuation; `translate_java_pattern`
  rewrites both into Rust dialect.
- `base_domain` keeps the original's suffix-table approximation (no full
  public-suffix list), bug-compatible with the Kotlin original.
