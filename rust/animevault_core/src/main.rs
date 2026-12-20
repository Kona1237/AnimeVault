use animevault_core::{validate, MAX_BYTES, REQUIRED};
use std::{
    env, fs,
    io::Read,
    os::unix::fs::{OpenOptionsExt, PermissionsExt},
    path::Path,
    process::ExitCode,
};

#[derive(Default, serde::Serialize)]
struct Counts {
    files: usize,
    records: usize,
    errors: usize,
    required: usize,
}

fn check(dir: &Path, counts: &mut Counts) -> Result<(), &'static str> {
    let meta = dir.symlink_metadata().map_err(|_| "directory")?;
    if !meta.is_dir() || meta.permissions().mode() & 0o7777 != 0o700 {
        return Err("directory");
    }
    let mut seen = [false; REQUIRED.len()];
    for entry in fs::read_dir(dir).map_err(|_| "directory")? {
        let entry = entry.map_err(|_| "entry")?;
        if !entry.file_name().as_encoded_bytes().ends_with(b".jsonl") {
            continue;
        }
        counts.files += 1;
        if counts.files > 3 {
            return Err("file_count");
        }
        if !entry.file_type().map_err(|_| "type")?.is_file() {
            return Err("type");
        }
        let file = fs::OpenOptions::new()
            .read(true)
            .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
            .open(entry.path())
            .map_err(|_| "open")?;
        let meta = file.metadata().map_err(|_| "metadata")?;
        if !meta.is_file() || meta.permissions().mode() & 0o7777 != 0o600 {
            return Err("file");
        }
        let mut bytes = Vec::new();
        file.take(MAX_BYTES as u64 + 1)
            .read_to_end(&mut bytes)
            .map_err(|_| "read")?;
        if bytes.len() > MAX_BYTES {
            return Err("size");
        }
        for line in std::str::from_utf8(&bytes).map_err(|_| "utf8")?.lines() {
            let obs = validate(line.as_bytes()).ok_or("record")?;
            counts.records += 1;
            counts.errors += usize::from(obs.error);
            if let Some(i) = obs.required_index {
                if !seen[i] {
                    counts.required += 1;
                    seen[i] = true;
                }
            }
        }
    }
    if counts.required != REQUIRED.len() || counts.errors == 0 {
        return Err("coverage");
    }
    Ok(())
}

fn main() -> ExitCode {
    let mut counts = Counts::default();
    let mut args = env::args_os().skip(1);
    let result = match (args.next(), args.next()) {
        (Some(dir), None) => check(Path::new(&dir), &mut counts),
        _ => Err("arguments"),
    };
    println!(
        "{}",
        serde_json::json!({"ok":result.is_ok(),"reason":result.err(),"counts":counts})
    );
    if result.is_ok() {
        ExitCode::SUCCESS
    } else {
        ExitCode::FAILURE
    }
}
