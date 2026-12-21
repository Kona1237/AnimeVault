//! Single writer per directory. Flush publishes row changes. The authenticated
//! manifest names immutable blocks by their GCM nonces. Unpublished blocks are
//! ignored after a crash. On corruption open() rejects the entire current generation.
use aes_gcm::{
    aead::{AeadInPlace, KeyInit, OsRng},
    Aes256Gcm, Nonce,
};
use sha2::{Digest, Sha256};
use std::{
    collections::{HashMap, HashSet},
    fs::{self, File},
    io::{self, Read, Write},
    path::{Path, PathBuf},
    sync::{Arc, OnceLock},
};

const DIM: usize = 384;
const ROWS: usize = 128;
const K: usize = 10;
const MAX_ID: usize = 4096;
const MANIFEST: &str = "semantic-v1.manifest";
const STAGING: &str = "semantic-v1.pending";
const HEADER: &[u8] = b"AnimeVault/semantic/v1/manifest";
const BLOCK: &[u8] = b"AnimeVault/semantic/v1/block";
type Vector = [f32; DIM];
type Hash = [u8; 32];
type Token = [u8; 12];

struct Row {
    id: Arc<str>,
    text: Hash,
    vector: Vector,
}

type PassageSlots = HashMap<String, Vec<(i32, usize)>>;

// Switch only after the paired MiniLM gate passes on the target.
const USE_CANDIDATES: bool = false;

// Only row offsets are retained. Equal text is a hint, never a substitute
// for checking the actual normalized vectors. No persistence format change.
#[derive(Default)]
struct Candidates {
    owners: HashMap<String, (usize, Vec<usize>)>,
}

impl Candidates {
    fn build(rows: &[Row]) -> Self {
        let mut index = Self::default();
        let mut first = HashMap::<Hash, usize>::new();
        for (pos, row) in rows.iter().enumerate() {
            let Some((_, owner)) = row.id.split_once(':') else {
                continue;
            };
            let representative = *first.entry(row.text).or_insert(pos);
            let slot = if representative == pos || rows[representative].vector == row.vector {
                representative
            } else {
                pos
            };
            let owner_id = index.owners.len();
            let (_, slots) = index
                .owners
                .entry(owner.to_owned())
                .or_insert_with(|| (owner_id, Vec::new()));
            slots.push(slot);
        }
        index
    }
}

pub(crate) struct Index {
    candidates: OnceLock<Candidates>,
    slots: OnceLock<PassageSlots>,
    dir: PathBuf,
    cipher: Aes256Gcm,
    model: Hash,
    rows: Vec<Row>,
    positions: HashMap<Arc<str>, usize>,
    committed: Vec<Token>,
    dirty: HashSet<usize>,
}

fn invalid() -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, "invalid semantic index")
}

fn token() -> io::Result<Token> {
    use aes_gcm::aead::rand_core::RngCore;
    let mut bytes = [0; 12];
    OsRng
        .try_fill_bytes(&mut bytes)
        .map_err(|_| io::Error::other("nonce generation failed"))?;
    Ok(bytes)
}

fn block_name(nonce: &Token) -> String {
    let mut bytes = [0; 16];
    bytes[4..].copy_from_slice(nonce);
    let n = u128::from_be_bytes(bytes);
    format!("semantic-v1-{n:024x}.block")
}

fn take<'a>(input: &mut &'a [u8], n: usize) -> io::Result<&'a [u8]> {
    let (value, rest) = input.split_at_checked(n).ok_or_else(invalid)?;
    *input = rest;
    Ok(value)
}

fn normalized(input: &[f32]) -> Option<Vector> {
    let input: &Vector = input.try_into().ok()?;
    let square = input.iter().map(|&x| f64::from(x).powi(2)).sum::<f64>();
    if !square.is_finite() || square == 0.0 {
        return None;
    }
    let scale = square.sqrt().recip();
    Some(input.map(|x| (f64::from(x) * scale) as f32))
}

fn dot(a: &Vector, b: &Vector) -> f32 {
    // Independent lanes allow NEON and desktop SIMD without reassociating sums.
    let mut sums = [0.0; 16];
    for (x, y) in a.chunks_exact(16).zip(b.chunks_exact(16)) {
        for j in 0..16 {
            sums[j] += x[j] * y[j];
        }
    }
    sums.iter().sum()
}

impl Index {
    pub(crate) fn open(dir: &Path, model: &str, key: &[u8]) -> io::Result<Self> {
        let cipher = Aes256Gcm::new_from_slice(key).map_err(|_| {
            io::Error::new(io::ErrorKind::InvalidInput, "expected a 32-byte index key")
        })?;
        fs::create_dir_all(dir)?;
        let mut index = Self {
            candidates: OnceLock::new(),
            slots: OnceLock::new(),
            dir: dir.to_owned(),
            cipher,
            model: Sha256::digest(model.as_bytes()).into(),
            rows: Vec::new(),
            positions: HashMap::new(),
            committed: Vec::new(),
            dirty: HashSet::new(),
        };
        let path = dir.join(MANIFEST);
        match File::open(path) {
            Ok(mut file) => {
                let mut data = Vec::new();
                file.read_to_end(&mut data)?;
                if data.len() < 12 {
                    return Err(invalid());
                }
                let nonce: Token = data[..12].try_into().unwrap();
                data.drain(..12);
                index.decrypt(&nonce, HEADER, &mut data)?;
                let mut input = data.as_slice();
                let previous = take(&mut input, 32)?;
                if input.len() % 12 != 0 {
                    return Err(invalid());
                }
                if previous == index.model {
                    while !input.is_empty() {
                        let nonce = take(&mut input, 12)?.try_into().unwrap();
                        index.load_block(&nonce, input.is_empty())?;
                        index.committed.push(nonce);
                    }
                } else {
                    // Invalidate durably even if the new model has no vectors yet.
                    index.publish(&[])?;
                }
            }
            Err(e) if e.kind() == io::ErrorKind::NotFound => {
                // Even a new store gets a manifest before writing its first block.
                for entry in fs::read_dir(dir)? {
                    if is_block(&entry?.path()) {
                        return Err(invalid());
                    }
                }
                index.publish(&[])?;
            }
            Err(e) => return Err(e),
        }
        // A crash between publishing and unlinking may leave unreachable files.
        File::open(dir)?.sync_all()?;
        let live: HashSet<_> = index.committed.iter().map(block_name).collect();
        for entry in fs::read_dir(dir)?.flatten() {
            let path = entry.path();
            if is_block(&path) && !live.contains(entry.file_name().to_string_lossy().as_ref()) {
                let _ = fs::remove_file(path);
            }
        }
        Ok(index)
    }

    fn decrypt(&self, nonce: &Token, aad: &[u8], data: &mut Vec<u8>) -> io::Result<()> {
        self.cipher
            .decrypt_in_place(Nonce::from_slice(nonce), aad, data)
            .map_err(|_| invalid())
    }

    fn load_block(&mut self, nonce: &Token, last: bool) -> io::Result<()> {
        const MAX_BYTES: usize = ROWS * (2 + MAX_ID + 32 + DIM * 4) + 16;
        let file = File::open(self.dir.join(block_name(nonce))).map_err(|e| {
            if e.kind() == io::ErrorKind::NotFound {
                invalid()
            } else {
                e
            }
        })?;
        let mut data = Vec::new();
        file.take(MAX_BYTES as u64 + 1).read_to_end(&mut data)?;
        if data.len() > MAX_BYTES {
            return Err(invalid());
        }
        self.decrypt(nonce, BLOCK, &mut data)?;
        let mut input = data.as_slice();
        let start = self.rows.len();
        self.rows.reserve(ROWS);
        while !input.is_empty() {
            if self.rows.len() - start == ROWS {
                return Err(invalid());
            }
            let len = u16::from_le_bytes(take(&mut input, 2)?.try_into().unwrap()) as usize;
            if len > MAX_ID {
                return Err(invalid());
            }
            let id: Arc<str> = std::str::from_utf8(take(&mut input, len)?)
                .map_err(|_| invalid())?
                .into();
            let text = take(&mut input, 32)?.try_into().unwrap();
            let mut vector = [0.0; DIM];
            for (slot, bytes) in vector
                .iter_mut()
                .zip(take(&mut input, DIM * 4)?.chunks_exact(4))
            {
                *slot = f32::from_le_bytes(bytes.try_into().unwrap());
            }
            if !(0.999..=1.001).contains(&dot(&vector, &vector))
                || self.positions.insert(id.clone(), self.rows.len()).is_some()
            {
                return Err(invalid());
            }
            self.rows.push(Row { id, text, vector });
        }
        if self.rows.len() == start || (!last && self.rows.len() - start != ROWS) {
            return Err(invalid());
        }
        Ok(())
    }

    fn write_block(&self, rows: &[Row]) -> io::Result<Token> {
        let mut data = Vec::with_capacity(rows.len() * (DIM * 4 + 64) + 16);
        for row in rows {
            data.extend_from_slice(&(row.id.len() as u16).to_le_bytes());
            data.extend_from_slice(row.id.as_bytes());
            data.extend_from_slice(&row.text);
            for x in &row.vector {
                data.extend_from_slice(&x.to_le_bytes());
            }
        }
        let nonce = token()?;
        let mut file = File::create_new(self.dir.join(block_name(&nonce)))?;
        self.cipher
            .encrypt_in_place(Nonce::from_slice(&nonce), BLOCK, &mut data)
            .map_err(|_| io::Error::other("block encryption failed"))?;
        file.write_all(&data)?;
        file.sync_all()?;
        Ok(nonce)
    }

    fn publish(&self, blocks: &[Token]) -> io::Result<()> {
        let mut data = self.model.to_vec();
        for nonce in blocks {
            data.extend_from_slice(nonce);
        }
        let nonce = token()?;
        self.cipher
            .encrypt_in_place(Nonce::from_slice(&nonce), HEADER, &mut data)
            .map_err(|_| io::Error::other("manifest encryption failed"))?;
        let staging = self.dir.join(STAGING);
        let mut file = File::create(&staging)?;
        file.write_all(&nonce)?;
        file.write_all(&data)?;
        file.sync_all()?;
        let directory = File::open(&self.dir)?;
        directory.sync_all()?;
        fs::rename(staging, self.dir.join(MANIFEST))?;
        directory.sync_all()
    }

    pub(crate) fn flush(&mut self) -> io::Result<()> {
        let count = self.rows.len().div_ceil(ROWS);
        if self.dirty.is_empty() && count == self.committed.len() {
            return Ok(());
        }
        let mut next = Vec::with_capacity(count);
        for (i, rows) in self.rows.chunks(ROWS).enumerate() {
            if self.dirty.contains(&i) || i >= self.committed.len() {
                next.push(self.write_block(rows)?);
            } else {
                next.push(self.committed[i]);
            }
        }
        self.publish(&next)?;
        for (i, old) in self.committed.iter().enumerate() {
            if next.get(i) != Some(old) {
                let _ = fs::remove_file(self.dir.join(block_name(old)));
            }
        }
        self.committed = next;
        self.dirty.clear();
        Ok(())
    }

    pub(crate) fn contains(&self, id: &str, text: &str) -> bool {
        self.positions
            .get(id)
            .is_some_and(|&i| self.rows[i].text == Hash::from(Sha256::digest(text.as_bytes())))
    }

    // Keep v4 slot IDs, including for paragraphs shifted by insertions. Build
    // this lookup once per planning pass, before pruning or writing any rows.
    // First word is the existing fragment count. A complemented slot means
    // the caller must encode that input after publishing the retained set.
    pub(crate) fn plan(&self, id: &str, texts: &[String]) -> Option<Vec<i32>> {
        if texts.is_empty() || texts.len() > i32::MAX as usize {
            return None;
        }
        let slots = self.slots.get_or_init(|| {
            let mut owners = PassageSlots::new();
            for (position, row) in self.rows.iter().enumerate() {
                let Some((slot, owner)) = row.id.split_once(':') else {
                    continue;
                };
                if let Ok(n) = slot.parse::<i32>() {
                    if n >= 0 && slot == n.to_string() {
                        owners
                            .entry(owner.to_owned())
                            .or_default()
                            .push((n, position));
                    }
                }
            }
            owners
        });
        let old = slots.get(id).map(Vec::as_slice).unwrap_or_default();
        let mut available = HashMap::with_capacity(old.len());
        for &(slot, pos) in old {
            available.insert(self.rows[pos].text, slot);
        }
        let mut used = HashSet::with_capacity(texts.len());
        let mut result = Vec::with_capacity(texts.len() + 1);
        result.push(i32::try_from(old.len()).ok()?);
        for text in texts {
            let hash = Hash::from(Sha256::digest(text.as_bytes()));
            let slot = available.remove(&hash).unwrap_or(-1);
            if slot >= 0 {
                used.insert(slot);
            }
            result.push(slot);
        }
        // Reserve all matches first, even those later in the new description.
        let mut free = (0..i32::MAX).filter(|n| !used.contains(n));
        for slot in &mut result[1..] {
            if *slot < 0 {
                *slot = !free.next()?;
            }
        }
        Some(result)
    }

    pub(crate) fn put(&mut self, id: &str, text: &str, vector: &[f32]) -> io::Result<()> {
        if id.len() > MAX_ID {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "index id too long",
            ));
        }
        let vector = normalized(vector).ok_or_else(|| {
            io::Error::new(
                io::ErrorKind::InvalidInput,
                "expected 384 finite values with nonzero norm",
            )
        })?;
        let text = Sha256::digest(text.as_bytes()).into();
        self.slots.take();
        self.candidates.take();
        let i = if let Some(&i) = self.positions.get(id) {
            self.rows[i].text = text;
            self.rows[i].vector = vector;
            i
        } else {
            let i = self.rows.len();
            let id: Arc<str> = id.into();
            self.positions.insert(id.clone(), i);
            self.rows.push(Row { id, text, vector });
            i
        };
        self.dirty.insert(i / ROWS);
        Ok(())
    }

    pub(crate) fn retain(&mut self, ids: &[String]) {
        let keep: HashSet<_> = ids.iter().map(String::as_str).collect();
        for i in (0..self.rows.len()).rev() {
            if !keep.contains(self.rows[i].id.as_ref()) {
                self.dirty.insert(i / ROWS);
                self.dirty.insert((self.rows.len() - 1) / ROWS);
                self.slots.take();
                self.candidates.take();
                let deleted = self.rows.swap_remove(i);
                self.positions.remove(&deleted.id);
                if let Some(moved) = self.rows.get(i) {
                    self.positions.insert(moved.id.clone(), i);
                }
            }
        }
    }

    pub(crate) fn grouped(&self, ids: &[String], query: &[f32]) -> Vec<usize> {
        if USE_CANDIDATES {
            self.grouped_candidates(ids, query)
        } else {
            self.grouped_exact(ids, query)
        }
    }

    pub(crate) fn grouped_candidates(&self, ids: &[String], query: &[f32]) -> Vec<usize> {
        let Some(query) = normalized(query) else {
            return Vec::new();
        };
        let index = self
            .candidates
            .get_or_init(|| Candidates::build(&self.rows));
        let mut scores = vec![f32::NEG_INFINITY; self.rows.len()];
        let mut hits = Vec::with_capacity(ids.len());
        // Match grouped_exact's last-request-position semantics for repeated IDs.
        let mut seen = vec![false; index.owners.len()];
        for (i, id) in ids.iter().enumerate().rev() {
            let Some((owner, slots)) = index.owners.get(id.as_str()) else {
                continue;
            };
            if std::mem::replace(&mut seen[*owner], true) {
                continue;
            }
            let mut best = f32::NEG_INFINITY;
            for &slot in slots {
                let score = &mut scores[slot];
                if *score == f32::NEG_INFINITY {
                    *score = dot(&self.rows[slot].vector, &query);
                }
                best = best.max(*score);
            }
            hits.push((best, i));
        }
        Self::best(&mut hits)
    }

    pub(crate) fn grouped_exact(&self, ids: &[String], query: &[f32]) -> Vec<usize> {
        let Some(query) = normalized(query) else {
            return Vec::new();
        };
        let pool: HashMap<&str, usize> = ids
            .iter()
            .enumerate()
            .map(|(i, id)| (id.as_str(), i))
            .collect();
        let mut scores = vec![f32::NEG_INFINITY; ids.len()];
        for row in &self.rows {
            let Some((_, key)) = row.id.split_once(':') else {
                continue;
            };
            if let Some(&i) = pool.get(key) {
                scores[i] = scores[i].max(dot(&row.vector, &query));
            }
        }
        let mut hits: Vec<_> = scores
            .into_iter()
            .enumerate()
            .filter(|(_, s)| s.is_finite())
            .map(|(i, s)| (s, i))
            .collect();
        Self::best(&mut hits)
    }

    pub(crate) fn search(&self, ids: &[String], query: &[f32]) -> Vec<usize> {
        let Some(query) = normalized(query) else {
            return Vec::new();
        };
        let mut hits = Vec::with_capacity(ids.len());
        for (i, id) in ids.iter().enumerate() {
            if let Some(&pos) = self.positions.get(id.as_str()) {
                hits.push((dot(&self.rows[pos].vector, &query), i));
            }
        }
        Self::best(&mut hits)
    }

    fn best(hits: &mut Vec<(f32, usize)>) -> Vec<usize> {
        let order = |a: &(f32, usize), b: &(f32, usize)| {
            b.0.partial_cmp(&a.0).unwrap().then_with(|| a.1.cmp(&b.1))
        };
        if hits.len() > K {
            hits.select_nth_unstable_by(K, order);
            hits.truncate(K);
        }
        hits.sort_unstable_by(order);
        hits.iter().map(|&(_, i)| i).collect()
    }
}

fn is_block(path: &Path) -> bool {
    path.file_name()
        .and_then(|name| name.to_str())
        .and_then(|name| name.strip_prefix("semantic-v1-"))
        .and_then(|name| name.strip_suffix(".block"))
        .is_some_and(|s| s.len() == 24 && s.bytes().all(|b| b.is_ascii_hexdigit()))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{Duration, Instant};

    const KEY: [u8; 32] = [17; 32];

    struct Temp(PathBuf);
    impl Temp {
        fn new() -> Self {
            let path = std::env::temp_dir().join(block_name(&token().unwrap()));
            fs::create_dir(&path).unwrap();
            Self(path)
        }

        fn open(&self) -> Index {
            Index::open(&self.0, "test-model", &KEY).unwrap()
        }

        fn assert_invalid(&self, key: &[u8]) {
            assert_eq!(
                Index::open(&self.0, "test-model", key)
                    .err()
                    .unwrap()
                    .kind(),
                io::ErrorKind::InvalidData
            );
        }
    }

    impl Drop for Temp {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    #[test]
    fn candidates_filter_ties_shared_passages_and_bad_queries() {
        let temp = Temp::new();
        let mut index = temp.open();
        let q = [1.; DIM];
        let opposite = [-1.; DIM];
        index.put("0:blocked", "shared", &q).unwrap();
        index.put("0:a:b", "shared", &opposite).unwrap();
        index.put("1:a:b", "other", &opposite).unwrap();
        index.put("unowned", "shared", &q).unwrap();
        let mut ids = vec!["missing".into(), "a:b".into()];
        for i in 0..15 {
            index.put(&format!("0:id{i}"), "shared", &q).unwrap();
            ids.push(format!("id{i}"));
        }
        ids.push("id0".into());
        let expected = (3..3 + K).collect::<Vec<_>>();
        assert_eq!(index.grouped_exact(&ids, &q), expected);
        assert_eq!(index.grouped_candidates(&ids, &q), expected);
        assert_eq!(index.grouped_candidates(&ids[..4], &q), vec![2, 3, 1]);
        assert_eq!(index.grouped_candidates(&ids[..2], &q), vec![1]);
        assert!(index.grouped_candidates(&[], &q).is_empty());
        for bad in [&q[1..], &[0.; DIM], &[f32::NAN; DIM], &[f32::INFINITY; DIM]] {
            assert!(index.grouped_candidates(&ids, bad).is_empty());
        }
    }

    #[test]
    fn candidates_invalidate_on_insert_replace_prune_and_reopen() {
        let temp = Temp::new();
        let mut index = temp.open();
        let ids = ["a", "b", "c"].map(String::from);
        let q = [1.; DIM];
        let check = |idx: &Index, expected: &[usize]| {
            assert_eq!(idx.grouped_candidates(&ids, &q), expected);
            assert_eq!(idx.grouped_exact(&ids, &q), expected);
        };
        index.put("0:a", "same", &q).unwrap();
        index.put("0:b", "same", &q).unwrap();
        check(&index, &[0, 1]);
        index.put("0:a", "same", &[-1.; DIM]).unwrap();
        check(&index, &[1, 0]);
        index.put("1:a", "new", &q).unwrap();
        index.put("0:c", "same", &q).unwrap();
        check(&index, &[0, 1, 2]);
        index.retain(&["0:a".into(), "0:c".into()]);
        check(&index, &[2, 0]);
        index.flush().unwrap();
        drop(index);
        check(&temp.open(), &[2, 0]);
    }

    #[test]
    fn passage_plan_survives_pruning_reorder_and_interruption() {
        let temp = Temp::new();
        let mut index = temp.open();
        let id = "a:b";
        let texts = ["new", "末尾", "first"].map(String::from);
        assert_eq!(index.plan(id, &texts).unwrap(), [0, !0, !1, !2]);
        for (slot, text) in ["first", "obsolete", "末尾"].iter().enumerate() {
            index
                .put(&format!("{slot}:{id}"), text, &[1.; DIM])
                .unwrap();
        }
        index.put("0:b", "new", &[-1.; DIM]).unwrap();
        index.flush().unwrap();
        assert_eq!(index.plan(id, &texts).unwrap(), [3, !1, 2, 0]);
        index.retain(&["2:a:b".into(), "0:a:b".into()]);
        index.flush().unwrap();
        index.put("1:a:b", "new", &[1.; DIM]).unwrap();
        drop(index);

        let mut index = temp.open();
        assert_eq!(index.plan(id, &texts).unwrap(), [2, !1, 2, 0]);
        assert!(!index.contains("1:a:b", "obsolete"));
        assert_eq!(index.grouped(&["b".into(), id.into()], &[1.; DIM]), [1]);
        index.put("1:a:b", "new", &[1.; DIM]).unwrap();
        assert_eq!(index.plan(id, &texts).unwrap(), [3, 1, 2, 0]);
        assert_eq!(index.plan(id, &texts[1..]).unwrap(), [3, 2, 0]);
    }

    #[test]
    fn five_restarts_equal_clean_index() {
        let resume = Temp::new();
        let fresh = Temp::new();
        let mut partial = resume.open();
        let mut clean = fresh.open();
        for i in 0..30_000 {
            let id = i.to_string();
            let text = format!("fixture-{i}");
            let vector = std::array::from_fn::<_, DIM, _>(|j| ((i * 43 + j * 7) % 103) as f32);
            clean.put(&id, &text, &vector).unwrap();
            partial.put(&id, &text, &vector).unwrap();
            if (i + 1) % 128 == 0 {
                partial.flush().unwrap();
            }
            if (i + 1) % 4096 == 0 && i < 20480 {
                drop(partial);
                partial = resume.open();
                assert_eq!(partial.rows.len(), i + 1);
            }
        }
        partial.flush().unwrap();
        clean.flush().unwrap();
        drop((clean, partial));
        let clean = fresh.open();
        let partial = resume.open();
        assert_eq!((clean.rows.len(), partial.rows.len()), (30_000, 30_000));
        for (a, b) in clean.rows.iter().zip(&partial.rows) {
            assert_eq!(a.id, b.id);
            assert_eq!(a.text, b.text);
            assert_eq!(a.vector, b.vector);
        }
    }

    #[test]
    fn encrypted_store_fails_closed() {
        let temp = Temp::new();
        let mut index = temp.open();
        let id = "synthetic-private-identifier";
        let text = "synthetic-private-content";
        index.put(id, text, &[1.; DIM]).unwrap();
        index.flush().unwrap();
        let block = temp.0.join(block_name(&index.committed[0]));
        drop(index);

        let manifest = temp.0.join(MANIFEST);
        temp.assert_invalid(&[18; 32]);
        for path in [&manifest, &block] {
            let original = fs::read(path).unwrap();
            for private in [id, text, "test-model"] {
                assert!(!original
                    .windows(private.len())
                    .any(|w| w == private.as_bytes()));
            }
            let mut corrupted = original.clone();
            *corrupted.last_mut().unwrap() ^= 1;
            fs::write(path, corrupted).unwrap();
            temp.assert_invalid(&KEY);
            fs::write(path, &original[..5]).unwrap();
            temp.assert_invalid(&KEY);
            fs::remove_file(path).unwrap();
            temp.assert_invalid(&KEY);
            fs::write(path, original).unwrap();
        }
        assert!(temp.open().contains(id, text));
    }

    #[test]
    fn restart_preserves_batches_updates_and_deletions() {
        let temp = Temp::new();
        let ids: Vec<_> = (0..ROWS + 2).map(|i| format!("id-{i}")).collect();
        let mut index = temp.open();
        for batch in ids.chunks(ROWS) {
            for id in batch {
                index.put(id, "before", &[1.; DIM]).unwrap();
            }
            index.flush().unwrap();
        }
        let first = index.committed.clone();
        index.put(&ids[0], "after", &[-1.; DIM]).unwrap();
        // Simulate process death after syncing a replacement block, before rename.
        let abandoned = index.write_block(&index.rows[..ROWS]).unwrap();
        fs::write(temp.0.join(STAGING), b"partial").unwrap();
        drop(index);

        let mut index = temp.open();
        assert!(!temp.0.join(block_name(&abandoned)).exists());
        assert!(ids.iter().all(|id| index.contains(id, "before")));
        assert!(!index.contains(&ids[0], "after"));
        index.put(&ids[0], "after", &[-1.; DIM]).unwrap();
        index.flush().unwrap();
        assert_ne!(index.committed[0], first[0]);
        assert_eq!(index.committed[1], first[1]);
        drop(index);

        let mut index = temp.open();
        assert!(index.contains(&ids[0], "after"));
        assert!(!index.contains(&ids[0], "before"));
        assert_eq!(index.search(&ids, &[-1.; DIM])[0], 0);
        let keep = [ids[0].clone(), ids[ROWS].clone(), ids[ROWS + 1].clone()];
        index.retain(&keep);
        index.flush().unwrap();
        drop(index);

        let index = temp.open();
        assert_eq!(index.search(&ids, &[1.; DIM]), [ROWS, ROWS + 1, 0]);
        assert!(keep
            .iter()
            .all(|id| index.positions.contains_key(id.as_str())));
        drop(index);
        let other = Index::open(&temp.0, "replacement", &KEY).unwrap();
        assert!(other.search(&ids, &[1.; DIM]).is_empty());
        drop(other);
        assert!(temp.open().rows.is_empty());
    }

    #[test]
    fn filters_missing_ids_breaks_ties_by_request_position_and_rejects_bad_vectors() {
        let temp = Temp::new();
        let mut index = temp.open();
        let ids: Vec<_> = (0..20).map(|i| i.to_string()).collect();
        for id in ids[1..].iter().rev() {
            index.put(id, "ok", &[2.; DIM]).unwrap();
        }
        for bad in [
            &[0.; DIM][..],
            &[f32::NAN; DIM],
            &[f32::INFINITY; DIM],
            &[1.; DIM - 1],
        ] {
            assert!(index.put(&ids[1], "bad", bad).is_err());
            assert!(index.search(&ids, bad).is_empty());
        }
        assert!(index.contains(&ids[1], "ok"));
        assert_eq!(index.search(&ids, &[1.; DIM]), (1..=K).collect::<Vec<_>>());
        index.flush().unwrap();
        index.retain(&[]);
        index.flush().unwrap();
        drop(index);
        assert!(temp.open().rows.is_empty());
    }

    // Independent raw-vector cosine. Cache only the query norm. Give the
    // reference the same partial selection complexity as the candidate.
    fn exact(rows: &[Vector], query: &Vector) -> Vec<usize> {
        let q_norm = query.iter().map(|x| x * x).sum::<f32>().sqrt();
        let mut scores = Vec::with_capacity(rows.len());
        for (i, row) in rows.iter().enumerate() {
            let mut cross = 0.0;
            let mut squared = 0.0;
            for j in 0..DIM {
                cross += row[j] * query[j];
                squared += row[j] * row[j];
            }
            scores.push((cross / (q_norm * squared.sqrt()), i));
        }
        let compare =
            |a: &(f32, usize), b: &(f32, usize)| b.0.total_cmp(&a.0).then_with(|| a.1.cmp(&b.1));
        scores.select_nth_unstable_by(K, compare);
        scores[..K].sort_unstable_by(compare);
        scores[..K].iter().map(|&(_, i)| i).collect()
    }

    fn timed(f: impl FnOnce() -> Vec<usize>, times: &mut Vec<Duration>) -> Vec<usize> {
        let start = Instant::now();
        let hits = std::hint::black_box(f());
        times.push(start.elapsed());
        hits
    }

    #[test]
    #[ignore = "release performance gate"]
    fn semantic_index_benchmark() {
        assert!(!cfg!(debug_assertions), "use --release");
        const N: usize = 30_000;
        const Q: usize = 100;
        let temp = Temp::new();
        let ids: Vec<_> = (0..N).map(|i| format!("synthetic-{i}")).collect();
        let mut seed = 0x7d37_2c45_811d_b253u64;
        let mut sample = || -> Vector {
            std::array::from_fn(|_| {
                seed ^= seed << 13;
                seed ^= seed >> 7;
                seed ^= seed << 17;
                (seed >> 40) as f32 / 8_388_608.0 - 1.0
            })
        };
        let raw: Vec<_> = (0..N).map(|_| sample()).collect();
        let queries: Vec<_> = (0..Q).map(|_| sample()).collect();

        let start = Instant::now();
        let mut index = temp.open();
        for (id, vector) in ids.iter().zip(&raw) {
            index.put(id, id, vector).unwrap();
        }
        index.flush().unwrap();
        let build = start.elapsed();
        drop(index);
        let bytes: u64 = fs::read_dir(&temp.0)
            .unwrap()
            .map(|entry| entry.unwrap().metadata().unwrap().len())
            .sum();
        let start = Instant::now();
        let index = temp.open();
        let load = start.elapsed();
        assert_eq!(index.positions.len(), N);
        let mut baseline = Vec::with_capacity(Q);
        let mut candidate = Vec::with_capacity(Q);
        let mut matched = 0;
        for (i, query) in queries.iter().enumerate() {
            let reference = || exact(&raw, query);
            let search = || index.search(&ids, query);
            let (expected, actual) = if i % 2 == 0 {
                (
                    timed(reference, &mut baseline),
                    timed(search, &mut candidate),
                )
            } else {
                let hits = timed(search, &mut candidate);
                (timed(reference, &mut baseline), hits)
            };
            assert_eq!(actual.len(), K);
            matched += expected.iter().filter(|hit| actual.contains(hit)).count();
        }
        baseline.sort_unstable();
        candidate.sort_unstable();
        let p95 = (95 * Q).div_ceil(100) - 1;
        let raw_p95 = baseline[p95];
        let index_p95 = candidate[p95];
        let recall = matched as f64 / (Q * K) as f64;
        println!("rows={N} queries={Q} raw_p95={raw_p95:?} index_p95={index_p95:?} recall@10={recall:.4} bytes={bytes} build={build:?} load={load:?}");
        assert!(recall >= 0.99, "Recall@10 below 0.99");
        assert!(
            raw_p95 > Duration::ZERO && index_p95 * 5 <= raw_p95 * 4,
            "p95 improvement below 20%"
        );
    }
}
