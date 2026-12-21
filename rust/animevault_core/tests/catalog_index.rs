#[path = "../src/catalog_index.rs"]
mod catalog_index;

#[test]
fn shipped_index_matches_source() {
    let source = include_str!("../../../android/app/src/main/assets/catalog.tsv");
    let bytes = include_bytes!("../../../android/app/src/main/assets/catalog.avc");
    assert_eq!(
        catalog_index::build(source).as_slice(),
        bytes.as_slice(),
        "regenerate AVC1"
    );
    assert_eq!(&bytes[..4], b"AVC1");
    assert_eq!(
        bytes.len(),
        12 + 40
            * source
                .lines()
                .filter(|s| !s.starts_with('#') && !s.trim().is_empty())
                .count()
    );
}

#[test]
fn offsets_count_utf8_bytes_and_skip_comments() {
    let source = "# test\n1\t0\t0\t日本語\tALIAS\r\n\n2\t0\t0\tTest";
    let bytes = catalog_index::build(source);
    let read = |i| u32::from_be_bytes(bytes[i..i + 4].try_into().unwrap()) as usize;
    assert_eq!(&source[read(12)..read(16)], "1\t0\t0\t日本語\tALIAS\r\n");
    assert_eq!(&source[read(52)..read(56)], "2\t0\t0\tTest");
    assert_ne!(&bytes[20..52], &[0; 32]);
}
