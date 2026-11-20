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
}

impl ProcessStart {
    pub fn valid(&self) -> bool {
        self.yield_ms <= MAX_YIELD_MS && valid_limit(self.limit) && self.command.valid()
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

#[derive(Clone, Deserialize, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct ProcessOutput {
    text: String,
    cursor: u64,
    next_cursor: u64,
    lost_before: u64,
    running: bool,
    output_closed: bool,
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
        self.cursor == cursor.max(self.lost_before)
            && self.next_cursor <= MAX_JSON_INTEGER
            && raw_len <= limit
            && (raw_len == 0) == self.text.is_empty()
            && self.text.len() as u64 <= raw_len * 3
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
            (ProcessFrame::Started(output), None) => {
                output.valid(0, initial_limit) && output.accepted_seq.is_none()
            }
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
