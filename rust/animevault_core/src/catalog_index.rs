// AVC1: CRC32 of source and payload, followed by big-endian byte offsets and
// 256-bit trigram signatures. A collision only adds a candidate for verification.
pub fn build(source: &str) -> Vec<u8> {
    let mut payload = Vec::new();
    let mut offset = 0u32;
    for line in source.split_inclusive('\n') {
        let start = offset;
        offset = offset.checked_add(line.len() as u32).unwrap();
        if line.starts_with('#') || line.trim().is_empty() {
            continue;
        }
        let mut bits = [0u64; 4];
        for name in line.trim_end().split('\t').skip(3) {
            // Unicode case mappings can vary by Android version. Include such
            // rows conservatively when folding could introduce ASCII letters.
            if name.contains(['K', 'İ']) {
                bits.fill(u64::MAX);
                break;
            }
            let chars: Vec<_> = name
                .chars()
                .map(|c| c.to_ascii_lowercase() as u32)
                .collect();
            for w in chars.windows(3) {
                if !w
                    .iter()
                    .all(|c| matches!(*c, 0..=127 | 0x3040..=0x30ff | 0x4e00..=0x9fff))
                {
                    continue;
                }
                let h = ((w[0] * 31 + w[1]) * 31 + w[2]) as usize & 255;
                bits[h / 64] |= 1 << (h % 64);
            }
        }
        payload.extend(start.to_be_bytes());
        payload.extend(offset.to_be_bytes());
        for word in bits {
            payload.extend(word.to_be_bytes());
        }
    }
    let mut out = b"AVC1".to_vec();
    out.extend(crc32fast::hash(source.as_bytes()).to_be_bytes());
    out.extend(crc32fast::hash(&payload).to_be_bytes());
    out.extend(payload);
    out
}
