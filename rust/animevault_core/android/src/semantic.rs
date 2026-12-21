use jni::{
    objects::{JClass, JFloatArray, JString},
    sys::{jfloat, jlongArray},
    JNIEnv,
};
use std::sync::Mutex;
use tokenizers::Tokenizer;

static TOKENIZER: Mutex<Option<Tokenizer>> = Mutex::new(None);

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_DiscoveryNative_tokens(
    mut env: JNIEnv,
    _: JClass,
    path: JString,
    text: JString,
) -> jlongArray {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let path: String = env.get_string(&path).ok()?.into();
        let text: String = env.get_string(&text).ok()?.into();
        let mut handle = TOKENIZER.lock().ok()?;
        if path.is_empty() {
            *handle = None;
            INDEX.lock().ok()?.clear();
            return Some(env.new_long_array(0).ok()?.into_raw());
        }
        if handle.is_none() {
            *handle = Some(Tokenizer::from_file(path).ok()?);
        }
        let encoding = handle.as_ref()?.encode(text, true).ok()?;
        let ids = encoding.get_ids();
        let mut limited: Vec<_> = ids.iter().take(96).map(|id| i64::from(*id)).collect();
        if ids.len() > 96 {
            limited[95] = i64::from(*ids.last()?);
        }
        let array = env.new_long_array(limited.len() as i32).ok()?;
        env.set_long_array_region(&array, 0, &limited).ok()?;
        Some(array.into_raw())
    }))
    .ok()
    .flatten()
    .unwrap_or(std::ptr::null_mut())
}

fn cosine(q: &[f32], d: &[f32]) -> f32 {
    let dot = |a: &[f32], b: &[f32]| a.iter().zip(b).map(|(x, y)| x * y).sum::<f32>();
    let norm = (dot(q, q) * dot(d, d)).sqrt();
    if norm > 0.0 {
        dot(q, d) / norm
    } else {
        -1.0
    }
}

#[test]
fn directional_matching() {
    assert_eq!(cosine(&[1., 2.], &[2., 4.]), 1.);
    assert_eq!(cosine(&[0., 2.], &[2., 0.]), 0.);
    assert_eq!(cosine(&[0., 0.], &[2., 0.]), -1.);
}

use jni::sys::jintArray;
use std::collections::HashMap;
use std::sync::LazyLock;

static INDEX: LazyLock<Mutex<HashMap<String, [f32; 384]>>> = LazyLock::new(Default::default);

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_DiscoveryNative_cachedScore(
    mut env: JNIEnv,
    _: JClass,
    query: JFloatArray,
    key: JString,
    vector: JFloatArray,
) -> jfloat {
    let Ok(data) = env.get_string(&key) else {
        return f32::NAN;
    };
    let text: String = data.into();
    let Ok(mut index) = INDEX.lock() else {
        return f32::NAN;
    };
    let mut q = [0f32; 384];
    if env.get_float_array_region(&query, 0, &mut q).is_err() {
        return f32::NAN;
    }
    if let Some(v) = index.get(&text) {
        return cosine(&q, v);
    }
    if vector.is_null() {
        return f32::NAN;
    }
    let mut v = [0f32; 384];
    if env.get_float_array_region(&vector, 0, &mut v).is_err() {
        return f32::NAN;
    }
    if index.len() < 4096 {
        index.insert(text, v);
    }
    cosine(&q, &v)
}

fn top(scores: &[f32]) -> Vec<i32> {
    let mut order: Vec<_> = (0..scores.len())
        .filter(|&i| scores[i].is_finite())
        .collect();
    order.sort_by(|&i, &j| scores[j].total_cmp(&scores[i]));
    order.into_iter().take(10).map(|i| i as i32).collect()
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_DiscoveryNative_top(
    env: JNIEnv,
    _: JClass,
    scores: JFloatArray,
) -> jintArray {
    let Ok(len) = env.get_array_length(&scores) else {
        return std::ptr::null_mut();
    };
    let mut values = vec![0f32; len as usize];
    if env.get_float_array_region(&scores, 0, &mut values).is_err() {
        return std::ptr::null_mut();
    }
    let order = top(&values);
    let Ok(out) = env.new_int_array(order.len() as i32) else {
        return std::ptr::null_mut();
    };
    if env.set_int_array_region(&out, 0, &order).is_err() {
        return std::ptr::null_mut();
    }
    out.into_raw()
}

#[test]
fn stable_bounded_top() {
    assert_eq!(top(&[0.1, f32::NAN, 0.2, 0.2]), vec![2, 3, 0]);
    assert_eq!(top(&[0.5; 100]).len(), 10);
}

// Keep model input below 96 tokens, including special tokens and E5 prefixes.
// Split at paragraph and sentence boundaries before bisecting unpunctuated text.
fn split_passage<'a>(
    s: &'a str,
    fits: &impl Fn(&str) -> Option<bool>,
    out: &mut Vec<&'a str>,
) -> Option<()> {
    let s = s.trim();
    if s.is_empty() {
        return Some(());
    }
    if s.encode_utf16().count() <= 500 && fits(s)? {
        if !out.contains(&s) {
            out.push(s);
        }
        return Some(());
    }
    let cut = s
        .char_indices()
        .skip(1)
        .min_by_key(|&(i, c)| {
            let d = i.abs_diff(s.len() / 2);
            if d > s.len() / 3 {
                return (3, d);
            }
            let prev = s[..i].chars().next_back();
            (
                if matches!(prev, Some('.' | '。' | '!' | '?' | '！' | '？')) {
                    0
                } else if c.is_whitespace() {
                    1
                } else {
                    2
                },
                d,
            )
        })?
        .0;
    split_passage(&s[..cut], fits, out)?;
    split_passage(&s[cut..], fits, out)
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_DiscoveryNative_passages(
    mut env: JNIEnv,
    _: JClass,
    path: JString,
    input: JString,
) -> jni::sys::jstring {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let path: String = env.get_string(&path).ok()?.into();
        let raw: String = env.get_string(&input).ok()?.into();
        let docs: Vec<String> = serde_json::from_str(&raw).ok()?;
        let mut handle = TOKENIZER.lock().ok()?;
        if handle.is_none() {
            *handle = Some(Tokenizer::from_file(path).ok()?);
        }
        let model = handle.as_ref()?;
        let fits = |s: &str| Some(model.encode(s, false).ok()?.len() <= 88);
        let mut out = Vec::new();
        for doc in &docs {
            for block in doc.lines() {
                split_passage(block, &fits, &mut out)?;
            }
        }
        let json = serde_json::to_string(&out).ok()?;
        Some(env.new_string(json).ok()?.into_raw())
    }))
    .ok()
    .flatten()
    .unwrap_or(std::ptr::null_mut())
}

#[test]
fn split_unicode_without_losing_the_end() {
    let mut parts = Vec::new();
    let text = "語彙と音楽。".repeat(100) + "最後の場面";
    split_passage(&text, &|s| Some(s.chars().count() <= 88), &mut parts).unwrap();
    assert!(parts.iter().all(|s| s.chars().count() <= 88));
    assert!(parts.last().unwrap().ends_with("最後の場面"));
    let mut words = Vec::new();
    split_passage(
        "Łódź na morzu. Wilk w lesie.",
        &|s| Some(s.len() <= 18),
        &mut words,
    )
    .unwrap();
    assert_eq!(words, ["Łódź na morzu.", "Wilk w lesie."]);
}
