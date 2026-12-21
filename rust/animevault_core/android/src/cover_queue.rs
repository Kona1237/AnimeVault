use jni::{
    objects::{JClass, JString},
    sys::jintArray,
    JNIEnv,
};
use std::collections::HashSet;

// Return offsets only. URLs have already passed the Android transport allowlist.
fn plan(items: &[(i32, String)], status: i32) -> Option<Vec<i32>> {
    priority_plan(items, status, 0)
}

fn priority_plan(items: &[(i32, String)], status: i32, pins: i32) -> Option<Vec<i32>> {
    if status < -1 || pins < 0 {
        return None;
    }
    selected_plan(items, status, pins, None)
}

// Selection precedes deduplication: the first occurrence of a shared URL
// may be on a list outside the user's consent.
fn selected_plan(
    items: &[(i32, String)],
    status: i32,
    pins: i32,
    selection: Option<i32>,
) -> Option<Vec<i32>> {
    if matches!(selection, Some(mask) if mask < 0) {
        return None;
    }
    let mut seen = HashSet::new();
    let mut out = Vec::new();
    let pinned = |s: i32| 1_i32.checked_shl(s as u32).unwrap_or(0) & pins != 0;
    for preferred in [true, false] {
        if preferred && pins == 0 {
            continue;
        }
        for (i, (s, url)) in items.iter().enumerate() {
            if let Some(mask) = selection {
                if mask & 1_i32.checked_shl(*s as u32)? == 0 {
                    continue;
                }
            }
            if pinned(*s) != preferred {
                continue;
            }
            if (status == -1 || *s == status) && !url.is_empty() && seen.insert(url) {
                out.push(i32::try_from(i).ok()?);
            }
        }
    }
    Some(out)
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_DiscoveryNative_coverPlan(
    mut env: JNIEnv,
    _: JClass,
    rows: JString,
    status: i32,
) -> jintArray {
    plan_jni(&mut env, rows, status, 0, None)
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_CoverAdmission_priorityQueue(
    mut env: JNIEnv,
    _: JClass,
    rows: JString,
    pins: i32,
) -> jintArray {
    plan_jni(&mut env, rows, -1, pins, None)
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_CoverAdmission_revalidationQueue(
    mut env: JNIEnv,
    _: JClass,
    rows: JString,
    selection: i32,
) -> jintArray {
    plan_jni(&mut env, rows, -1, 0, Some(selection))
}

fn plan_jni(
    env: &mut JNIEnv,
    rows: JString,
    status: i32,
    pins: i32,
    selection: Option<i32>,
) -> jintArray {
    (|| {
        let raw: String = env.get_string(&rows).ok()?.into();
        let items: Vec<(i32, String)> = serde_json::from_str(&raw).ok()?;
        let indices = if selection.is_some() {
            selected_plan(&items, status, pins, selection)?
        } else if pins == 0 {
            plan(&items, status)?
        } else {
            priority_plan(&items, status, pins)?
        };
        let result = env.new_int_array(indices.len().try_into().ok()?).ok()?;
        env.set_int_array_region(&result, 0, &indices).ok()?;
        Some(result.into_raw())
    })()
    .unwrap_or(std::ptr::null_mut())
}

#[test]
fn filters_before_deduplicating() {
    let rows = [
        (1, "a".into()),
        (2, "a".into()),
        (2, "".into()),
        (2, "b".into()),
        (2, "b".into()),
    ];
    assert_eq!(selected_plan(&rows, -1, 0, Some(4)), Some(vec![1, 3]));
    assert_eq!(selected_plan(&rows, -1, 0, Some(6)), Some(vec![0, 3]));
    assert_eq!(selected_plan(&rows, -1, 0, Some(0)), Some(vec![]));
    assert_eq!(selected_plan(&rows, -1, 0, Some(-1)), None);
    assert_eq!(plan(&rows, 2), Some(vec![1, 3]));
    assert_eq!(plan(&rows, -1), Some(vec![0, 3]));
    assert!(plan(&rows, -2).is_none());
    assert_eq!(priority_plan(&rows, -1, 4), Some(vec![1, 3]));
}

// Leave room for the next thumbnail and preserve space for pending library edits.
const NEXT_COVER: i64 = 128 * 1024;
const EDIT_RESERVE: i64 = 8 * 1024 * 1024;

fn admission(used: i64, cap: i64, usable: i64) -> i32 {
    if usable < EDIT_RESERVE + NEXT_COVER {
        2
    } else if used < 0 || cap.saturating_sub(used) < NEXT_COVER {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_CoverAdmission_checkSpace(
    _: JNIEnv,
    _: JClass,
    used: i64,
    cap: i64,
    usable: i64,
) -> i32 {
    admission(used, cap, usable)
}

#[test]
fn preserves_edit_space_and_next_cover_margin() {
    let free = EDIT_RESERVE + NEXT_COVER;
    for mib in [16, 32, 64] {
        let cap = mib * 1024 * 1024;
        assert_eq!(admission(cap - NEXT_COVER, cap, free), 0);
        assert_eq!(admission(cap - NEXT_COVER + 1, cap, free), 1);
        assert_eq!(admission(0, cap, free - 1), 2);
        assert_eq!(admission(cap + 1, cap, free), 1);
    }
}

// Each row points to an opaque, allowlisted disk key. Multiple lists can share
// one thumbnail. The byte count includes Coil's metadata, -1 means absent.
type CoverRow = (i32, i32, i64);

fn retention(rows: &[CoverRow], pins: i32, used: i64, cap: i64, release: bool) -> Option<Vec<i32>> {
    use std::collections::BTreeMap;
    if pins < 0 || used < 0 || cap <= 0 {
        return None;
    }
    let mut keys = BTreeMap::new();
    for &(list, key, bytes) in rows {
        if !(0..31).contains(&list) || key < 0 || bytes < -1 {
            return None;
        }
        let entry = keys.entry(key).or_insert((bytes, 0));
        if entry.0 != bytes {
            return None;
        }
        entry.1 |= 1 << list;
    }
    let mut known = 0i64;
    let mut protected = 0i64;
    let mut candidates = Vec::new();
    // reason, unique keys, predicted misses, pinned keys, pinned misses, victims...
    let mut result = vec![0, keys.len().try_into().ok()?, 0, 0, 0];
    for (key, (bytes, lists)) in keys {
        let pinned = lists & pins != 0;
        result[3] += i32::from(pinned);
        if bytes < 0 {
            result[2] += 1;
            result[4] += i32::from(pinned);
        } else {
            known = known.checked_add(bytes)?;
            if pinned {
                protected = protected.checked_add(bytes)?;
            } else {
                candidates.push((bytes, key));
            }
        }
    }
    if known > used {
        return None;
    }
    // Includes alternate posters and keys no longer in the library. Never
    // clear the entire cache as a fallback for an unaddressable entry.
    if protected > cap || used - known > cap - protected {
        result[0] = if protected > cap { 1 } else { 2 };
        return Some(result);
    }
    candidates.sort_unstable_by_key(|&(size, key)| (std::cmp::Reverse(size), key));
    let mut remaining = used;
    for (bytes, key) in candidates {
        if !release && remaining <= cap {
            break;
        }
        result.push(key);
        result[2] += 1;
        remaining -= bytes;
    }
    Some(result)
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_CoverAdmission_retentionPlan(
    mut env: JNIEnv,
    _: JClass,
    rows: JString,
    pins: i32,
    used: i64,
    cap: i64,
    release: jni::sys::jboolean,
) -> jintArray {
    (|| {
        let raw: String = env.get_string(&rows).ok()?.into();
        let rows: Vec<CoverRow> = serde_json::from_str(&raw).ok()?;
        let plan = retention(&rows, pins, used, cap, release != 0)?;
        let result = env.new_int_array(plan.len().try_into().ok()?).ok()?;
        env.set_int_array_region(&result, 0, &plan).ok()?;
        Some(result.into_raw())
    })()
    .unwrap_or(std::ptr::null_mut())
}

// Admission at commit, after the response size is known. A concurrent
// download or a newly lowered limit can invalidate the prefetch estimate.
#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_CoverAdmission_fitsWrite(
    _: JNIEnv,
    _: JClass,
    used: i64,
    incoming: i64,
    cap: i64,
) -> jni::sys::jboolean {
    u8::from(fits_write(used, incoming, cap))
}

fn fits_write(used: i64, incoming: i64, cap: i64) -> bool {
    used >= 0 && incoming > 0 && used <= cap && incoming <= cap - used
}

#[test]
fn shared_keys_keep_the_union_of_list_priorities() {
    let rows = [(0, 0, 8), (1, 0, 8), (1, 1, -1), (2, 2, 5), (2, 3, 3)];
    assert_eq!(
        retention(&rows, 2, 16, 11, false).unwrap(),
        [0, 4, 2, 2, 1, 2]
    );
    assert_eq!(
        retention(&rows, 2, 16, 16, true).unwrap(),
        [0, 4, 3, 2, 1, 2, 3]
    );
    assert_eq!(retention(&rows, 2, 16, 7, false).unwrap(), [1, 4, 1, 2, 1]);
    assert_eq!(retention(&rows, 2, 17, 8, false).unwrap(), [2, 4, 1, 2, 1]);
    assert!(retention(&rows, 2, 15, 8, false).is_none());
    assert!(retention(&[(0, 0, 1), (1, 0, 2)], 1, 5, 5, false).is_none());
    assert!(retention(&[(31, 0, 1)], 1, 5, 5, false).is_none());
}

#[test]
fn exact_fit_and_oversized_downloads() {
    assert!(fits_write(11, 5, 16));
    assert!(!fits_write(11, 6, 16));
    assert!(!fits_write(0, i64::MAX, 64 << 20));
    assert!(!fits_write(i64::MAX, 1, i64::MAX));
    assert!(!fits_write(0, -1, 16));
}

// Hash the cache key and the complete encoded stream, never the decoded bitmap.
// Legacy Android decoders may return pixels for partial PNG/JPEG/WebP files.
fn cover_digest(key: &[u8], mut input: impl std::io::Read) -> std::io::Result<Vec<u8>> {
    use sha2::{Digest, Sha256};
    let mut hash = Sha256::new();
    hash.update(b"av-cover-v1\0");
    hash.update(Sha256::digest(key));
    let mut head = [0u8; 12];
    let mut tail = [0u8; 12];
    let mut block = [0u8; 16384];
    let mut total = 0u64;
    loop {
        let n = input.read(&mut block)?;
        if n == 0 {
            break;
        }
        let offset = total.min(12) as usize;
        let take = n.min(12 - offset);
        head[offset..offset + take].copy_from_slice(&block[..take]);
        let keep = n.min(12);
        tail.rotate_left(keep);
        tail[12 - keep..].copy_from_slice(&block[n - keep..n]);
        hash.update(&block[..n]);
        total += n as u64;
    }
    let complete = if head.starts_with(b"\x89PNG\r\n\x1a\n") {
        tail == *b"\0\0\0\0IEND\xaeB\x60\x82"
    } else if head.starts_with(b"\xff\xd8") {
        tail.ends_with(b"\xff\xd9")
    } else if head.starts_with(b"RIFF") && head.ends_with(b"WEBP") {
        let size = u32::from_le_bytes([head[4], head[5], head[6], head[7]]);
        total == u64::from(size) + 8
    } else {
        total > 0
    };
    Ok(if complete {
        hash.finalize().to_vec()
    } else {
        Vec::new()
    })
}

// Null indicates an I/O or JNI error. Only a successful read can prove damage.
#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_CoverAdmission_digest(
    mut env: JNIEnv,
    _: JClass,
    key: JString,
    path: JString,
) -> jni::sys::jbyteArray {
    (|| {
        let key: String = env.get_string(&key).ok()?.into();
        let path: String = env.get_string(&path).ok()?.into();
        let file = std::fs::File::open(path).ok()?;
        let digest = cover_digest(key.as_bytes(), file).ok()?;
        Some(env.byte_array_from_slice(&digest).ok()?.into_raw())
    })()
    .unwrap_or(std::ptr::null_mut())
}

#[test]
fn digest_binds_key_and_all_encoded_bytes() {
    let mut bytes = vec![23; 32769];
    let original = cover_digest(b"a", &bytes[..]).unwrap();
    assert_eq!(original.len(), 32);
    assert_ne!(original, cover_digest(b"b", &bytes[..]).unwrap());
    bytes[16384] ^= 1;
    assert_ne!(original, cover_digest(b"a", &bytes[..]).unwrap());
    for image in [
        &b"\x89PNG\r\n\x1a\n\0\0\0\0IEND\xaeB\x60\x82"[..],
        &b"\xff\xd8abc\xff\xd9"[..],
        &b"RIFF\x08\0\0\0WEBP1234"[..],
    ] {
        assert_eq!(cover_digest(b"a", image).unwrap().len(), 32);
        assert!(cover_digest(b"a", &image[..image.len() - 1])
            .unwrap()
            .is_empty());
    }
}

// A locally re-created checksum detects subsequent damage but cannot prove
// provenance. Never promote it, even after a second read or a process restart.
#[derive(Debug, PartialEq, Eq)]
#[repr(i32)]
enum CoverTrust {
    Corrupt = 0,
    Unknown = 1,
    Verified = 2,
}

fn cover_trust(actual: &[u8], manifest: &[u8], coil: i32) -> Option<CoverTrust> {
    use CoverTrust::*;
    if actual.len() != 32 || !matches!(manifest.len(), 0 | 32) {
        return None;
    }
    if !manifest.is_empty() {
        return Some(if manifest == actual {
            Verified
        } else {
            Corrupt
        });
    }
    match coil {
        0 => Some(Corrupt),  // inconsistent or malformed metadata
        1 => Some(Unknown),  // legacy, missing or matching provisional seal
        2 => Some(Verified), // matching download seal
        _ => None,
    }
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_CoverAdmission_coverTrust(
    env: JNIEnv,
    _: JClass,
    actual: jni::objects::JByteArray,
    manifest: jni::objects::JByteArray,
    coil: i32,
) -> i32 {
    (|| {
        let actual = env.convert_byte_array(actual).ok()?;
        let expected = env.convert_byte_array(manifest).ok()?;
        cover_trust(&actual, &expected, coil).map(|value| value as i32)
    })()
    .unwrap_or(-1)
}

#[test]
fn independent_digest_precedes_coil_and_unknown_stays_unknown() {
    use CoverTrust::*;
    for coil in 0..=2 {
        assert_eq!(cover_trust(&[1; 32], &[1; 32], coil), Some(Verified));
        assert_eq!(cover_trust(&[2; 32], &[1; 32], coil), Some(Corrupt));
    }
    assert_eq!(cover_trust(&[1; 32], &[], 0), Some(Corrupt));
    assert_eq!(cover_trust(&[1; 32], &[], 1), Some(Unknown));
    assert_eq!(cover_trust(&[1; 32], &[], 2), Some(Verified));
    assert_eq!(cover_trust(&[1; 32], &[0; 31], 2), None);
    assert_eq!(cover_trust(&[], &[], 2), None);
}
