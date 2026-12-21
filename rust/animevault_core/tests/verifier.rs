use animevault_core::{animevault_validate_record, validate, MAX_BYTES, REQUIRED};
use std::{
    fs,
    os::unix::fs::{symlink, PermissionsExt},
    path::Path,
    process::Command,
};

const ROW: &str = r#"{"ts":"2026-12-20T01:02:03.123Z","event":"READ","module":"android","status":"OK","error_code":"NONE","duration_ms":0,"cpu_ms":1,"peak_rss":2,"dropped":3,"session_id":"00112233-4455-4677-8899-aabbccddeeff"}"#;

fn parity(row: &str, expected: bool) {
    assert_eq!(validate(row.as_bytes()).is_some(), expected);
    assert_eq!(
        unsafe { animevault_validate_record(row.as_ptr(), row.len()) },
        expected as i32
    );
}

#[test]
fn ffi_schema() {
    let cancelled = ROW.replace("READ", "SEARCH").replace("OK", "CANCELLED");
    parity(&cancelled, true);
    let observed = validate(cancelled.as_bytes()).unwrap();
    assert!(!observed.error && observed.required_index.is_none());
    parity(&cancelled.replace("NONE", "IO"), false);
    parity(&cancelled.replace("SEARCH", "READ"), false);
    for event in REQUIRED.into_iter().chain([
        "START",
        "EDIT",
        "PAIR",
        "SYNC",
        "UPDATE",
        "CATALOG",
        "CALENDAR",
        "RECOMMENDATIONS",
        "SAMPLE",
    ]) {
        parity(&ROW.replace("READ", event), true);
    }
    for (old, new) in [
        ("READ", "OTHER"),
        ("android", "ios"),
        ("OK", "ok"),
        ("NONE", "OTHER"),
        ("4677", "5677"),
        ("8899", "c899"),
        ("eeff", "eezz"),
        (":0,", ":-1,"),
        (":1,", ":1.0,"),
        (":2,", ":2e0,"),
        (":3,", ":null,"),
        ("{", r#"{"event":"READ","#),
        ("{", r#"{"\u0065vent":"READ","#),
        ("{", r#"{"extra":0,"#),
        (r#""cpu_ms":1,"#, ""),
        ("}", "}{}"),
    ] {
        parity(&ROW.replace(old, new), false);
    }
    parity(
        r#"["2026-12-20T01:02:03Z","READ","android","OK","NONE",0,1,2,3,"00112233-4455-4677-8899-aabbccddeeff"]"#,
        false,
    );
    assert_eq!(
        unsafe { animevault_validate_record(std::ptr::null(), 1) },
        0
    );
}

#[test]
fn ffi_instant() {
    for suffix in ["Z", ".001Z", ".123001Z", ".123456001Z"] {
        parity(&ROW.replace(".123Z", suffix), true);
    }
    for suffix in [".000Z", ".123000Z", ".1Z", "+00:00", "z", ".1234567890Z"] {
        parity(&ROW.replace(".123Z", suffix), false);
    }
    parity(&ROW.replace("12-20", "02-30"), false);
    parity(&ROW.replace("03.123", "60.123"), false);
}

fn mode(path: &Path, bits: u32) {
    fs::set_permissions(path, fs::Permissions::from_mode(bits)).unwrap();
}
fn run(dir: &Path, reason: Option<&str>) {
    let out = Command::new(env!("CARGO_BIN_EXE_animevault_core"))
        .arg(dir)
        .output()
        .unwrap();
    let json: serde_json::Value = serde_json::from_slice(&out.stdout).unwrap();
    assert_eq!(out.status.success(), reason.is_none());
    assert_eq!(json["ok"], reason.is_none());
    assert_eq!(json["reason"], serde_json::json!(reason));
    if reason.is_none() {
        assert_eq!(
            json["counts"],
            serde_json::json!({"files":3,"records":6,"required":5,"errors":1})
        );
    }
}
#[test]
fn cli_rotation_and_limits() {
    let dir =
        Path::new(env!("CARGO_MANIFEST_DIR")).join(format!("target/check-{}", std::process::id()));
    fs::create_dir(&dir).unwrap();
    mode(&dir, 0o700);
    let [a, b, c, d] = ["a", "b", "c", "d"].map(|s| dir.join(format!("{s}.jsonl")));
    let rows = REQUIRED.map(|e| ROW.replace("READ", e));
    let err = ROW
        .replace("READ", "START")
        .replace("OK", "ERROR")
        .replace("NONE", "IO");
    fs::write(&a, rows[..4].join("\n")).unwrap();
    fs::write(&b, &err).unwrap();
    for file in [&a, &b] {
        mode(file, 0o600);
    }
    run(&dir, Some("coverage"));
    fs::write(&b, &rows[4]).unwrap();
    run(&dir, Some("coverage"));
    fs::write(&c, err.clone() + &" ".repeat(MAX_BYTES - err.len())).unwrap();
    mode(&c, 0o600);
    run(&dir, None);
    fs::write(&c, vec![0; MAX_BYTES + 1]).unwrap();
    run(&dir, Some("size"));
    fs::write(&c, format!("{err}\n\n")).unwrap();
    run(&dir, Some("record"));
    fs::write(&c, format!("{err}\n")).unwrap();
    mode(&c, 0o644);
    run(&dir, Some("file"));
    mode(&c, 0o600);
    mode(&dir, 0o755);
    run(&dir, Some("directory"));
    mode(&dir, 0o700);
    fs::write(&d, ROW).unwrap();
    mode(&d, 0o600);
    run(&dir, Some("file_count"));
    fs::remove_file(d).unwrap();
    fs::remove_file(c.clone()).unwrap();
    symlink(&b, &c).unwrap();
    run(&dir, Some("type"));
    fs::remove_dir_all(dir).unwrap();
}
