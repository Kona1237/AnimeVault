use chrono::{DateTime, SecondsFormat};
use serde::Deserialize;

pub const MAX_BYTES: usize = 512 * 1024;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Record {
    ts: String,
    event: String,
    module: String,
    status: String,
    error_code: String,
    duration_ms: u64,
    cpu_ms: u64,
    peak_rss: u64,
    dropped: u64,
    session_id: String,
}

fn uuid4(s: &str) -> bool {
    let b = s.as_bytes();
    b.len() == 36
        && b[14] == b'4'
        && matches!(b[19], b'8' | b'9' | b'a' | b'b' | b'A' | b'B')
        && b.iter().enumerate().all(|(i, c)| match i {
            8 | 13 | 18 | 23 => *c == b'-',
            _ => c.is_ascii_hexdigit(),
        })
}

fn instant(s: &str) -> bool {
    s.ends_with('Z')
        && DateTime::parse_from_rfc3339(s).is_ok_and(|t| {
            t.timestamp_subsec_nanos() < 1_000_000_000
                && t.to_rfc3339_opts(SecondsFormat::AutoSi, true) == s
        })
}

pub const REQUIRED: [&str; 5] = ["READ", "SAVE", "SEARCH", "FILTER", "OPEN"];

pub struct Observation {
    pub required_index: Option<usize>,
    pub error: bool,
}

pub fn validate(line: &[u8]) -> Option<Observation> {
    // Serde also accepts positional arrays for structs. Require a JSON object.
    if line.len() > MAX_BYTES
        || line.contains(&b'\n')
        || line.iter().find(|c| !c.is_ascii_whitespace()) != Some(&b'{')
    {
        return None;
    }
    let r: Record = serde_json::from_slice(line).ok()?;
    // These fields are checked by the unsigned integer deserializer.
    let _ = (r.duration_ms, r.cpu_ms, r.peak_rss, r.dropped);
    let required_index = REQUIRED.iter().position(|&e| e == r.event);
    if required_index.is_none()
        && !matches!(
            r.event.as_str(),
            "START"
                | "EDIT"
                | "PAIR"
                | "SYNC"
                | "UPDATE"
                | "CATALOG"
                | "CALENDAR"
                | "RECOMMENDATIONS"
                | "COVER_CACHE"
                | "PLAYBACK"
                | "ALERTS"
                | "SEMANTIC"
                | "EXPORT"
                | "IMPORT"
                | "SAMPLE"
        )
    {
        return None;
    }
    (instant(&r.ts)
        && uuid4(&r.session_id)
        && r.module == "android"
        && (matches!(r.status.as_str(), "OK" | "ERROR")
            || (r.status == "CANCELLED" && r.event == "SEARCH" && r.error_code == "NONE"))
        && matches!(
            r.error_code.as_str(),
            "NONE" | "IO" | "INVALID" | "UNEXPECTED"
        ))
    .then_some(Observation {
        required_index: required_index.filter(|_| r.status != "CANCELLED"),
        error: r.status == "ERROR",
    })
}

/// Returns 1 for a valid record without its LF delimiter, otherwise 0.
///
/// # Safety
/// A non-null pointer must reference len readable, immutable bytes during the call.
#[no_mangle]
pub unsafe extern "C" fn animevault_validate_record(data: *const u8, len: usize) -> i32 {
    if data.is_null() || len > MAX_BYTES {
        return 0;
    }
    validate(unsafe { std::slice::from_raw_parts(data, len) }).is_some() as i32
}
