use crate::semantic_index::Index;
use jni::{
    objects::{JByteArray, JClass, JFloatArray, JLongArray, JString},
    sys::{jboolean, jintArray},
    JNIEnv,
};
use std::sync::Mutex;

static ACTIVE: Mutex<Option<Index>> = Mutex::new(None);

fn text(env: &mut JNIEnv, input: JString) -> Option<String> {
    env.get_string(&input).ok().map(Into::into)
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_DiscoveryNative_indexOpen(
    mut env: JNIEnv,
    _: JClass,
    dir: JString,
    model: JString,
    key: JByteArray,
) -> jboolean {
    let Some(folder) = text(&mut env, dir) else {
        return 0;
    };
    let Some(version) = text(&mut env, model) else {
        return 0;
    };
    let Ok(mut bytes) = env.convert_byte_array(key) else {
        return 0;
    };
    let Ok(mut active) = ACTIVE.lock() else {
        return 0;
    };
    *active = None;
    if folder.is_empty() {
        return 1;
    }
    if bytes.len() != 32 {
        return 0;
    }
    let opened = Index::open(std::path::Path::new(&folder), &version, &bytes);
    bytes.fill(0);
    *active = opened.ok();
    active.is_some() as jboolean
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_DiscoveryNative_indexPlan(
    mut env: JNIEnv,
    _: JClass,
    id: JString,
    passages: JString,
) -> jintArray {
    let result = (|| {
        let owner = text(&mut env, id)?;
        let inputs = serde_json::from_str::<Vec<String>>(&text(&mut env, passages)?).ok()?;
        let plan = ACTIVE.lock().ok()?.as_ref()?.plan(&owner, &inputs)?;
        let arr = env.new_int_array(plan.len().try_into().ok()?).ok()?;
        env.set_int_array_region(&arr, 0, &plan).ok()?;
        Some(arr.into_raw())
    })();
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_DiscoveryNative_indexRow(
    mut env: JNIEnv,
    _: JClass,
    id: JString,
    description: JString,
    vector: JFloatArray,
) -> jboolean {
    let Some(key) = text(&mut env, id) else {
        return 0;
    };
    let Some(body) = text(&mut env, description) else {
        return 0;
    };
    let Ok(mut active) = ACTIVE.lock() else {
        return 0;
    };
    let Some(index) = active.as_mut() else {
        return 0;
    };
    if vector.is_null() {
        return index.contains(&key, &body) as jboolean;
    }
    let mut v = [0f32; 384];
    if env.get_array_length(&vector).ok() != Some(384)
        || env.get_float_array_region(&vector, 0, &mut v).is_err()
    {
        return 0;
    }
    index.put(&key, &body, &v).is_ok() as jboolean
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_DiscoveryNative_indexFlush(
    mut env: JNIEnv,
    _: JClass,
    live: JString,
) -> jboolean {
    let Ok(mut active) = ACTIVE.lock() else {
        return 0;
    };
    let Some(index) = active.as_mut() else {
        return 0;
    };
    if !live.is_null() {
        let Some(raw) = text(&mut env, live) else {
            return 0;
        };
        let Ok(ids) = serde_json::from_str::<Vec<String>>(&raw) else {
            return 0;
        };
        index.retain(&ids);
    }
    index.flush().is_ok() as jboolean
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_DiscoveryNative_indexTop(
    env: JNIEnv,
    _: JClass,
    candidates: JString,
    query: JFloatArray,
    grouped: jboolean,
) -> jintArray {
    rank(env, candidates, query, grouped != 0, None)
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_DiscoveryNative_indexMeasure(
    env: JNIEnv,
    _: JClass,
    ids: JString,
    query: JFloatArray,
    candidate: jboolean,
    elapsed: JLongArray,
) -> jintArray {
    rank(env, ids, query, true, Some((candidate != 0, elapsed)))
}

fn rank(
    mut env: JNIEnv,
    candidates: JString,
    query: JFloatArray,
    grouped: bool,
    measure: Option<(bool, JLongArray)>,
) -> jintArray {
    let result = (|| {
        let raw = text(&mut env, candidates)?;
        let ids = serde_json::from_str::<Vec<String>>(&raw).ok()?;
        let mut v = [0f32; 384];
        env.get_float_array_region(&query, 0, &mut v).ok()?;
        let active = ACTIVE.lock().ok()?;
        let index = active.as_ref()?;
        let hits: Vec<_> = (if let Some((candidate, elapsed)) = measure {
            let start = std::time::Instant::now();
            let positions = if candidate {
                index.grouped_candidates(&ids, &v)
            } else {
                index.grouped_exact(&ids, &v)
            };
            let nanos = i64::try_from(start.elapsed().as_nanos()).ok()?;
            env.set_long_array_region(&elapsed, 0, &[nanos]).ok()?;
            positions
        } else if grouped {
            index.grouped(&ids, &v)
        } else {
            index.search(&ids, &v)
        })
        .into_iter()
        .map(|i| i as i32)
        .collect();
        let arr = env.new_int_array(hits.len() as i32).ok()?;
        env.set_int_array_region(&arr, 0, &hits).ok()?;
        Some(arr.into_raw())
    })();
    result.unwrap_or(std::ptr::null_mut())
}
