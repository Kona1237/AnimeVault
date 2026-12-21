use jni::{
    objects::{JByteArray, JClass},
    sys::{jboolean, jbyteArray},
    JNIEnv,
};
use serde::{
    de::{value::MapAccessDeserializer, MapAccess, Visitor},
    Deserialize, Deserializer,
};
use sha2::{Digest, Sha256};
use std::{
    collections::{HashMap, HashSet},
    fmt,
    marker::PhantomData,
};

const MAGIC: &[u8] = b"AVLIB01\n";
const LIMIT: usize = 8 * 1024 * 1024;

#[derive(Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct Row {
    id: String,
    title: String,
    mal_id: Option<i64>,
    status: String,
    episodes_watched: u32,
    total_episodes: Option<u32>,
    score: Option<u8>,
    notes: Option<String>,
    year: Option<i32>,
    last_modified: Option<f64>,
    release_date: Option<String>,
    season: Option<String>,
    #[serde(rename = "isUnreleased")]
    _unreleased: Option<bool>,
    aired_episodes: Option<u32>,
}

// Serde also accepts structs as positional arrays. The Kotlin wire format only
// permits named fields, including inside the lists of rows and tags.
struct Object<T>(T);

impl<'de, T: Deserialize<'de>> Deserialize<'de> for Object<T> {
    fn deserialize<D: Deserializer<'de>>(d: D) -> Result<Self, D::Error> {
        struct Named<T>(PhantomData<T>);

        impl<'de, T: Deserialize<'de>> Visitor<'de> for Named<T> {
            type Value = Object<T>;

            fn expecting(&self, f: &mut fmt::Formatter) -> fmt::Result {
                f.write_str("a JSON object")
            }

            fn visit_map<A: MapAccess<'de>>(self, map: A) -> Result<Self::Value, A::Error> {
                T::deserialize(MapAccessDeserializer::new(map)).map(Object)
            }
        }

        d.deserialize_map(Named(PhantomData))
    }
}

// A normal map decoder silently replaces earlier values for the same key.
fn unique_map<'de, D: Deserializer<'de>, V: Deserialize<'de>>(
    d: D,
) -> Result<HashMap<String, V>, D::Error> {
    struct Unique<V>(PhantomData<V>);

    impl<'de, V: Deserialize<'de>> Visitor<'de> for Unique<V> {
        type Value = HashMap<String, V>;

        fn expecting(&self, f: &mut fmt::Formatter) -> fmt::Result {
            f.write_str("unique keys")
        }

        fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<Self::Value, A::Error> {
            let mut items = HashMap::new();
            while let Some(key) = map.next_key::<String>()? {
                if items.len() >= 10_000 || items.contains_key(&key) {
                    return Err(serde::de::Error::custom("invalid portable map"));
                }
                items.insert(key, map.next_value::<V>()?);
            }
            Ok(items)
        }
    }

    d.deserialize_map(Unique(PhantomData))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Backup {
    rows: Vec<Object<Row>>,
    extras: Object<Extras>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Tag {
    name: String,
    rank: u8,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Extras {
    #[serde(default, deserialize_with = "unique_map")]
    tags: HashMap<String, Vec<Object<Tag>>>,
    #[serde(default, deserialize_with = "unique_map")]
    weights: HashMap<String, i8>,
    #[serde(default = "english")]
    language: String,
}

fn english() -> String {
    "ENGLISH".to_owned()
}

fn label(name: &str) -> bool {
    !name.is_empty()
        && name.len() <= 256
        && name.trim() == name
        && !name.chars().any(char::is_control)
}

impl Extras {
    fn valid(&self, ids: &HashSet<&str>) -> bool {
        matches!(self.language.as_str(), "ENGLISH" | "ROMAJI")
            && self.tags.iter().all(|(id, tags)| {
                let mut names = HashSet::new();
                ids.contains(id.as_str())
                    && tags.len() <= 256
                    && tags.iter().all(|Object(tag)| {
                        tag.rank <= 100 && label(&tag.name) && names.insert(tag.name.to_lowercase())
                    })
            })
            && self.weights.iter().all(|(key, &weight)| {
                matches!(weight, -2 | -1 | 1 | 2)
                    && key
                        .strip_prefix("G · ")
                        .or_else(|| key.strip_prefix("T · "))
                        .is_some_and(label)
            })
    }
}

fn valid(body: &[u8]) -> bool {
    if body.len() > LIMIT {
        return false;
    }
    let (rows, extras) = match body.iter().find(|b| !b.is_ascii_whitespace()) {
        Some(b'[') => match serde_json::from_slice::<Vec<Object<Row>>>(body) {
            Ok(rows) => (rows, None),
            Err(_) => return false,
        },
        Some(b'{') => match serde_json::from_slice::<Backup>(body) {
            Ok(backup) => (backup.rows, Some(backup.extras.0)),
            Err(_) => return false,
        },
        _ => return false,
    };
    let mut ids = HashSet::new();
    !rows.is_empty()
        && rows.len() <= 10000
        && rows.iter().all(|Object(r)| {
            !r.id.trim().is_empty()
                && r.id.len() <= 512
                && !r.id.chars().any(char::is_control)
                && ids.insert(r.id.as_str())
                && !r.title.trim().is_empty()
                && r.title.len() <= 4096
                && r.episodes_watched <= 1_000_000
                && r.total_episodes.unwrap_or(0) <= 1_000_000
                && r.score.unwrap_or(0) <= 10
                && r.mal_id.unwrap_or(1) > 0
                && r.notes.as_ref().map_or(0, String::len) <= 65536
                && r.release_date.as_ref().map_or(0, String::len) <= 256
                && r.season.as_ref().map_or(0, String::len) <= 256
                && r.aired_episodes.unwrap_or(0) <= 1_000_000
                && r.last_modified.unwrap_or(0.).is_finite()
                && (0..=9999).contains(&r.year.unwrap_or(0))
                && matches!(
                    r.status.as_str(),
                    "watching"
                        | "planned"
                        | "upcoming"
                        | "completed"
                        | "interested"
                        | "onHold"
                        | "dropped"
                )
        })
        && extras.as_ref().map_or(true, |e| e.valid(&ids))
}

fn portable(input: &[u8], export: bool) -> Option<Vec<u8>> {
    if export {
        if !valid(input) {
            return None;
        }
        let hash = Sha256::digest(input);
        Some([MAGIC, &hash[..], input].concat())
    } else {
        let data = input.strip_prefix(MAGIC)?;
        let hash = data.get(..32)?;
        let body = &data[32..];
        if body.len() > LIMIT || Sha256::digest(body)[..] != *hash || !valid(body) {
            return None;
        }
        Some(body.to_vec())
    }
}

#[no_mangle]
pub extern "system" fn Java_pl_jankonkol_animevault_ui_DiscoveryNative_portable(
    env: JNIEnv,
    _: JClass,
    bytes: JByteArray,
    export: jboolean,
) -> jbyteArray {
    env.convert_byte_array(bytes)
        .ok()
        .and_then(|b| portable(&b, export != 0))
        .and_then(|b| env.byte_array_from_slice(&b).ok())
        .map(|r| r.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[test]
fn rejects_partial_or_changed_data() {
    let source = br#"[{"id":"a","title":"A","episodesWatched":2,"status":"onHold"}]"#;
    let mut copy = portable(source, true).unwrap();
    assert_eq!(portable(&copy, false).unwrap(), source);
    for n in 0..copy.len() {
        assert!(portable(&copy[..n], false).is_none());
    }
    copy[45] ^= 1;
    assert!(portable(&copy, false).is_none());
}
#[test]
fn rejects_ambiguous_ids_and_config() {
    let row = r#"{"id":"x","title":"A","episodesWatched":1,"status":"watching"}"#;
    assert!(!valid(format!("[{row},{row}]").as_bytes()));
    assert!(!valid(
        format!("[{}]", row.replace("}", r#","pairing":true}"#)).as_bytes()
    ));
    assert!(!valid(b"[]"));
}

#[cfg(test)]
mod extras_tests {
    use super::*;

    const ROWS: &str = r#"[{"id":"a","title":"A","episodesWatched":2,"status":"onHold"}]"#;

    fn backup(extras: &str) -> String {
        format!(r#"{{"rows":{ROWS},"extras":{extras}}}"#)
    }

    fn reject(json: &str) {
        let body = json.as_bytes();
        assert!(portable(body, true).is_none());
        let hash = Sha256::digest(body);
        let file = [MAGIC, &hash[..], body].concat();
        assert!(portable(&file, false).is_none());
    }

    #[test]
    fn legacy_defaults_and_explicit_extras_round_trip() {
        let full = backup(
            r#"{"tags":{"a":[{"name":"空","rank":0},{"name":"Sport","rank":100}]},
                "weights":{"G · A":-2,"T · B":-1,"T · A":1,"G · B":2},"language":"ROMAJI"}"#,
        );
        for json in [
            ROWS.to_owned(),
            backup("{}"),
            backup(r#"{"language":"ENGLISH"}"#),
            full,
        ] {
            let bytes = portable(json.as_bytes(), true).unwrap();
            assert!(bytes.starts_with(MAGIC));
            assert_eq!(portable(&bytes, false).unwrap(), json.as_bytes());
        }
    }

    #[test]
    fn rejects_invalid_or_ambiguous_extras_in_both_directions() {
        for extras in [
            "null",
            "[]",
            r#"{"pairing":true}"#,
            r#"{"language":null}"#,
            r#"{"language":"english"}"#,
            r#"{"language":"ENGLISH","language":"ROMAJI"}"#,
            r#"{"tags":{"missing":[]}}"#,
            r#"{"tags":{"a":[],"\u0061":[]}}"#,
            r#"{"tags":{"a":[["A",0]]}}"#,
            r#"{"tags":{"a":[{"name":"A","rank":-1}]}}"#,
            r#"{"tags":{"a":[{"name":"A","rank":101}]}}"#,
            r#"{"tags":{"a":[{"name":"A","rank":1.5}]}}"#,
            r#"{"tags":{"a":[{"name":"A","rank":1,"rank":2}]}}"#,
            r#"{"tags":{"a":[{"name":"A","rank":1,"token":true}]}}"#,
            r#"{"tags":{"a":[{"name":"A","rank":1},{"name":"a","rank":2}]}}"#,
            r#"{"tags":{"a":[{"name":"","rank":1}]}}"#,
            r#"{"tags":{"a":[{"name":"A\nB","rank":1}]}}"#,
            r#"{"weights":{"T · X":1,"T · X":2}}"#,
            r#"{"weights":{"G · X":0}}"#,
            r#"{"weights":{"T · X":3}}"#,
            r#"{"weights":{"T · X":-3}}"#,
            r#"{"weights":{"G · X":"2"}}"#,
            r#"{"weights":{"T · ":1}}"#,
            r#"{"weights":{"G ·  X":1}}"#,
            r#"{"weights":{"G · X\tY":1}}"#,
            r#"{"weights":{"deviceId":1}}"#,
        ] {
            reject(&backup(extras));
        }
        reject(&format!(r#"{{"rows":{ROWS},"extras":{{}},"key":0}}"#));
        reject(&format!(r#"{{"rows":{ROWS},"extras":{{}},"extras":{{}}}}"#));
        reject(r#"{"rows":[],"extras":{}}"#);
        reject(&backup("{}").replace("onHold", "invalid"));
        reject(&backup(&format!(
            r#"{{"weights":{{"T · {}":1}}}}"#,
            "x".repeat(257)
        )));
    }
}
