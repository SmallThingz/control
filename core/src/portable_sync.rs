//! Control-owned portable userscript synchronization. Centeral supplies
//! authenticated account-private replicated KV; this module handles only
//! record identity, bounded framing, and per-key causal merge.
//!
//! Each linked device owns its writer index. Separate immutable payloads are
//! referenced by digest; no other writer's index is ever rewritten. There is
//! no wall-clock LWW, whole-catalog overwrite, or implicit delete.
use serde::{Deserialize, Serialize};
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet};

pub const APP_ID: &str = "app.smallthingz.control";
pub const RESOURCE_ID: &str = "account-only-v1:control.browser-sync.v1";
pub const CHUNK_BYTES: usize = 49_152;
const MAX_RECORDS: usize = 8192;
const MAX_WRITERS: usize = 128;
const MAX_PAYLOAD_BYTES: usize = 64 * 1024 * 1024;
const MAX_INLINE_SETTING_BYTES: usize = 4096;

type Result<T> = std::result::Result<T, &'static str>;
type Clock = BTreeMap<String, u64>;

fn hex(s: &str, len: usize) -> bool {
    s.len() == len
        && s.bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}
fn script_id(s: &str) -> bool {
    s.strip_prefix("codex-").is_some_and(|s| hex(s, 40))
}
pub fn digest(bytes: &[u8]) -> String {
    format!("{:x}", Sha256::digest(bytes))
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct BlobRef {
    pub sha256: String,
    pub bytes: usize,
    pub parts: usize,
}
impl BlobRef {
    pub fn from_bytes(bytes: &[u8]) -> Result<Self> {
        if bytes.is_empty() || bytes.len() > MAX_PAYLOAD_BYTES {
            return Err("portable payload size");
        }
        Ok(Self {
            sha256: digest(bytes),
            bytes: bytes.len(),
            parts: bytes.len().div_ceil(CHUNK_BYTES),
        })
    }
    pub fn validate(&self) -> Result<()> {
        if !hex(&self.sha256, 64)
            || self.bytes == 0
            || self.bytes > MAX_PAYLOAD_BYTES
            || self.parts != self.bytes.div_ceil(CHUNK_BYTES)
        {
            return Err("portable payload reference");
        }
        Ok(())
    }
    pub fn key(&self, writer: &str, part: usize) -> Result<String> {
        self.validate()?;
        if !hex(writer, 64) || part >= self.parts {
            return Err("portable payload part");
        }
        Ok(format!("writer/{writer}/blob/{}/{part}", self.sha256))
    }
    pub fn part_size(&self, part: usize) -> Result<usize> {
        self.validate()?;
        if part >= self.parts {
            return Err("portable payload part");
        }
        Ok((self.bytes - part * CHUNK_BYTES).min(CHUNK_BYTES))
    }
    pub fn verify(&self, bytes: &[u8]) -> Result<()> {
        self.validate()?;
        if bytes.len() != self.bytes || digest(bytes) != self.sha256 {
            return Err("portable payload digest");
        }
        Ok(())
    }
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(
    tag = "kind",
    content = "value",
    rename_all = "snake_case",
    deny_unknown_fields
)]
pub enum RecordValue {
    Package(BlobRef),
    Enabled(bool),
    AutoRun(bool),
    Setting(Value),
    SettingBlob(BlobRef),
    /// An explicitly recorded deletion intent. A consumer must not interpret
    /// absent records or an unavailable writer as deletion.
    Tombstone,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Entry {
    pub clock: Clock,
    pub value: RecordValue,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct WriterIndex {
    pub version: u8,
    pub account: String,
    pub writer: String,
    pub sequence: u64,
    pub records: BTreeMap<String, Entry>,
}

fn credential_field(name: &str) -> bool {
    let name = name.to_ascii_lowercase().replace(['_', '-', '.', ' '], "");
    matches!(
        name.as_str(),
        "password"
            | "passwd"
            | "passphrase"
            | "token"
            | "accesstoken"
            | "refreshtoken"
            | "idtoken"
            | "apikey"
            | "secret"
            | "clientsecret"
            | "privatekey"
            | "authorization"
            | "cookie"
            | "cookies"
            | "bearer"
            | "credential"
            | "credentials"
            | "sessiontoken"
            | "sessionid"
    )
}
fn portable_setting(value: &Value) -> bool {
    match value {
        Value::Object(object) => object
            .iter()
            .all(|(key, value)| !credential_field(key) && portable_setting(value)),
        Value::Array(values) => values.iter().all(portable_setting),
        _ => true,
    }
}
pub fn setting_key(id: &str, name: &str) -> Result<String> {
    if !script_id(id) || name.is_empty() || name.len() > 1024 || credential_field(name) {
        return Err("nonportable script setting");
    }
    Ok(format!(
        "script/{id}/setting/{}",
        name.as_bytes()
            .iter()
            .map(|b| format!("{b:02x}"))
            .collect::<String>()
    ))
}
pub fn make_setting(value: Value) -> Result<(RecordValue, Option<Vec<u8>>)> {
    if !portable_setting(&value) {
        return Err("nonportable credential setting");
    }
    let bytes = serde_json::to_vec(&value).map_err(|_| "invalid setting")?;
    if bytes.len() <= MAX_INLINE_SETTING_BYTES {
        return Ok((RecordValue::Setting(value), None));
    }
    Ok((
        RecordValue::SettingBlob(BlobRef::from_bytes(&bytes)?),
        Some(bytes),
    ))
}
pub fn decode_setting_blob(reference: &BlobRef, bytes: &[u8]) -> Result<Value> {
    reference.verify(bytes)?;
    let value: Value = serde_json::from_slice(bytes).map_err(|_| "invalid setting payload")?;
    if !portable_setting(&value) {
        return Err("nonportable credential setting");
    }
    Ok(value)
}
fn setting_name_hex(name: &str) -> bool {
    if name.is_empty() || name.len() > 2048 || name.len() % 2 != 0 || !hex(name, name.len()) {
        return false;
    }
    let bytes: Vec<u8> = (0..name.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&name[i..i + 2], 16).unwrap())
        .collect();
    std::str::from_utf8(&bytes).is_ok_and(|s| !s.is_empty() && !credential_field(s))
}
fn valid_record(key: &str, value: &RecordValue) -> bool {
    let parts: Vec<_> = key.split('/').collect();
    match (parts.as_slice(), value) {
        (["auto_run"], RecordValue::AutoRun(_)) => true,
        (["script", id, "package"], RecordValue::Package(blob)) => {
            script_id(id) && blob.validate().is_ok()
        }
        (["script", id, "enabled"], RecordValue::Enabled(_)) => script_id(id),
        (["script", id, "setting", name], RecordValue::Setting(value)) => {
            script_id(id)
                && setting_name_hex(name)
                && portable_setting(value)
                && serde_json::to_vec(value)
                    .is_ok_and(|bytes| bytes.len() <= MAX_INLINE_SETTING_BYTES)
        }
        (["script", id, "setting", name], RecordValue::SettingBlob(blob)) => {
            script_id(id)
                && setting_name_hex(name)
                && blob.validate().is_ok()
                && blob.bytes > MAX_INLINE_SETTING_BYTES
        }
        (["script", id, "package" | "enabled"], RecordValue::Tombstone) => script_id(id),
        (["script", id, "setting", name], RecordValue::Tombstone) => {
            script_id(id) && setting_name_hex(name)
        }
        _ => false,
    }
}
fn valid_clock(clock: &Clock) -> bool {
    !clock.is_empty()
        && clock.len() <= MAX_WRITERS
        && clock.iter().all(|(id, n)| hex(id, 64) && *n > 0)
}
impl WriterIndex {
    pub fn empty(account: String, writer: String) -> Result<Self> {
        let index = Self {
            version: 1,
            account,
            writer,
            sequence: 0,
            records: BTreeMap::new(),
        };
        index.validate()?;
        Ok(index)
    }
    pub fn key(&self) -> Result<String> {
        self.validate()?;
        Ok(format!("writer/{}/index", self.writer))
    }
    pub fn validate(&self) -> Result<()> {
        if self.version != 1
            || !hex(&self.account, 64)
            || !hex(&self.writer, 64)
            || self.records.len() > MAX_RECORDS
            || (self.sequence == 0 && !self.records.is_empty())
        {
            return Err("portable writer identity");
        }
        let mut own_versions = BTreeSet::new();
        for (key, entry) in &self.records {
            let own = entry.clock.get(&self.writer).copied().unwrap_or(0);
            if !valid_record(key, &entry.value)
                || !valid_clock(&entry.clock)
                || own == 0
                || own > self.sequence
                || !own_versions.insert(own)
            {
                return Err("portable writer record");
            }
        }
        Ok(())
    }
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Candidate {
    pub writer: String,
    pub entry: Entry,
}
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Resolution {
    pub clock: Clock,
    pub candidates: Vec<Candidate>,
}
impl Resolution {
    pub fn value(&self) -> Option<&RecordValue> {
        let first = &self.candidates.first()?.entry.value;
        self.candidates
            .iter()
            .all(|c| &c.entry.value == first)
            .then_some(first)
    }
}

fn validate_resolution(key: &str, resolution: &Resolution) -> Result<()> {
    if resolution.candidates.is_empty()
        || resolution.candidates.len() > MAX_WRITERS
        || !valid_clock(&resolution.clock)
    {
        return Err("invalid observed portable revision");
    }
    let mut writers = BTreeSet::new();
    let mut clock = BTreeMap::new();
    for candidate in &resolution.candidates {
        let entry = &candidate.entry;
        if !hex(&candidate.writer, 64)
            || !writers.insert(&candidate.writer)
            || !valid_clock(&entry.clock)
            || !entry.clock.contains_key(&candidate.writer)
            || !valid_record(key, &entry.value)
        {
            return Err("invalid observed portable candidate");
        }
        if resolution.candidates.iter().any(|other| {
            dominates(&other.entry.clock, &entry.clock)
                || (other.entry.clock == entry.clock && other.entry.value != entry.value)
        }) {
            return Err("invalid observed portable heads");
        }
        joined(&mut clock, &entry.clock);
    }
    if clock != resolution.clock {
        return Err("invalid observed portable clock");
    }
    Ok(())
}

fn joined(clock: &mut Clock, other: &Clock) {
    for (writer, version) in other {
        let current = clock.entry(writer.clone()).or_default();
        *current = (*current).max(*version);
    }
}
fn dominates(clock: &Clock, other: &Clock) -> bool {
    other
        .iter()
        .all(|(writer, n)| clock.get(writer).unwrap_or(&0) >= n)
        && clock != other
}
pub fn merge(account: &str, indexes: &[WriterIndex]) -> Result<BTreeMap<String, Resolution>> {
    if !hex(account, 64) || indexes.len() > MAX_WRITERS {
        return Err("portable account identity");
    }
    let mut writers = BTreeSet::new();
    let mut candidates: BTreeMap<String, Vec<Candidate>> = BTreeMap::new();
    for index in indexes {
        index.validate()?;
        if index.account != account || !writers.insert(index.writer.as_str()) {
            return Err("portable writer mismatch");
        }
        for (key, entry) in &index.records {
            candidates.entry(key.clone()).or_default().push(Candidate {
                writer: index.writer.clone(),
                entry: entry.clone(),
            });
        }
    }
    candidates
        .into_iter()
        .map(|(key, mut rows)| {
            // Equal causal clocks cannot claim different values. Retain all
            // incomparable heads, including equal-valued concurrent edits.
            for (i, a) in rows.iter().enumerate() {
                if rows[..i]
                    .iter()
                    .any(|b| a.entry.clock == b.entry.clock && a.entry.value != b.entry.value)
                {
                    return Err("conflicting portable revision");
                }
            }
            let clocks: Vec<_> = rows.iter().map(|row| row.entry.clock.clone()).collect();
            rows.retain(|row| {
                !clocks
                    .iter()
                    .any(|clock| dominates(clock, &row.entry.clock))
            });
            rows.sort_by(|a, b| a.writer.cmp(&b.writer));
            let mut clock = BTreeMap::new();
            for row in &rows {
                joined(&mut clock, &row.entry.clock);
            }
            Ok((
                key,
                Resolution {
                    clock,
                    candidates: rows,
                },
            ))
        })
        .collect()
}

/// Retain the last accepted writer index across unavailable peers. An older
/// index is not permission to forget a known operation or a concurrent edit.
pub fn accept_index(previous: Option<&WriterIndex>, next: &WriterIndex) -> Result<bool> {
    next.validate()?;
    let Some(previous) = previous else {
        return Ok(true);
    };
    previous.validate()?;
    if next.account != previous.account || next.writer != previous.writer {
        return Err("portable writer identity changed");
    }
    if next.sequence < previous.sequence {
        return Err("portable writer rollback");
    }
    if next.sequence == previous.sequence {
        return if next == previous {
            Ok(false)
        } else {
            Err("portable writer revision changed")
        };
    }
    for (key, old) in &previous.records {
        let new = next
            .records
            .get(key)
            .ok_or("portable writer omitted a prior record")?;
        if new != old && !dominates(&new.clock, &old.clock) {
            return Err("portable writer record rollback");
        }
    }
    Ok(true)
}

/// Only a real local edit (or an explicit conflict choice) advances the
/// writer. Initial device observation is not permission to publish every
/// local default; a migration owner decides which actual keys are authored.
pub fn author(
    index: &mut WriterIndex,
    key: String,
    value: RecordValue,
    observed: Option<&Resolution>,
    explicit_conflict_choice: bool,
) -> Result<bool> {
    index.validate()?;
    if !valid_record(&key, &value) {
        return Err("invalid portable edit");
    }
    if let Some(resolution) = observed {
        validate_resolution(&key, resolution)?;
        if resolution.value().is_none() && !explicit_conflict_choice {
            return Err("portable conflict requires review");
        }
        if resolution.value() == Some(&value) {
            return Ok(false);
        }
    } else if index
        .records
        .get(&key)
        .is_some_and(|entry| entry.value == value)
    {
        return Ok(false);
    }
    let mut clock = observed.map(|r| r.clock.clone()).unwrap_or_default();
    if let Some(entry) = index.records.get(&key) {
        joined(&mut clock, &entry.clock);
    }
    let next = index
        .sequence
        .max(clock.get(&index.writer).copied().unwrap_or(0))
        .checked_add(1)
        .ok_or("portable writer counter exhausted")?;
    clock.insert(index.writer.clone(), next);
    let mut candidate = index.clone();
    candidate.sequence = next;
    candidate.records.insert(key, Entry { clock, value });
    candidate.validate()?;
    *index = candidate;
    Ok(true)
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(
    tag = "kind",
    content = "value",
    rename_all = "snake_case",
    deny_unknown_fields
)]
pub enum IndexBody {
    Inline(WriterIndex),
    Blob(BlobRef),
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct IndexHead {
    pub version: u8,
    pub account: String,
    pub writer: String,
    pub sequence: u64,
    pub body: IndexBody,
}
impl IndexHead {
    /// Small indexes are one existing KV value. Only a genuinely large index
    /// uses the same content-addressed chunk format as large script payloads.
    pub fn encode(index: &WriterIndex) -> Result<(Vec<u8>, Option<Vec<u8>>)> {
        index.validate()?;
        let mut head = Self {
            version: 1,
            account: index.account.clone(),
            writer: index.writer.clone(),
            sequence: index.sequence,
            body: IndexBody::Inline(index.clone()),
        };
        let inline = serde_json::to_vec(&head).map_err(|_| "portable index encoding")?;
        if inline.len() <= CHUNK_BYTES {
            return Ok((inline, None));
        }
        let body = serde_json::to_vec(index).map_err(|_| "portable index encoding")?;
        head.body = IndexBody::Blob(BlobRef::from_bytes(&body)?);
        let head = serde_json::to_vec(&head).map_err(|_| "portable index head")?;
        if head.len() > CHUNK_BYTES {
            return Err("portable index head size");
        }
        Ok((head, Some(body)))
    }
    pub fn decode(bytes: &[u8], account: &str, writer: &str) -> Result<Self> {
        if bytes.len() > CHUNK_BYTES {
            return Err("portable index head size");
        }
        let head: Self = serde_json::from_slice(bytes).map_err(|_| "portable index head")?;
        if head.version != 1
            || head.account != account
            || head.writer != writer
            || !hex(account, 64)
            || !hex(writer, 64)
        {
            return Err("portable index owner");
        }
        match &head.body {
            IndexBody::Inline(index) => head.verify(index)?,
            IndexBody::Blob(blob) => blob.validate()?,
        }
        Ok(head)
    }
    pub fn verify(&self, index: &WriterIndex) -> Result<()> {
        index.validate()?;
        if index.account != self.account
            || index.writer != self.writer
            || index.sequence != self.sequence
        {
            return Err("portable index identity changed");
        }
        Ok(())
    }
    pub fn open_blob(&self, bytes: &[u8]) -> Result<WriterIndex> {
        let IndexBody::Blob(blob) = &self.body else {
            return Err("portable index body");
        };
        blob.verify(bytes)?;
        let index = serde_json::from_slice(bytes).map_err(|_| "portable index body")?;
        self.verify(&index)?;
        Ok(index)
    }
}

/// Shared pure request surface for the two local UI runtimes. It cannot
/// contact a Provider, inspect profiles, execute scripts, or read files.
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct JournalEdit {
    value: RecordValue,
    observed: Option<Resolution>,
    #[serde(default)]
    explicit_conflict_choice: bool,
}

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
enum PlanRequest {
    Empty {
        account: String,
        writer: String,
    },
    Merge {
        account: String,
        indexes: Vec<WriterIndex>,
    },
    Author {
        index: WriterIndex,
        key: String,
        value: RecordValue,
        observed: Option<Resolution>,
        #[serde(default)]
        explicit_conflict_choice: bool,
    },
    AuthorBatch {
        index: WriterIndex,
        indexes: Vec<WriterIndex>,
        edits: BTreeMap<String, RecordValue>,
    },
    AuthorJournal {
        index: WriterIndex,
        edits: BTreeMap<String, JournalEdit>,
    },
    Settings {
        id: String,
        settings: BTreeMap<String, Value>,
    },
    AcceptIndex {
        previous: Option<WriterIndex>,
        next: WriterIndex,
    },
    SettingKey {
        id: String,
        name: String,
    },
    SettingValue {
        value: Value,
    },
    ReadSettingBlob {
        reference: BlobRef,
        text: String,
    },
    EncodeIndex {
        index: WriterIndex,
    },
    DecodeHead {
        account: String,
        writer: String,
        text: String,
    },
    OpenIndex {
        head: IndexHead,
        text: String,
    },
}
pub fn plan(request: Value) -> Result<Value> {
    use serde_json::json;
    let request: PlanRequest =
        serde_json::from_value(request).map_err(|_| "invalid portable plan")?;
    let encode = |bytes: Vec<u8>| String::from_utf8(bytes).map_err(|_| "invalid portable UTF8");
    Ok(match request {
        PlanRequest::Empty { account, writer } => json!(WriterIndex::empty(account, writer)?),
        PlanRequest::Merge { account, indexes } => {
            let resolutions = merge(&account, &indexes)?;
            let records: BTreeMap<_, _> = resolutions
                .into_iter()
                .map(|(key, resolution)| {
                    let value = resolution.value().cloned();
                    (key, json!({"resolution":resolution,"value":value}))
                })
                .collect();
            json!(records)
        }
        PlanRequest::Author {
            mut index,
            key,
            value,
            observed,
            explicit_conflict_choice,
        } => {
            let changed = author(
                &mut index,
                key,
                value,
                observed.as_ref(),
                explicit_conflict_choice,
            )?;
            json!({"changed":changed,"index":index})
        }
        PlanRequest::AuthorBatch {
            mut index,
            indexes,
            edits,
        } => {
            if edits.len() > MAX_RECORDS {
                return Err("portable edit count");
            }
            let observed = merge(&index.account, &indexes)?;
            let mut changed = false;
            let mut conflicts = Vec::new();
            for (key, value) in edits {
                if observed
                    .get(&key)
                    .is_some_and(|resolution| resolution.value().is_none())
                {
                    conflicts.push(key);
                    continue;
                }
                changed |= author(&mut index, key.clone(), value, observed.get(&key), false)?;
            }
            json!({"changed":changed,"index":index,"conflicts":conflicts})
        }
        PlanRequest::AuthorJournal { mut index, edits } => {
            if edits.len() > MAX_RECORDS {
                return Err("portable edit count");
            }
            let mut changed = false;
            let mut conflicts = Vec::new();
            for (key, edit) in edits {
                if !edit.explicit_conflict_choice
                    && edit
                        .observed
                        .as_ref()
                        .is_some_and(|resolution| resolution.value().is_none())
                {
                    validate_resolution(&key, edit.observed.as_ref().unwrap())?;
                    conflicts.push(key);
                    continue;
                }
                if edit.explicit_conflict_choice {
                    let resolution = edit
                        .observed
                        .as_ref()
                        .ok_or("portable conflict choice missing")?;
                    if resolution.value().is_some()
                        || !resolution
                            .candidates
                            .iter()
                            .any(|candidate| candidate.entry.value == edit.value)
                        || matches!(edit.value, RecordValue::Tombstone)
                    {
                        return Err("portable conflict choice changed");
                    }
                }
                changed |= author(
                    &mut index,
                    key,
                    edit.value,
                    edit.observed.as_ref(),
                    edit.explicit_conflict_choice,
                )?;
            }
            json!({"changed":changed,"index":index,"conflicts":conflicts})
        }
        PlanRequest::Settings { id, settings } => {
            if !script_id(&id) || settings.len() > MAX_RECORDS {
                return Err("portable script settings");
            }
            let mut records = BTreeMap::new();
            let mut blobs = BTreeMap::new();
            let mut excluded = 0usize;
            for (name, value) in settings {
                let Ok(key) = setting_key(&id, &name) else {
                    excluded += 1;
                    continue;
                };
                if !portable_setting(&value) {
                    excluded += 1;
                    continue;
                }
                let (record, blob) = make_setting(value)?;
                if let Some(blob) = blob {
                    let RecordValue::SettingBlob(reference) = &record else {
                        return Err("portable setting payload");
                    };
                    blobs.insert(reference.sha256.clone(), encode(blob)?);
                }
                records.insert(key, record);
            }
            json!({"records":records,"blobs":blobs,"excluded":excluded})
        }
        PlanRequest::AcceptIndex { previous, next } => {
            json!({"changed":accept_index(previous.as_ref(),&next)?})
        }
        PlanRequest::SettingKey { id, name } => json!({"key":setting_key(&id,&name)?}),
        PlanRequest::SettingValue { value } => {
            let (value, blob) = make_setting(value)?;
            json!({"value":value,"blob":blob.map(encode).transpose()?})
        }
        PlanRequest::ReadSettingBlob { reference, text } => {
            json!({"value":decode_setting_blob(&reference,text.as_bytes())?})
        }
        PlanRequest::EncodeIndex { index } => {
            let (head, body) = IndexHead::encode(&index)?;
            json!({"head":encode(head)?,"blob":body.map(encode).transpose()?})
        }
        PlanRequest::DecodeHead {
            account,
            writer,
            text,
        } => json!(IndexHead::decode(text.as_bytes(), &account, &writer)?),
        PlanRequest::OpenIndex { head, text } => json!(head.open_blob(text.as_bytes())?),
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    fn ids() -> (String, String, String) {
        ("a".repeat(64), "b".repeat(64), "c".repeat(64))
    }
    fn setting(n: i64) -> RecordValue {
        RecordValue::Setting(Value::from(n))
    }
    fn key(name: &str) -> String {
        setting_key(&format!("codex-{}", "1".repeat(40)), name).unwrap()
    }
    #[test]
    fn distinct_settings_merge_and_same_key_conflict_retains_both() {
        let (account, a, b) = ids();
        let mut left = WriterIndex::empty(account.clone(), a).unwrap();
        let mut right = WriterIndex::empty(account.clone(), b).unwrap();
        author(&mut left, key("alpha"), setting(1), None, false).unwrap();
        author(&mut right, key("beta"), setting(2), None, false).unwrap();
        author(&mut left, key("same"), setting(10), None, false).unwrap();
        author(&mut right, key("same"), setting(20), None, false).unwrap();
        let merged = merge(&account, &[left.clone(), right.clone()]).unwrap();
        assert_eq!(merged[&key("alpha")].value(), Some(&setting(1)));
        assert_eq!(merged[&key("beta")].value(), Some(&setting(2)));
        let conflict = &merged[&key("same")];
        assert_eq!(conflict.candidates.len(), 2);
        assert_eq!(conflict.value(), None);
        assert!(author(&mut left, key("same"), setting(10), Some(conflict), false).is_err());
        assert!(author(&mut left, key("same"), setting(10), Some(conflict), true).unwrap());
        assert_eq!(
            merge(&account, &[right, left]).unwrap()[&key("same")].value(),
            Some(&setting(10))
        );
    }
    #[test]
    fn desktop_seed_mobile_only_and_concurrent_definitions_are_preserved() {
        let (account, a, b) = ids();
        let mut desktop = WriterIndex::empty(account.clone(), a).unwrap();
        let mut mobile = WriterIndex::empty(account.clone(), b).unwrap();
        let script = |n: &str| format!("script/codex-{}/package", n.repeat(40));
        let package = |bytes: &[u8]| RecordValue::Package(BlobRef::from_bytes(bytes).unwrap());
        let current = package(b"desktop current");
        let mobile_only = package(b"Android-only definition");
        let key = script("1");
        author(&mut desktop, key.clone(), current.clone(), None, false).unwrap();
        let seed = merge(&account, &[desktop.clone()]).unwrap();
        assert_eq!(seed[&key].value(), Some(&current));
        author(&mut mobile, script("2"), mobile_only.clone(), None, false).unwrap();
        let desktop_edit = package(b"desktop concurrent edit");
        let mobile_edit = package(b"Android concurrent edit");
        author(
            &mut desktop,
            key.clone(),
            desktop_edit.clone(),
            Some(&seed[&key]),
            false,
        )
        .unwrap();
        author(
            &mut mobile,
            key.clone(),
            mobile_edit.clone(),
            Some(&seed[&key]),
            false,
        )
        .unwrap();
        let merged = merge(&account, &[desktop, mobile]).unwrap();
        assert_eq!(merged[&script("2")].value(), Some(&mobile_only));
        assert_eq!(merged[&key].value(), None);
        let candidates = &merged[&key].candidates;
        assert_eq!(candidates.len(), 2);
        assert!(candidates.iter().any(|c| c.entry.value == desktop_edit));
        assert!(candidates.iter().any(|c| c.entry.value == mobile_edit));
    }

    #[test]
    fn explicit_journal_choice_only_joins_exact_retained_candidate() {
        use serde_json::json;
        let (account, a, b) = ids();
        let mut first = WriterIndex::empty(account.clone(), a).unwrap();
        let mut second = WriterIndex::empty(account.clone(), b).unwrap();
        let k = key("chosen");
        author(&mut first, k.clone(), setting(10), None, false).unwrap();
        author(&mut second, k.clone(), setting(20), None, false).unwrap();
        let conflict = merge(&account, &[first.clone(), second.clone()])
            .unwrap()
            .remove(&k)
            .unwrap();
        let request = |value| json!({"op":"author_journal","index":first,"edits":{k.clone():{"value":value,"observed":conflict,"explicit_conflict_choice":true}}});
        assert!(plan(request(setting(30))).is_err());
        assert!(plan(request(RecordValue::Tombstone)).is_err());
        let result = plan(request(setting(20))).unwrap();
        let selected: WriterIndex = serde_json::from_value(result["index"].clone()).unwrap();
        assert_eq!(
            merge(&account, &[selected, second]).unwrap()[&k].value(),
            Some(&setting(20))
        );
    }

    #[test]
    fn edit_time_context_does_not_claim_later_remote_revision() {
        let (account, a, b) = ids();
        let mut left = WriterIndex::empty(account.clone(), a).unwrap();
        let mut right = WriterIndex::empty(account.clone(), b).unwrap();
        let k = key("late");
        author(&mut left, k.clone(), setting(1), None, false).unwrap();
        let seen = merge(&account, &[left.clone()]).unwrap();
        author(&mut right, k.clone(), setting(2), Some(&seen[&k]), false).unwrap();
        // Local user edited while only revision 1 was observed. Do not join
        // right's later revision just because it arrived before publishing.
        author(&mut left, k.clone(), setting(3), Some(&seen[&k]), false).unwrap();
        let merged = merge(&account, &[left, right]).unwrap();
        assert_eq!(merged[&k].value(), None);
        assert_eq!(merged[&k].candidates.len(), 2);
    }

    #[test]
    fn same_value_concurrent_and_absent_remote_never_delete() {
        let (account, a, b) = ids();
        let mut left = WriterIndex::empty(account.clone(), a).unwrap();
        let mut right = WriterIndex::empty(account.clone(), b).unwrap();
        author(&mut left, key("same"), setting(1), None, false).unwrap();
        author(&mut right, key("same"), setting(1), None, false).unwrap();
        let merged = merge(&account, &[left.clone(), right]).unwrap();
        assert_eq!(merged[&key("same")].value(), Some(&setting(1)));
        assert_eq!(merged[&key("same")].clock.len(), 2);
        assert_eq!(
            merge(&account, &[left]).unwrap()[&key("same")].value(),
            Some(&setting(1))
        );
        assert!(merge(&account, &[]).unwrap().is_empty());
    }
    #[test]
    fn stale_writer_or_missing_prior_record_cannot_erase_known_conflict() {
        let (account, a, _) = ids();
        let mut old = WriterIndex::empty(account, a).unwrap();
        author(&mut old, key("x"), setting(1), None, false).unwrap();
        let mut next = old.clone();
        author(&mut next, key("y"), setting(2), None, false).unwrap();
        assert_eq!(accept_index(Some(&old), &next), Ok(true));
        assert_eq!(accept_index(Some(&next), &next), Ok(false));
        assert!(accept_index(Some(&next), &old).is_err());
        let mut missing = next.clone();
        missing.sequence += 1;
        missing.records.remove(&key("x"));
        assert!(accept_index(Some(&next), &missing).is_err());
    }
    #[test]
    fn exact_blob_and_index_owner_and_credential_guard() {
        let (account, a, b) = ids();
        let index = WriterIndex::empty(account.clone(), a.clone()).unwrap();
        let (head, body) = IndexHead::encode(&index).unwrap();
        assert!(body.is_none());
        assert!(IndexHead::decode(&head, &account, &b).is_err());
        assert!(IndexHead::decode(&head, &account, &a).is_ok());
        let bytes = vec![42; CHUNK_BYTES + 1];
        let blob = BlobRef::from_bytes(&bytes).unwrap();
        assert_eq!(blob.parts, 2);
        assert_eq!(blob.part_size(1), Ok(1));
        assert!(blob.verify(&bytes).is_ok());
        assert!(blob.verify(&bytes[..1]).is_err());
        assert!(blob.key(&a, 2).is_err());
        assert!(setting_key(&format!("codex-{}", "1".repeat(40)), "api_key").is_err());
        assert!(make_setting(serde_json::json!({"nested":{"access_token":"synthetic"}})).is_err());
    }
}
