use jni::{
    objects::{JClass, JString},
    sys::jstring,
    JNIEnv,
};
use std::collections::{BTreeMap, BTreeSet};

type Input = (Vec<(i32, Vec<String>)>, BTreeMap<String, i32>);
fn rank((rows, weights): Input) -> Vec<(usize, i32, Vec<String>)> {
    let mut ranked: Vec<_> = rows
        .into_iter()
        .enumerate()
        .map(|(index, (score, keys))| {
            let mut delta = 0;
            let mut reasons = Vec::new();
            for key in keys.into_iter().collect::<BTreeSet<_>>() {
                let weight = weights.get(&key).copied().unwrap_or_default().clamp(-2, 2);
                if weight != 0 {
                    delta += weight * 5;
                    reasons.push(key);
                }
            }
            (index, score + delta, reasons)
        })
        .collect();
    if ranked.iter().any(|r| !r.2.is_empty()) {
        ranked.sort_by_key(|r| std::cmp::Reverse(r.1));
    }
    ranked
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_DiscoveryNative_rank(
    mut env: JNIEnv,
    _: JClass,
    input: JString,
) -> jstring {
    let Ok(data) = env.get_string(&input) else {
        return std::ptr::null_mut();
    };
    let raw: String = data.into();
    let Ok(request) = serde_json::from_str::<Input>(&raw) else {
        return std::ptr::null_mut();
    };
    let json = serde_json::to_string(&rank(request)).unwrap_or_default();
    env.new_string(json)
        .map(|s| s.into_raw())
        .unwrap_or_default()
}

#[test]
fn unique_weights_stable_ties_and_reset() {
    let rows = vec![(80, vec![]), (70, vec!["x".into(), "x".into()])];
    let ordered = rank((rows.clone(), BTreeMap::from([("x".into(), 9)])));
    assert_eq!(ordered[1], (1, 80, vec!["x".into()]));
    assert_eq!(
        rank((rows.into_iter().rev().collect(), BTreeMap::new()))[0].0,
        0
    );
}

fn count_new((previous, current): (BTreeSet<String>, BTreeSet<String>)) -> i32 {
    current.difference(&previous).count() as i32
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_DiscoveryNative_additions(
    mut env: JNIEnv,
    _: JClass,
    input: JString,
) -> i32 {
    let Ok(data) = env.get_string(&input) else {
        return 0;
    };
    let raw: String = data.into();
    serde_json::from_str(&raw)
        .map(count_new)
        .unwrap_or_default()
}

#[test]
fn sync_difference() {
    assert_eq!(
        count_new(serde_json::from_str(r#"[["a","b"],["b","c","c"]]"#).unwrap()),
        1
    );
}

mod semantic;

fn retry_ms(transient: bool, attempt: i32) -> i32 {
    match (transient, attempt) {
        (true, 0) => 300,
        (true, 1) => 800,
        _ => -1,
    }
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_DiscoveryNative_retryDelay(
    _: JNIEnv,
    _: JClass,
    transient: jni::sys::jboolean,
    attempt: i32,
) -> i32 {
    retry_ms(transient != 0, attempt)
}

#[test]
fn retry_budget() {
    assert_eq!(
        (0..4).map(|a| retry_ms(true, a)).collect::<Vec<_>>(),
        [300, 800, -1, -1]
    );
    assert_eq!(retry_ms(false, 0), -1);
    assert_eq!(retry_ms(true, -1), -1);
}
mod portable;
mod semantic_index;
mod index_jni;
mod migration;
mod resume;
mod topics;
mod hybrid;
mod cover_queue;
mod multilingual;
