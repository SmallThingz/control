use serde::{Deserialize, Serialize};

const MAX_JSON_BYTES: usize = 8192;

#[derive(Clone, Copy, Debug, Deserialize, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum RequestOperation {
    Show,
    Status,
    Cancel,
}

#[derive(Clone, Copy, Debug, Deserialize, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum RequestKind {
    Message,
    Approval,
}

#[derive(Clone, Copy, Debug, Default, Deserialize, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum RequestDelivery {
    #[default]
    Notification,
    Overlay,
}

fn default_timeout() -> u32 {
    300
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
pub enum UserRequest {
    Show {
        title: String,
        message: String,
        kind: RequestKind,
        #[serde(default)]
        delivery: RequestDelivery,
        #[serde(default = "default_timeout")]
        timeout_seconds: u32,
    },
    Status {
        request_id: String,
    },
    Cancel {
        request_id: String,
    },
}

impl UserRequest {
    pub fn operation(&self) -> RequestOperation {
        match self {
            Self::Show { .. } => RequestOperation::Show,
            Self::Status { .. } => RequestOperation::Status,
            Self::Cancel { .. } => RequestOperation::Cancel,
        }
    }

    pub fn valid(&self) -> bool {
        bounded(self)
            && match self {
                Self::Show {
                    title,
                    message,
                    timeout_seconds,
                    ..
                } => {
                    (1..=120).contains(&title.chars().count())
                        && !title.trim().is_empty()
                        && !title.chars().any(|c| c.is_control() || bidi_control(c))
                        && (1..=4000).contains(&message.chars().count())
                        && !message.trim().is_empty()
                        && !message.chars().any(|c| {
                            bidi_control(c) || (c.is_control() && !matches!(c, '\n' | '\t'))
                        })
                        && (30..=3600).contains(timeout_seconds)
                }
                Self::Status { request_id } | Self::Cancel { request_id } => valid_id(request_id),
            }
    }
}

#[derive(Clone, Copy, Debug, Deserialize, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum RequestState {
    Pending,
    Accepted,
    Rejected,
    Acknowledged,
    Dismissed,
    Cancelled,
    Expired,
}

#[derive(Clone, Debug, Deserialize, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct RequestValue {
    request_id: String,
    state: RequestState,
    delivery: RequestDelivery,
}

#[derive(Clone, Copy, Debug, Deserialize, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum RequestError {
    Disabled,
    NotFound,
    NotificationDenied,
    OverlayDenied,
    Busy,
    InvalidRequest,
}

#[derive(Clone, Debug, Deserialize, PartialEq, Serialize)]
#[serde(tag = "status", rename_all = "snake_case", deny_unknown_fields)]
pub enum UserRequestResult {
    Ok {
        op: RequestOperation,
        value: RequestValue,
    },
    Error {
        op: RequestOperation,
        error: RequestError,
    },
}

impl UserRequestResult {
    pub fn valid(&self, request: &UserRequest) -> bool {
        if !bounded(self) {
            return false;
        }
        match self {
            Self::Error { op, .. } => *op == request.operation(),
            Self::Ok { op, value } => {
                if *op != request.operation() || !valid_id(&value.request_id) {
                    return false;
                }
                match request {
                    UserRequest::Show { .. } => value.state == RequestState::Pending,
                    UserRequest::Status { request_id } => value.request_id == *request_id,
                    UserRequest::Cancel { request_id } => {
                        value.request_id == *request_id && value.state != RequestState::Pending
                    }
                }
            }
        }
    }
}

fn bidi_control(c: char) -> bool {
    matches!(c, '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}')
}

fn bounded(value: &impl Serialize) -> bool {
    serde_json::to_vec(value).is_ok_and(|bytes| bytes.len() <= MAX_JSON_BYTES)
}

fn valid_id(value: &str) -> bool {
    value.len() == 32
        && value
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{Value, json};

    fn show() -> Value {
        json!({"op":"show","title":"Export report?","message":"Save the selected report.","kind":"approval"})
    }

    #[test]
    fn defaults_are_explicit_on_phone_wire() {
        let request: UserRequest = serde_json::from_value(show()).unwrap();
        assert!(request.valid());
        let encoded = serde_json::to_value(request).unwrap();
        assert_eq!(encoded["delivery"], "notification");
        assert_eq!(encoded["timeout_seconds"], 300);
    }

    #[test]
    fn rejects_unknown_operations_fields_and_unbounded_payloads() {
        for op in ["approve", "reject", "respond"] {
            assert!(
                serde_json::from_value::<UserRequest>(json!({"op":op,"request_id":"0".repeat(32)}))
                    .is_err()
            );
        }
        let mut extra = show();
        extra["script"] = json!("execute()");
        assert!(serde_json::from_value::<UserRequest>(extra).is_err());
        for (field, value) in [
            ("title", json!(" ")),
            ("title", json!("a".repeat(121))),
            ("title", json!("bad\nheading")),
            ("title", json!("bad\u{202e}title")),
            ("message", json!("")),
            ("message", json!("x".repeat(4001))),
            ("message", json!("bad\u{0}text")),
            ("message", json!("bad\u{2066}text")),
            ("timeout_seconds", json!(29)),
            ("timeout_seconds", json!(3601)),
            ("message", json!("🧪".repeat(3000))),
        ] {
            let mut input = show();
            input[field] = value;
            let request: UserRequest = serde_json::from_value(input).unwrap();
            assert!(!request.valid(), "{field}");
        }
        for id in ["", "1234", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"] {
            let request: UserRequest =
                serde_json::from_value(json!({"op":"status","request_id":id})).unwrap();
            assert!(!request.valid());
        }
    }

    #[test]
    fn result_is_bound_to_operation_and_request_id() {
        let id = "0123456789abcdef0123456789abcdef";
        let request: UserRequest =
            serde_json::from_value(json!({"op":"status","request_id":id})).unwrap();
        let valid = json!({"status":"ok","op":"status","value":{"request_id":id,"state":"accepted","delivery":"notification"}});
        assert!(
            serde_json::from_value::<UserRequestResult>(valid.clone())
                .unwrap()
                .valid(&request)
        );
        let mut wrong = valid.clone();
        wrong["value"]["request_id"] = json!("f".repeat(32));
        assert!(
            !serde_json::from_value::<UserRequestResult>(wrong)
                .unwrap()
                .valid(&request)
        );
        let mut wrong = valid.clone();
        wrong["op"] = json!("cancel");
        assert!(
            !serde_json::from_value::<UserRequestResult>(wrong)
                .unwrap()
                .valid(&request)
        );
        let cancel: UserRequest =
            serde_json::from_value(json!({"op":"cancel","request_id":id})).unwrap();
        let pending = json!({"status":"ok","op":"cancel","value":{"request_id":id,"state":"pending","delivery":"overlay"}});
        assert!(
            !serde_json::from_value::<UserRequestResult>(pending)
                .unwrap()
                .valid(&cancel)
        );
    }

    #[test]
    fn show_receipt_cannot_claim_user_approval() {
        let request: UserRequest = serde_json::from_value(show()).unwrap();
        for state in [
            "accepted",
            "rejected",
            "acknowledged",
            "dismissed",
            "cancelled",
            "expired",
        ] {
            let result: UserRequestResult =
                serde_json::from_value(json!({"status":"ok","op":"show","value":{
                    "request_id":"0".repeat(32),"state":state,"delivery":"notification"
                }}))
                .unwrap();
            assert!(!result.valid(&request));
        }
        let result: UserRequestResult =
            serde_json::from_value(json!({"status":"error","op":"show","error":"disabled"}))
                .unwrap();
        assert!(result.valid(&request));
    }
}
