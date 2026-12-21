use jni::{
    objects::{JByteArray, JClass, JString},
    sys::{jboolean, jbyteArray, jint, jlong},
    JNIEnv,
};
use std::ptr::null_mut;

const MAGIC: &[u8; 8] = b"AVPOS01\n";
const SIZE: usize = 60;
const MAX_MS: i64 = 7 * 86_400_000;

fn valid(id: &str) -> bool {
    id.len() == 36
        && id.bytes().enumerate().all(|(i, b)| match i {
            8 | 13 | 18 | 23 => b == b'-',
            14 => b == b'4',
            19 => matches!(b, b'8' | b'9' | b'a' | b'b'),
            _ => b.is_ascii_digit() || matches!(b, b'a'..=b'f'),
        })
}

// A logical counter survives clock skew and deliberate rewinds. At equal
// revision, the farther position wins. Import never advances the counter.
#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Debug)]
struct Point {
    revision: i64,
    ms: i64,
}

impl Point {
    fn decode(id: &str, data: &[u8]) -> Option<Self> {
        if data.len() != SIZE || !valid(id) || &data[..8] != MAGIC || &data[8..44] != id.as_bytes()
        {
            return None;
        }
        let revision = i64::from_be_bytes(data[44..52].try_into().ok()?);
        let ms = i64::from_be_bytes(data[52..].try_into().ok()?);
        ((1..i64::MAX).contains(&revision) && (0..=MAX_MS).contains(&ms))
            .then_some(Self { revision, ms })
    }

    fn encode(self, id: &str) -> Vec<u8> {
        let mut bytes = Vec::with_capacity(SIZE);
        bytes.extend_from_slice(MAGIC);
        bytes.extend_from_slice(id.as_bytes());
        bytes.extend_from_slice(&self.revision.to_be_bytes());
        bytes.extend_from_slice(&self.ms.to_be_bytes());
        bytes
    }
}

const EXTENDED: &[u8; 8] = b"AVPOS03\n";
type Settings = [u8; 25];
const EMPTY: Settings = [0; 25];
const FULL: usize = SIZE + EMPTY.len();

// Only language, optional script and region. No labels, URLs or private-use tags.
fn language(slot: &[u8], captions: bool) -> bool {
    let len = slot.iter().position(|&b| b == 0).unwrap_or(slot.len());
    if slot[len..].iter().any(|&b| b != 0) {
        return false;
    }
    let raw = &slot[..len];
    if raw.is_empty() || (captions && raw == b"off") {
        return true;
    }
    let mut parts = raw.split(|&b| b == b'-');
    let base = parts.next().unwrap();
    if !(2..=3).contains(&base.len())
        || !base.iter().all(u8::is_ascii_lowercase)
        || base == b"off"
        || base == b"und"
    {
        return false;
    }
    let mut region = parts.next();
    if let Some(script) = region.filter(|p| p.len() == 4) {
        if !script.iter().all(u8::is_ascii_alphabetic) {
            return false;
        }
        region = parts.next();
    }
    region.map_or(true, |r| {
        (r.len() == 2 && r.iter().all(u8::is_ascii_alphabetic))
            || (r.len() == 3 && r.iter().all(u8::is_ascii_digit))
    }) && parts.next().is_none()
}

fn settings(data: &[u8]) -> Option<Settings> {
    let v: Settings = data.try_into().ok()?;
    (language(&v[..12], false) && language(&v[12..24], true) && v[24] <= 2).then_some(v)
}

fn decode(id: &str, data: &[u8]) -> Option<(Point, Settings)> {
    if data.len() == SIZE {
        return Some((Point::decode(id, data)?, EMPTY));
    }
    if data.len() != FULL || &data[..8] != EXTENDED {
        return None;
    }
    let opts = settings(&data[SIZE..])?;
    if opts == EMPTY {
        return None;
    }
    let mut legacy = [0; SIZE];
    legacy.copy_from_slice(&data[..SIZE]);
    legacy[..8].copy_from_slice(MAGIC);
    Some((Point::decode(id, &legacy)?, opts))
}

fn encode(id: &str, point: Point, opts: Settings) -> Vec<u8> {
    let mut row = point.encode(id);
    if opts != EMPTY {
        row[..8].copy_from_slice(EXTENDED);
        row.extend_from_slice(&opts);
    }
    row
}

fn project(id: &str, data: &[u8], mask: i32) -> Option<Vec<u8>> {
    if !(0..=7).contains(&mask) {
        return None;
    }
    let (point, mut opts) = decode(id, data)?;
    if mask & 1 == 0 {
        opts[..12].fill(0);
    }
    if mask & 2 == 0 {
        opts[12..24].fill(0);
    }
    if mask & 4 == 0 {
        opts[24] = 0;
    }
    Some(encode(id, point, opts))
}

fn checkpoint(id: &str, local: Option<&[u8]>, ms: i64, opts: Settings) -> Option<Vec<u8>> {
    if !valid(id) || !(0..=MAX_MS).contains(&ms) {
        return None;
    }
    let (old, prior) = match local {
        None => (
            Point {
                revision: 0,
                ms: -1,
            },
            EMPTY,
        ),
        Some(bytes) => decode(id, bytes)?,
    };
    let revision = old.revision + i64::from(ms != old.ms || prior != opts);
    (revision < i64::MAX).then(|| encode(id, Point { revision, ms }, opts))
}

fn update(id: &str, local: Option<&[u8]>, incoming: Option<&[u8]>, ms: i64) -> Option<Vec<u8>> {
    match incoming {
        Some(bytes) if ms == -1 => {
            let remote = decode(id, bytes)?;
            // Settings break exact point ties without advancing the clock.
            let (point, opts) = match local {
                Some(old) => decode(id, old)?.max(remote),
                None => remote,
            };
            Some(encode(id, point, opts))
        }
        None => checkpoint(id, local, ms, EMPTY),
        _ => None,
    }
}

fn read(env: &JNIEnv, data: &JByteArray) -> Option<Vec<u8>> {
    if data.is_null() || !matches!(env.get_array_length(data).ok()? as usize, SIZE | FULL) {
        return None;
    }
    env.convert_byte_array(data).ok()
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ResumeNative_valid(
    mut env: JNIEnv,
    _: JClass,
    id: JString,
) -> jboolean {
    env.get_string(&id)
        .map(|s| valid(&String::from(s)))
        .unwrap_or(false) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ResumeNative_position(
    mut env: JNIEnv,
    _: JClass,
    id: JString,
    data: JByteArray,
) -> jlong {
    (|| {
        let id: String = env.get_string(&id).ok()?.into();
        Some(decode(&id, &read(&env, &data)?)?.0.ms)
    })()
    .unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ResumeNative_update(
    mut env: JNIEnv,
    _: JClass,
    id: JString,
    local: JByteArray,
    incoming: JByteArray,
    ms: jlong,
) -> jbyteArray {
    (|| {
        let id: String = env.get_string(&id).ok()?.into();
        let local = if local.is_null() {
            None
        } else {
            Some(read(&env, &local)?)
        };
        let incoming = if incoming.is_null() {
            None
        } else {
            Some(read(&env, &incoming)?)
        };
        let bytes = update(&id, local.as_deref(), incoming.as_deref(), ms)?;
        Some(env.byte_array_from_slice(&bytes).ok()?.into_raw())
    })()
    .unwrap_or(null_mut())
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ResumeNative_project(
    mut env: JNIEnv,
    _: JClass,
    id: JString,
    data: JByteArray,
    mask: jint,
) -> jbyteArray {
    (|| {
        let id: String = env.get_string(&id).ok()?.into();
        let bytes = project(&id, &read(&env, &data)?, mask)?;
        Some(env.byte_array_from_slice(&bytes).ok()?.into_raw())
    })()
    .unwrap_or(null_mut())
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ResumeNative_checkpoint(
    mut env: JNIEnv,
    _: JClass,
    id: JString,
    local: JByteArray,
    ms: jlong,
    options: JByteArray,
) -> jbyteArray {
    (|| {
        let id: String = env.get_string(&id).ok()?.into();
        if options.is_null() || env.get_array_length(&options).ok()? != EMPTY.len() as i32 {
            return None;
        }
        let opts = settings(&env.convert_byte_array(&options).ok()?)?;
        let local = if local.is_null() {
            None
        } else {
            Some(read(&env, &local)?)
        };
        let bytes = checkpoint(&id, local.as_deref(), ms, opts)?;
        Some(env.byte_array_from_slice(&bytes).ok()?.into_raw())
    })()
    .unwrap_or(null_mut())
}

// The authenticated body is exactly 1..=100 canonical records. Return exclusive
// ends only after all records, including the last one, have been validated.
fn batch_ends(mut bytes: &[u8]) -> Option<Vec<jint>> {
    let mut ids = std::collections::BTreeSet::new();
    let mut ends = Vec::new();
    let total = bytes.len();
    while !bytes.is_empty() {
        let size = match bytes.get(..8)? {
            header if header == MAGIC => SIZE,
            header if header == EXTENDED => FULL,
            _ => return None,
        };
        let row = bytes.get(..size)?;
        let id = std::str::from_utf8(&row[8..44]).ok()?;
        if ends.len() == 100 || !ids.insert(id) {
            return None;
        }
        decode(id, row)?;
        bytes = &bytes[size..];
        ends.push((total - bytes.len()) as jint);
    }
    (!ends.is_empty()).then_some(ends)
}

// Explicitly accepting the file can be a rewind. Preserve every local field
// unless supplied and selected, and advance beyond both clocks on a local edit.
fn accept(id: &str, local: Option<&[u8]>, incoming: &[u8], mask: jint) -> Option<Vec<u8>> {
    let selected = project(id, incoming, mask)?;
    let Some(bytes) = local else {
        return Some(selected);
    };
    let (here, prior) = decode(id, bytes)?;
    let mut opts = prior;
    let (there, imported) = decode(id, &selected)?;
    for range in [0..12, 12..24, 24..25] {
        if imported[range.clone()].iter().any(|&v| v != 0) {
            opts[range.clone()].copy_from_slice(&imported[range]);
        }
    }
    if here.ms == there.ms && opts == prior {
        return Some(bytes.to_vec());
    }
    let revision = here.revision.max(there.revision) + 1;
    (revision < i64::MAX).then(|| {
        encode(
            id,
            Point {
                revision,
                ms: there.ms,
            },
            opts,
        )
    })
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ResumeNative_batchEnds(
    env: JNIEnv,
    _: JClass,
    data: JByteArray,
) -> jni::sys::jintArray {
    (|| {
        if data.is_null()
            || !(SIZE..=100 * FULL).contains(&(env.get_array_length(&data).ok()? as usize))
        {
            return None;
        }
        let ends = batch_ends(&env.convert_byte_array(data).ok()?)?;
        let out = env.new_int_array(ends.len() as jint).ok()?;
        env.set_int_array_region(&out, 0, &ends).ok()?;
        Some(out.into_raw())
    })()
    .unwrap_or(null_mut())
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ResumeNative_accept(
    mut env: JNIEnv,
    _: JClass,
    id: JString,
    local: JByteArray,
    incoming: JByteArray,
    mask: jint,
) -> jbyteArray {
    (|| {
        let id: String = env.get_string(&id).ok()?.into();
        let local = if local.is_null() {
            None
        } else {
            Some(read(&env, &local)?)
        };
        let out = accept(&id, local.as_deref(), &read(&env, &incoming)?, mask)?;
        Some(env.byte_array_from_slice(&out).ok()?.into_raw())
    })()
    .unwrap_or(null_mut())
}

#[cfg(test)]
mod batch_tests {
    use super::*;

    #[test]
    fn bounded_unique_canonical_records() {
        let mut bytes = Vec::new();
        for n in 0..100 {
            let id = format!("01234567-89ab-4cde-8123-{n:012x}");
            bytes.extend(checkpoint(&id, None, n, EMPTY).unwrap());
        }
        assert_eq!(batch_ends(&bytes).unwrap().len(), 100);
        assert!(batch_ends(&[]).is_none());
        assert!(batch_ends(&bytes[..bytes.len() - 1]).is_none());
        assert!(batch_ends(&[&bytes[..SIZE], &bytes[..SIZE]].concat()).is_none());
        bytes.extend(checkpoint("01234567-89ab-4cde-8123-ffffffffffff", None, 1, EMPTY).unwrap());
        assert!(batch_ends(&bytes).is_none());
    }

    #[test]
    fn explicit_rewind_keeps_missing_and_unselected_fields() {
        let id = "01234567-89ab-4cde-8123-456789abcdef";
        let mut opts = EMPTY;
        opts[..2].copy_from_slice(b"pl");
        opts[24] = 2;
        let old = checkpoint(id, None, 987, opts).unwrap();
        let mut remote = EMPTY;
        remote[..2].copy_from_slice(b"ja");
        remote[24] = 1;
        let row = checkpoint(id, None, 0, remote).unwrap();
        let result = accept(id, Some(&old), &row, 4).unwrap();
        opts[24] = 1;
        assert_eq!(
            decode(id, &result),
            Some((Point { revision: 2, ms: 0 }, opts))
        );
        assert_eq!(accept(id, Some(&result), &row, 4).unwrap(), result);
        let empty = checkpoint(id, None, 0, EMPTY).unwrap();
        assert_eq!(accept(id, Some(&result), &empty, 7).unwrap(), result);
        assert!(accept(id, Some(&old), &row, 8).is_none());
        let last = Point {
            revision: i64::MAX - 1,
            ms: 1,
        }
        .encode(id);
        assert!(accept(id, Some(&last), &row, 0).is_none());
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    const ID: &str = "01234567-89ab-4cde-8123-456789abcdef";

    #[test]
    fn rejects_foreign_malformed_and_out_of_range() {
        let row = update(ID, None, None, 1000).unwrap();
        for other in [
            "",
            "https://example.invalid",
            "01234567-89ab-1cde-8123-456789abcdef",
            "01234567-89ab-4cde-0123-456789abcdef",
            "01234567-89ab-4cde-8123-456789abcdee",
        ] {
            assert_eq!(update(other, None, Some(&row), -1), None);
        }
        for index in 0..44 {
            let mut bad = row.clone();
            bad[index] ^= 1;
            assert_eq!(update(ID, None, Some(&bad), -1), None);
        }
        for bad in [
            row[..59].to_vec(),
            [row.as_slice(), &[1]].concat(),
            Point { revision: 0, ms: 1 }.encode(ID),
            Point {
                revision: i64::MAX,
                ms: 1,
            }
            .encode(ID),
            Point {
                revision: 1,
                ms: MAX_MS + 1,
            }
            .encode(ID),
        ] {
            assert!(update(ID, None, Some(&bad), -1).is_none());
            assert!(update(ID, Some(&bad), None, 0).is_none());
        }
        assert!(update(ID, None, None, -1).is_none());
        assert!(update(ID, None, None, MAX_MS + 1).is_none());
        assert!(update(ID, None, Some(&row), 1).is_none());
    }

    #[test]
    fn converge_without_advancing_on_replay() {
        for i in 1..=100 {
            let a = update(ID, None, None, i * 100).unwrap();
            let b = update(ID, None, None, i * 100 + 1).unwrap();
            let rewind = update(ID, Some(&a), None, 0).unwrap();
            let left = if i % 2 == 0 { &rewind } else { &a };
            let expected = if i % 2 == 0 { &rewind } else { &b };
            for (x, y) in [(left, &b), (&b, left), (expected, &a)] {
                assert_eq!(&update(ID, Some(x), Some(y), -1).unwrap(), expected);
            }
            assert_eq!(update(ID, Some(&a), None, i * 100).unwrap(), a);
        }
    }

    #[test]
    fn canonical_projection_and_settings_only_revision() {
        let mut opts = EMPTY;
        opts[..7].copy_from_slice(b"zh-Hant");
        opts[12..15].copy_from_slice(b"off");
        opts[24] = 2;
        let old = update(ID, None, None, 100).unwrap();
        let full = checkpoint(ID, Some(&old), 100, opts).unwrap();
        assert_eq!(decode(ID, &full).unwrap().0.revision, 2);
        for mask in 0..8 {
            let filtered = project(ID, &full, mask).unwrap();
            let (_, v) = decode(ID, &filtered).unwrap();
            assert_eq!(v[0] != 0, mask & 1 != 0);
            assert_eq!(v[12] != 0, mask & 2 != 0);
            assert_eq!(v[24] != 0, mask & 4 != 0);
            assert_eq!(filtered.len(), if mask == 0 { SIZE } else { FULL });
            assert_eq!(project(ID, &filtered, 7).unwrap(), filtered);
            assert_eq!(
                update(ID, Some(&old), Some(&filtered), -1).unwrap(),
                filtered
            );
        }
        for (i, b) in [(0, b'/'), (8, b'x'), (13, b':'), (24, 3)] {
            let mut bad = full.clone();
            bad[SIZE + i] = b;
            assert!(project(ID, &bad, 0).is_none());
        }
        assert!(project(ID, &full, 8).is_none());
        assert!(decode(ID, &full[..SIZE]).is_none());
        assert!(decode(ID, &[&full[..SIZE], &EMPTY].concat()).is_none());
    }
}
