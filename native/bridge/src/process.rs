use serde::{Deserialize, Deserializer, Serialize, de};

pub const DEFAULT_YIELD_MS: u64 = 1000;
pub const MAX_YIELD_MS: u64 = 5000;
pub const DEFAULT_READ_LIMIT: u64 = 8192;
pub const MAX_BYTES: usize = 16_384;
const MAX_FRAME_BYTES: usize = 28 * 1024;
const MAX_JSON_INTEGER: u64 = (1 << 53) - 1;

#[derive(Clone, Serialize)]
#[serde(untagged)]
pub enum ProcessAction {
    Start(ProcessStart),
    Io(ProcessIo),
}

#[derive(Clone, Serialize)]
pub struct ProcessStart {
    #[serde(flatten)]
    pub command: crate::state::ShellCommand,
    pub yield_ms: u64,
    pub limit: u64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
}

impl ProcessStart {
    pub fn valid(&self) -> bool {
        self.yield_ms <= MAX_YIELD_MS
            && valid_limit(self.limit)
            && self.command.valid()
            && self.agent.as_deref().is_none_or(|agent| {
                !agent.is_empty()
                    && agent.len() <= 64
                    && agent.trim() == agent
                    && agent.bytes().all(|byte| {
                        byte.is_ascii_alphanumeric()
                            || matches!(byte, b' ' | b'.' | b'_' | b'/' | b'@' | b'-')
                    })
            })
    }
}

#[derive(Clone, Serialize)]
pub struct ProcessIo {
    pub runner_id: String,
    #[serde(flatten)]
    pub input: ProcessInput,
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
pub enum ProcessInput {
    Read {
        cursor: u64,
        #[serde(skip_serializing_if = "Option::is_none")]
        limit: Option<u64>,
    },
    Write {
        seq: u64,
        text: String,
    },
    Eof {
        seq: u64,
    },
    Stop,
}

impl ProcessInput {
    pub fn valid(&self) -> bool {
        match self {
            Self::Read { cursor, limit } => {
                *cursor <= MAX_JSON_INTEGER && limit.is_none_or(valid_limit)
            }
            Self::Write { seq, text } => {
                *seq <= MAX_JSON_INTEGER && !text.is_empty() && text.len() <= MAX_BYTES
            }
            Self::Eof { seq } => *seq <= MAX_JSON_INTEGER,
            Self::Stop => true,
        }
    }
}

#[derive(Clone, Deserialize, PartialEq, Serialize)]
#[serde(tag = "type", rename_all = "snake_case", deny_unknown_fields)]
pub enum ProcessFrame {
    Started(ProcessOutput),
    Read(ProcessOutput),
    Ack {
        seq: u64,
    },
    Stopped {
        exit_code: Option<i32>,
        signal: Option<i32>,
    },
    Error {
        error: ProcessError,
    },
}

#[derive(Clone, PartialEq, Serialize)]
pub struct ProcessResult {
    pub runner_id: String,
    pub uid: u32,
    #[serde(flatten)]
    pub frame: ProcessFrame,
}

impl<'de> Deserialize<'de> for ProcessResult {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        let mut fields = serde_json::Map::deserialize(deserializer)?;
        let runner_id = fields
            .remove("runner_id")
            .ok_or_else(|| de::Error::missing_field("runner_id"))?;
        let uid = fields
            .remove("uid")
            .ok_or_else(|| de::Error::missing_field("uid"))?;
        Ok(Self {
            runner_id: serde_json::from_value(runner_id).map_err(de::Error::custom)?,
            uid: serde_json::from_value(uid).map_err(de::Error::custom)?,
            frame: serde_json::from_value(fields.into()).map_err(de::Error::custom)?,
        })
    }
}

#[derive(Clone, Copy, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum OutputEnd {
    Eof,
    ReadError,
}

fn deserialize_output_end<'de, D: Deserializer<'de>>(
    deserializer: D,
) -> Result<Option<OutputEnd>, D::Error> {
    let end = String::deserialize(deserializer)?;
    match end.as_str() {
        "eof" => Ok(Some(OutputEnd::Eof)),
        "read_error" => Ok(Some(OutputEnd::ReadError)),
        _ => Err(de::Error::unknown_variant(&end, &["eof", "read_error"])),
    }
}

#[derive(Clone, Deserialize, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct ProcessOutput {
    text: String,
    cursor: u64,
    next_cursor: u64,
    lost_before: u64,
    running: bool,
    output_closed: bool,
    #[serde(
        default,
        deserialize_with = "deserialize_output_end",
        skip_serializing_if = "Option::is_none"
    )]
    output_end: Option<OutputEnd>,
    accepted_seq: Option<u64>,
    delivered_seq: Option<u64>,
    input_error: Option<InputError>,
    exit_code: Option<i32>,
    signal: Option<i32>,
}

#[derive(Clone, Deserialize, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
struct InputError {
    seq: u64,
    error: InputFailure,
}

#[derive(Clone, Deserialize, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
enum InputFailure {
    WriteFailed,
}

#[derive(Clone, Deserialize, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum ProcessError {
    SpawnFailed,
    ReadPending,
    InvalidCursor,
    InvalidLimit,
    InputTooLarge,
    InvalidSequence,
    InputClosed,
    InputBusy,
}

impl ProcessOutput {
    fn valid(&self, cursor: u64, limit: u64) -> bool {
        let Some(raw_len) = self.next_cursor.checked_sub(self.cursor) else {
            return false;
        };
        let rendered_bytes = self.text.len() as u64;
        // A replacement character represents one to three source bytes. Every other scalar keeps its UTF-8 width.
        let replacements = self.text.matches(char::REPLACEMENT_CHARACTER).count() as u64;
        let min_source_bytes = rendered_bytes - 2 * replacements;
        self.cursor == cursor.max(self.lost_before)
            && self.next_cursor <= MAX_JSON_INTEGER
            && raw_len <= limit
            && (min_source_bytes..=rendered_bytes).contains(&raw_len)
            && (self.output_closed || self.output_end.is_none())
            && self.accepted_seq.is_none_or(|seq| seq <= MAX_JSON_INTEGER)
            && self
                .delivered_seq
                .is_none_or(|seq| self.accepted_seq.is_some_and(|accepted| seq <= accepted))
            && self.input_error.as_ref().is_none_or(|error| {
                self.accepted_seq.is_some_and(|seq| seq >= error.seq)
                    && self.delivered_seq.is_none_or(|seq| seq < error.seq)
            })
            && if self.running {
                self.exit_code.is_none() && self.signal.is_none()
            } else {
                valid_exit(self.exit_code, self.signal)
            }
    }

    pub fn exited(&self) -> bool {
        !self.running && self.output_closed
    }

    pub fn released_frame(&self, input: &ProcessInput) -> Option<ProcessFrame> {
        match input {
            ProcessInput::Read { cursor, .. } if *cursor <= self.next_cursor => {
                let mut page = self.clone();
                page.lost_before = self.next_cursor;
                Some(ProcessFrame::Read(page))
            }
            ProcessInput::Read { .. } => Some(ProcessFrame::Error {
                error: ProcessError::InvalidCursor,
            }),
            ProcessInput::Stop => Some(ProcessFrame::Stopped {
                exit_code: self.exit_code,
                signal: self.signal,
            }),
            _ => None,
        }
    }

    pub fn drain_progress(&self, covered: u64, requested: u64) -> (u64, bool) {
        let drained = self.exited()
            && requested == covered
            && self.cursor == requested
            && self.next_cursor == self.cursor;
        // A clamped page reports which earlier bytes have already left the ring.
        let through = if self.cursor <= covered.max(self.lost_before) {
            covered.max(self.next_cursor)
        } else {
            covered
        };
        (through, drained)
    }
}

fn valid_exit(exit_code: Option<i32>, signal: Option<i32>) -> bool {
    match (exit_code, signal) {
        (Some(code), None) => (0..=255).contains(&code),
        (None, Some(signal)) => (1..=64).contains(&signal),
        _ => false,
    }
}

fn valid_limit(limit: u64) -> bool {
    (4..=MAX_BYTES as u64).contains(&limit)
}

impl ProcessResult {
    pub fn valid(
        &self,
        target: &str,
        runner_id: &str,
        initial_limit: u64,
        input: Option<&ProcessInput>,
    ) -> bool {
        if self.runner_id != runner_id
            || !match target {
                "android" | "termux" => (10_000..=i32::MAX as u32).contains(&self.uid),
                "shizuku" => matches!(self.uid, 0 | 2000),
                "root" => self.uid == 0,
                _ => false,
            }
            || !serde_json::to_vec(&self.frame).is_ok_and(|frame| frame.len() <= MAX_FRAME_BYTES)
        {
            return false;
        }
        match (&self.frame, input) {
            (
                ProcessFrame::Error {
                    error: ProcessError::SpawnFailed,
                },
                None,
            ) => true,
            (ProcessFrame::Started(output), None) => {
                output.valid(0, initial_limit) && output.accepted_seq.is_none()
            }
            (
                ProcessFrame::Error {
                    error: ProcessError::ReadPending,
                },
                Some(ProcessInput::Read { .. }),
            ) => target == "termux",
            (ProcessFrame::Read(output), Some(ProcessInput::Read { cursor, limit })) => {
                output.valid(*cursor, limit.unwrap_or(DEFAULT_READ_LIMIT))
            }
            (
                ProcessFrame::Ack { seq: acknowledged },
                Some(ProcessInput::Write { seq, .. } | ProcessInput::Eof { seq }),
            ) => acknowledged == seq,
            (ProcessFrame::Stopped { exit_code, signal }, Some(ProcessInput::Stop)) => {
                valid_exit(*exit_code, *signal)
            }
            (
                ProcessFrame::Error {
                    error: ProcessError::InvalidCursor | ProcessError::InvalidLimit,
                },
                Some(ProcessInput::Read { .. }),
            ) => true,
            (
                ProcessFrame::Error {
                    error:
                        ProcessError::InputTooLarge
                        | ProcessError::InvalidSequence
                        | ProcessError::InputClosed
                        | ProcessError::InputBusy,
                },
                Some(ProcessInput::Write { .. } | ProcessInput::Eof { .. }),
            ) => true,
            _ => false,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn read_pending_reports_neither_output_progress_nor_other_operation_success() {
        let value =
            json!({"type":"error", "runner_id":"runner", "uid":10533, "error":"read_pending"});
        let report: ProcessResult = serde_json::from_value(value.clone()).unwrap();
        let read = ProcessInput::Read {
            cursor: 8,
            limit: None,
        };
        assert!(report.valid("termux", "runner", 0, Some(&read)));
        assert!(!report.valid("android", "runner", 0, Some(&read)));
        assert!(!report.valid("termux", "runner", 0, Some(&ProcessInput::Stop)));
        assert_eq!(serde_json::to_value(report).unwrap(), value);
    }

    #[test]
    fn receipt_cursors_count_source_bytes_for_the_rendered_text() {
        let input = ProcessInput::Read {
            cursor: 8,
            limit: Some(32),
        };
        for (text, allowed) in [
            ("", 0..=0),
            ("a", 1..=1),
            ("雪😀", 7..=7),
            ("�", 1..=3),
            ("雪�x�", 6..=10),
        ] {
            for raw_len in 0..=12 {
                let report: ProcessResult = serde_json::from_value(json!({
                    "type":"read", "runner_id":"runner", "uid":10001,
                    "text":text, "cursor":8, "next_cursor":8 + raw_len,
                    "lost_before":0, "running":true, "output_closed":false
                }))
                .unwrap();
                assert_eq!(
                    report.valid("android", "runner", 32, Some(&input)),
                    allowed.contains(&raw_len),
                    "{text:?} with {raw_len} source bytes"
                );
            }
        }
    }

    #[test]
    fn terminal_capture_disposition_is_optional_strict_and_survives_drain_replay() {
        let empty = json!({
            "type":"read", "runner_id":"runner", "uid":0, "text":"",
            "cursor":7, "next_cursor":7, "lost_before":0, "running":false,
            "output_closed":true, "exit_code":0
        });
        let read = ProcessInput::Read {
            cursor: 7,
            limit: None,
        };
        for end in [None, Some("eof"), Some("read_error")] {
            let mut value = empty.clone();
            if let Some(end) = end {
                value["output_end"] = json!(end);
            }
            let report: ProcessResult = serde_json::from_value(value).unwrap();
            assert!(report.valid("root", "runner", 0, Some(&read)));
            let ProcessFrame::Read(page) = report.frame else {
                panic!("expected read")
            };
            assert_eq!(page.drain_progress(7, 7), (7, true));
            let replay = serde_json::to_value(page.released_frame(&read).unwrap()).unwrap();
            assert_eq!(replay.get("output_end").and_then(|v| v.as_str()), end);
            assert_eq!(replay["exit_code"], 0);
            assert_eq!(replay["lost_before"], 7);
        }
        for invalid in [
            json!(null),
            json!(false),
            json!("unknown"),
            json!({}),
            json!({"eof":null}),
            json!({"read_error":null}),
        ] {
            let mut value = empty.clone();
            value["output_end"] = invalid;
            assert!(serde_json::from_value::<ProcessResult>(value).is_err());
        }
        let mut open = empty;
        open["output_closed"] = json!(false);
        open["output_end"] = json!("read_error");
        let report: ProcessResult = serde_json::from_value(open).unwrap();
        assert!(!report.valid("root", "runner", 0, Some(&read)));
    }
}
