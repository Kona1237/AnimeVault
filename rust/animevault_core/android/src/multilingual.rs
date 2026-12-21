use jni::{
    objects::{JClass, JString},
    sys::jstring,
    JNIEnv,
};

// Keep both language variants in the input window, even for long synopses.
fn document(fields: &[String]) -> Option<String> {
    let [title, pl, en, aliases, tags] = fields else {
        return None;
    };
    let mut parts = Vec::new();
    let mut add = |value: &str, limit| {
        let v: String = value.trim().chars().take(limit).collect();
        if !v.is_empty() && !parts.contains(&v) {
            parts.push(v);
        }
    };
    // Keep monolingual descriptions in their own language. Titles and aliases
    // are already searched by FTS, and supply embeddings when prose is absent.
    if pl.trim().is_empty() && en.trim().is_empty() {
        add(title, 160);
        add(aliases, 192);
        add(tags, 160);
    } else {
        add(pl, 255);
        add(en, 256);
    }
    Some(parts.join(" "))
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_DiscoveryNative_document(
    mut env: JNIEnv,
    _: JClass,
    input: JString,
) -> jstring {
    (|| {
        let raw: String = env.get_string(&input).ok()?.into();
        let fields: Vec<String> = serde_json::from_str(&raw).ok()?;
        let text = document(&fields)?;
        Some(env.new_string(text).ok()?.into_raw())
    })()
    .unwrap_or(std::ptr::null_mut())
}

#[test]
fn bilingual_window() {
    let input = [
        "空".repeat(90),
        "ł".repeat(200),
        "garden".into(),
        "海".into(),
        "sport".into(),
    ];
    let text = document(&input).unwrap();
    assert!(text.ends_with("garden"));
    assert_eq!(text.matches('ł').count(), 200);
    assert_eq!(text.matches('空').count(), 0);
    assert!(document(&input[..3]).is_none());
}
