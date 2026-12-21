use jni::{
    objects::{JClass, JString},
    sys::jintArray,
    JNIEnv,
};
use std::collections::{HashMap, HashSet};

type Identity = (String, Option<i64>);

// A MAL match may have a different local UUID. A split identity is never guessed.
fn map_rows(rows: &[Identity], hub: &[Identity]) -> Option<Vec<i32>> {
    fn keys(rows: &[Identity]) -> Option<(HashMap<&str, usize>, HashMap<i64, usize>)> {
        let mut ids = HashMap::new();
        let mut mals = HashMap::new();
        for (i, (id, mal)) in rows.iter().enumerate() {
            if id.trim().is_empty() || ids.insert(id.as_str(), i).is_some() {
                return None;
            }
            if let Some(m) = mal {
                if *m <= 0 || mals.insert(*m, i).is_some() {
                    return None;
                }
            }
        }
        Some((ids, mals))
    }
    keys(rows)?;
    let (ids, mals) = keys(hub)?;
    let mut used = HashSet::new();
    rows.iter()
        .map(|(id, mal)| {
            let same = ids.get(id.as_str());
            let by_mal = mal.and_then(|m| mals.get(&m));
            let Some(&j) = same.or(by_mal) else {
                return Some(-1);
            };
            if !used.insert(j)
                || by_mal.is_some_and(|&index| index != j)
                || mal.zip(hub[j].1).is_some_and(|(a, b)| a != b)
            {
                return None;
            }
            i32::try_from(j).ok()
        })
        .collect()
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_DiscoveryNative_migration(
    mut env: JNIEnv,
    _: JClass,
    input: JString,
) -> jintArray {
    (|| {
        let raw: String = env.get_string(&input).ok()?.into();
        let [rows, hub]: [Vec<Identity>; 2] = serde_json::from_str(&raw).ok()?;
        let mapping = map_rows(&rows, &hub)?;
        let result = env.new_int_array(mapping.len().try_into().ok()?).ok()?;
        env.set_int_array_region(&result, 0, &mapping).ok()?;
        Some(result.into_raw())
    })()
    .unwrap_or(std::ptr::null_mut())
}

#[test]
fn matches_without_silent_many_to_one_merges() {
    let a = ("a".to_string(), Some(1));
    let b = ("b".to_string(), Some(2));
    let c = ("c".to_string(), Some(1));
    let d = ("a".to_string(), None);
    assert_eq!(
        map_rows(&[b.clone(), c.clone()], std::slice::from_ref(&a)),
        Some(vec![-1, 0])
    );
    assert_eq!(map_rows(&[a.clone()], &[c.clone(), d.clone()]), None);
    assert_eq!(map_rows(&[c.clone(), d], std::slice::from_ref(&a)), None);
    assert_eq!(map_rows(&[b], &[a, c]), None);
}
