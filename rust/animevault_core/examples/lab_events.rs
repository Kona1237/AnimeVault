// Validate the lab stream in memory. Never include a rejected record in output.
use animevault_core::{validate, MAX_BYTES};
use std::io::{self, Read};

fn checked(bytes: &[u8]) -> Option<usize> {
    if !bytes.ends_with(b"\n") || bytes.len() > MAX_BYTES {
        return None;
    }
    let mut count = 0;
    for row in bytes[..bytes.len() - 1].split(|b| *b == b'\n') {
        validate(row)?;
        count += 1;
    }
    Some(count)
}

fn main() -> std::process::ExitCode {
    let mut data = Vec::new();
    if io::stdin()
        .take(MAX_BYTES as u64 + 1)
        .read_to_end(&mut data)
        .is_ok()
    {
        if let Some(count) = checked(&data) {
            println!("{count}");
            return std::process::ExitCode::SUCCESS;
        }
    }
    std::process::ExitCode::FAILURE
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn rejects_incomplete_and_private_records() {
        let row = concat!(
            r#"{"ts":"2026-12-20T01:02:03Z","event":"SEARCH","module":"android","status":"OK","error_code":"NONE","duration_ms":0,"cpu_ms":1,"peak_rss":2,"dropped":0,"session_id":"00112233-4455-4677-8899-aabbccddeeff"}"#,
            "\n"
        );
        assert_eq!(checked(row.repeat(2).as_bytes()), Some(2));
        for bad in [
            row.trim_end().to_owned(),
            row.replace("SEARCH", "https://example.invalid"),
            row.replace("android", "test-user"),
            row.replace("NONE", "content://example.invalid"),
            row.replace("OK", "USER_DATA"),
            row.replace("session_id", "private_id"),
            row.repeat(MAX_BYTES / row.len() + 1),
        ] {
            assert_eq!(checked(format!("{row}{bad}").as_bytes()), None);
        }
        assert_eq!(checked(&[]), None);
    }
}
