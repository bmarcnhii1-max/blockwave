//! JNI bindings for the Kotlin NativeAdblockMatcher wrapper.
//! Handle-based: nativeCreate returns a pointer to a boxed AdblockMatcher.

use crate::AdblockMatcher;
use jni::objects::{JObject, JString};
use jni::sys::{jboolean, jint, jlong, jobject, jsize, jstring};
use jni::JNIEnv;
use std::ptr;

fn matcher_from(handle: jlong) -> Option<&'static AdblockMatcher> {
    if handle == 0 {
        None
    } else {
        // SAFETY: handle originates from nativeCreate's Box::into_raw and is
        // released exactly once by nativeDestroy. Callers must not use a
        // handle after destroy (Kotlin wrapper nulls it out on close).
        Some(unsafe { &*(handle as *const AdblockMatcher) })
    }
}

fn get_string(env: &mut JNIEnv, s: &JString) -> Option<String> {
    if s.is_null() {
        None
    } else {
        env.get_string(s).ok().map(|v| v.into())
    }
}

fn int_array(env: &mut JNIEnv, values: &[usize]) -> jobject {
    let ints: Vec<i32> = values
        .iter()
        .map(|v| (*v).min(i32::MAX as usize) as i32)
        .collect();
    match env.new_int_array(ints.len() as jsize) {
        Ok(array) => {
            let _ = env.set_int_array_region(&array, 0, &ints);
            array.into_raw()
        }
        Err(_) => ptr::null_mut(),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_acr_browser_lightning_adblock_easylist_NativeAdblockMatcher_nativeCreate(
    _env: JNIEnv,
    _this: JObject,
) -> jlong {
    Box::into_raw(Box::new(AdblockMatcher::new())) as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_acr_browser_lightning_adblock_easylist_NativeAdblockMatcher_nativeDestroy(
    _env: JNIEnv,
    _this: JObject,
    handle: jlong,
) {
    if handle != 0 {
        // SAFETY: see matcher_from.
        unsafe {
            drop(Box::from_raw(handle as *mut AdblockMatcher));
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_acr_browser_lightning_adblock_easylist_NativeAdblockMatcher_nativeClear(
    _env: JNIEnv,
    _this: JObject,
    handle: jlong,
) {
    if let Some(matcher) = matcher_from(handle) {
        matcher.clear();
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_acr_browser_lightning_adblock_easylist_NativeAdblockMatcher_nativeRuleCount(
    _env: JNIEnv,
    _this: JObject,
    handle: jlong,
) -> jint {
    matcher_from(handle).map_or(0, |m| m.rule_count().min(i32::MAX as usize) as jint)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_acr_browser_lightning_adblock_easylist_NativeAdblockMatcher_nativeIsBlocked(
    mut env: JNIEnv,
    _this: JObject,
    handle: jlong,
    request_url: JString,
    page_url: JString,
    resource_type: JString,
) -> jboolean {
    let result = (|| -> Option<bool> {
        let matcher = matcher_from(handle)?;
        let request = get_string(&mut env, &request_url)?;
        let page = get_string(&mut env, &page_url);
        let rtype = get_string(&mut env, &resource_type);
        Some(matcher.is_blocked(&request, page.as_deref(), rtype.as_deref()))
    })()
    .unwrap_or(false);
    result as jboolean
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_acr_browser_lightning_adblock_easylist_NativeAdblockMatcher_nativeIsExcepted(
    mut env: JNIEnv,
    _this: JObject,
    handle: jlong,
    request_url: JString,
    page_url: JString,
    resource_type: JString,
) -> jboolean {
    let result = (|| -> Option<bool> {
        let matcher = matcher_from(handle)?;
        let request = get_string(&mut env, &request_url)?;
        let page = get_string(&mut env, &page_url);
        let rtype = get_string(&mut env, &resource_type);
        Some(matcher.is_excepted(&request, page.as_deref(), rtype.as_deref()))
    })()
    .unwrap_or(false);
    result as jboolean
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_acr_browser_lightning_adblock_easylist_NativeAdblockMatcher_nativeHostOf(
    mut env: JNIEnv,
    _this: JObject,
    url: JString,
) -> jstring {
    let result = get_string(&mut env, &url).and_then(|u| crate::host_of(&u));
    match result {
        Some(host) => env
            .new_string(host)
            .map_or(ptr::null_mut(), |s| s.into_raw()),
        None => ptr::null_mut(),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_acr_browser_lightning_adblock_easylist_NativeAdblockMatcher_nativeBaseDomain(
    mut env: JNIEnv,
    _this: JObject,
    host: JString,
) -> jstring {
    let text = get_string(&mut env, &host).unwrap_or_default();
    let result = crate::base_domain(&text);
    env.new_string(result)
        .map_or(ptr::null_mut(), |s| s.into_raw())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_acr_browser_lightning_adblock_easylist_NativeAdblockMatcher_nativeAddRulesFromText(
    mut env: JNIEnv,
    _this: JObject,
    handle: jlong,
    text: JString,
    list_id: JString,
) -> jobject {
    let result = (|| -> Option<(usize, usize, usize)> {
        let matcher = matcher_from(handle)?;
        let text = get_string(&mut env, &text)?;
        let list_id = get_string(&mut env, &list_id).unwrap_or_default();
        Some(matcher.add_rules_from_text_detailed(&text, &list_id))
    })()
    .unwrap_or((0, 0, 0));
    int_array(&mut env, &[result.0, result.1, result.2])
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_acr_browser_lightning_adblock_easylist_NativeAdblockMatcher_nativeAddCosmeticsFromText(
    mut env: JNIEnv,
    _this: JObject,
    handle: jlong,
    text: JString,
) -> jobject {
    let result = (|| -> Option<(usize, usize)> {
        let matcher = matcher_from(handle)?;
        let text = get_string(&mut env, &text)?;
        Some(matcher.add_cosmetics_from_text_detailed(&text))
    })()
    .unwrap_or((0, 0));
    int_array(&mut env, &[result.0, result.1])
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_acr_browser_lightning_adblock_easylist_NativeAdblockMatcher_nativeCosmeticChunks(
    mut env: JNIEnv,
    _this: JObject,
    handle: jlong,
    page_url: JString,
    max_chunk_chars: jint,
) -> jobject {
    let chunks: Vec<String> = (|| -> Option<Vec<String>> {
        let matcher = matcher_from(handle)?;
        let page = get_string(&mut env, &page_url)?;
        let max = if max_chunk_chars <= 0 {
            128_000usize
        } else {
            max_chunk_chars as usize
        };
        Some(matcher.cosmetic_css_chunks(&page, max))
    })()
    .unwrap_or_default();
    match env.new_object_array(
        chunks.len() as jsize,
        "java/lang/String",
        JString::default(),
    ) {
        Ok(array) => {
            for (i, chunk) in chunks.iter().enumerate() {
                match env.new_string(chunk) {
                    Ok(s) => {
                        let _ = env.set_object_array_element(&array, i as jsize, s);
                    }
                    Err(_) => break,
                }
            }
            array.into_raw()
        }
        Err(_) => ptr::null_mut(),
    }
}
