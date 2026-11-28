use serde::{Deserialize, Deserializer, Serialize};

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
    Question,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct RequestOption {
    id: String,
    label: String,
}

#[derive(Clone, Copy, Debug, Default, Deserialize, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum RequestDelivery {
    Notification,
    #[default]
    Overlay,
}

fn default_timeout() -> u32 {
    300
}

// Optional fields may be omitted, but a supplied value must have its advertised type.
fn present<'de, D, T>(deserializer: D) -> Result<Option<T>, D::Error>
where
    D: Deserializer<'de>,
    T: Deserialize<'de>,
{
    T::deserialize(deserializer).map(Some)
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
pub enum UserRequest {
    Show {
        title: String,
        message: String,
        kind: RequestKind,
        #[serde(
            default,
            deserialize_with = "present",
            skip_serializing_if = "Option::is_none"
        )]
        options: Option<Vec<RequestOption>>,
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
                    kind,
                    options,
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
                        && match (kind, options) {
                            (RequestKind::Question, Some(options)) => {
                                options.len() <= 8
                                    && options.iter().enumerate().all(|(index, option)| {
                                        valid_option_id(&option.id)
                                            && valid_text(&option.label, 200, false)
                                            && options[..index]
                                                .iter()
                                                .all(|prior| prior.id != option.id)
                                    })
                            }
                            (_, None) => true,
                            _ => false,
                        }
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
    Answered,
}

#[derive(Clone, Debug, Deserialize, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct RequestAnswer {
    #[serde(
        default,
        deserialize_with = "present",
        skip_serializing_if = "Option::is_none"
    )]
    option_id: Option<String>,
    #[serde(
        default,
        deserialize_with = "present",
        skip_serializing_if = "Option::is_none"
    )]
    text: Option<String>,
}

impl RequestAnswer {
    fn valid(&self) -> bool {
        self.option_id.as_deref().is_none_or(valid_option_id)
            && self
                .text
                .as_deref()
                .is_none_or(|text| text.chars().count() <= 4000 && safe_text(text, true))
            && (self.option_id.is_some()
                || self
                    .text
                    .as_deref()
                    .is_some_and(|text| !text.trim().is_empty()))
    }
}

#[derive(Clone, Debug, Deserialize, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct RequestValue {
    request_id: String,
    state: RequestState,
    delivery: RequestDelivery,
    #[serde(
        default,
        deserialize_with = "present",
        skip_serializing_if = "Option::is_none"
    )]
    answer: Option<RequestAnswer>,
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
                // Android owns the original options and first-terminal-wins commit. A status
                // or cancel operation carries only its ID; keep the committed typed answer.
                if match (&value.state, &value.answer) {
                    (RequestState::Answered, Some(answer)) => !answer.valid(),
                    (RequestState::Answered, None) => true,
                    (_, Some(_)) => true,
                    (_, None) => false,
                } {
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

fn valid_option_id(value: &str) -> bool {
    (1..=64).contains(&value.len())
        && value
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'_' | b'-'))
}

fn safe_text(value: &str, multiline: bool) -> bool {
    !value
        .chars()
        .any(|c| bidi_control(c) || (c.is_control() && !(multiline && matches!(c, '\n' | '\t'))))
}

fn valid_text(value: &str, limit: usize, multiline: bool) -> bool {
    (1..=limit).contains(&value.chars().count())
        && !value.trim().is_empty()
        && safe_text(value, multiline)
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
        for kind in ["message", "approval", "question"] {
            let mut input = show();
            input["kind"] = json!(kind);
            let request: UserRequest = serde_json::from_value(input).unwrap();
            assert!(request.valid());
            let encoded = serde_json::to_value(request).unwrap();
            assert_eq!(encoded["delivery"], "overlay");
            assert_eq!(encoded["timeout_seconds"], 300);
            assert!(encoded.get("options").is_none());
        }
    }

    #[test]
    fn explicit_delivery_is_preserved_and_show_can_report_notification_fallback() {
        for kind in ["message", "approval", "question"] {
            for delivery in ["notification", "overlay"] {
                let mut input = show();
                input["kind"] = json!(kind);
                input["delivery"] = json!(delivery);
                let request: UserRequest = serde_json::from_value(input).unwrap();
                assert!(request.valid());
                assert_eq!(
                    serde_json::to_value(&request).unwrap()["delivery"],
                    delivery
                );
                let result: UserRequestResult = serde_json::from_value(json!({
                    "status":"ok","op":"show","value":{
                        "request_id":"0123456789abcdef0123456789abcdef",
                        "state":"pending","delivery":"notification"
                    }
                }))
                .unwrap();
                assert!(result.valid(&request));
                assert_eq!(
                    serde_json::to_value(result).unwrap()["value"]["delivery"],
                    "notification"
                );
            }
        }
    }

    fn question(options: Value) -> Value {
        let mut value = show();
        value["kind"] = json!("question");
        value["options"] = options;
        value
    }

    fn accepts_request(value: Value) -> bool {
        serde_json::from_value::<UserRequest>(value).is_ok_and(|request| request.valid())
    }

    fn answer_result(op: &str, answer: Value) -> Value {
        json!({"status":"ok","op":op,"value":{
            "request_id":"0123456789abcdef0123456789abcdef",
            "state":"answered","delivery":"overlay","answer":answer
        }})
    }

    fn operation(op: &str) -> UserRequest {
        serde_json::from_value(json!({"op":op,"request_id":"0123456789abcdef0123456789abcdef"}))
            .unwrap()
    }

    #[test]
    fn question_options_are_optional_and_preserve_stable_ids_and_labels() {
        let mut omitted = question(json!([]));
        omitted.as_object_mut().unwrap().remove("options");
        assert!(accepts_request(omitted));
        for options in [json!([]), json!([{"id":"choice_1-A","label":"多言語 😀"}])] {
            let request: UserRequest = serde_json::from_value(question(options.clone())).unwrap();
            assert!(request.valid());
            let encoded = serde_json::to_value(request).unwrap();
            assert_eq!(encoded["options"], options);
            assert_eq!(encoded["kind"], "question");
        }
    }

    #[test]
    fn question_option_limits_and_legacy_shapes_are_enforced() {
        let eight: Vec<_> = (0..8)
            .map(|id| json!({"id":id.to_string(),"label":"😀".repeat(200)}))
            .collect();
        assert!(accepts_request(question(json!(eight))));
        for options in [
            json!([{"id":"same","label":"First"},{"id":"same","label":"Second"}]),
            json!([{"id":"","label":"Label"}]),
            json!([{"id":"a".repeat(65),"label":"Label"}]),
            json!([{"id":"not an id","label":"Label"}]),
            json!([{"id":"é","label":"Label"}]),
            json!([{"id":"a","label":" \t"}]),
            json!([{"id":"a","label":"bad\nlabel"}]),
            json!([{"id":"a","label":"bad\u{202e}label"}]),
            json!([{"id":"a","label":"😀".repeat(201)}]),
            json!([{"id":"a","label":"Label","extra":true}]),
            json!([{"id":"a"}]),
            json!("not an array"),
            Value::Null,
            json!(
                (0..9)
                    .map(|id| json!({"id":id.to_string(),"label":"Label"}))
                    .collect::<Vec<_>>()
            ),
        ] {
            assert!(
                !accepts_request(question(options.clone())),
                "accepted {options}"
            );
        }
        assert!(accepts_request(question(
            json!([{"id":"a".repeat(64),"label":"Label"}])
        )));
        for kind in ["message", "approval"] {
            let mut value = show();
            value["kind"] = json!(kind);
            assert!(accepts_request(value.clone()));
            value["options"] = json!([]);
            assert!(!accepts_request(value));
        }
        let mut oversized = question(json!(
            (0..8)
                .map(|id| json!({"id":id.to_string(),"label":"😀".repeat(200)}))
                .collect::<Vec<_>>()
        ));
        oversized["message"] = json!("a".repeat(2000));
        assert!(!accepts_request(oversized));
    }

    #[test]
    fn status_and_cancel_preserve_choice_text_or_combined_answers() {
        for answer in [
            json!({"option_id":"choice_1-A"}),
            json!({"text":"  多言語 😀\nA second line\t  "}),
            json!({"option_id":"choice_1-A","text":"Exact additional text"}),
            json!({"option_id":"choice_1-A","text":""}),
            json!({"text":"a".repeat(4000)}),
        ] {
            for op in ["status", "cancel"] {
                let wire = answer_result(op, answer.clone());
                let result: UserRequestResult = serde_json::from_value(wire.clone()).unwrap();
                assert!(result.valid(&operation(op)));
                assert_eq!(serde_json::to_value(result).unwrap(), wire);
            }
        }
    }

    #[test]
    fn answers_require_content_and_match_the_terminal_state() {
        for answer in [
            json!({}),
            json!({"text":""}),
            json!({"text":" \n\t"}),
            json!({"option_id":""}),
            json!({"option_id":"a".repeat(65)}),
            json!({"text":"a".repeat(4001)}),
            json!({"text":"😀".repeat(3000)}),
            json!({"text":"bad\u{0}text"}),
            json!({"text":"bad\u{2066}text"}),
            json!({"option_id":"a","text":"bad\u{0}text"}),
            json!({"text":42}),
            json!({"text":null,"option_id":"a"}),
            json!({"text":"answer","option_id":null}),
            Value::Null,
            json!({"text":"ok","extra":true}),
        ] {
            let result = serde_json::from_value::<UserRequestResult>(answer_result(
                "status",
                answer.clone(),
            ));
            assert!(
                !result.is_ok_and(|result| result.valid(&operation("status"))),
                "accepted {answer}"
            );
        }
        let mut missing = answer_result("status", json!({"text":"answer"}));
        missing["value"].as_object_mut().unwrap().remove("answer");
        assert!(
            !serde_json::from_value::<UserRequestResult>(missing)
                .unwrap()
                .valid(&operation("status"))
        );
        for state in [
            "pending",
            "accepted",
            "rejected",
            "acknowledged",
            "dismissed",
            "cancelled",
            "expired",
        ] {
            let mut wire = answer_result("status", json!({"text":"answer"}));
            wire["value"]["state"] = json!(state);
            assert!(
                !serde_json::from_value::<UserRequestResult>(wire.clone())
                    .unwrap()
                    .valid(&operation("status"))
            );
            wire["value"].as_object_mut().unwrap().remove("answer");
            let result: UserRequestResult = serde_json::from_value(wire.clone()).unwrap();
            assert!(result.valid(&operation("status")));
            assert_eq!(serde_json::to_value(result).unwrap(), wire);
        }
        let mut wrong_id = answer_result("status", json!({"text":"answer"}));
        wrong_id["value"]["request_id"] = json!("f".repeat(32));
        assert!(
            !serde_json::from_value::<UserRequestResult>(wrong_id)
                .unwrap()
                .valid(&operation("status"))
        );
        assert!(
            !serde_json::from_value::<UserRequestResult>(answer_result(
                "cancel",
                json!({"text":"answer"})
            ))
            .unwrap()
            .valid(&operation("status"))
        );
    }

    #[test]
    fn question_creation_receipt_remains_pending_without_an_answer() {
        let request: UserRequest = serde_json::from_value(question(json!([]))).unwrap();
        let answered = answer_result("show", json!({"text":"answer"}));
        assert!(
            !serde_json::from_value::<UserRequestResult>(answered.clone())
                .unwrap()
                .valid(&request)
        );
        let mut pending = answered;
        pending["value"]["state"] = json!("pending");
        assert!(
            !serde_json::from_value::<UserRequestResult>(pending.clone())
                .unwrap()
                .valid(&request)
        );
        pending["value"].as_object_mut().unwrap().remove("answer");
        assert!(
            serde_json::from_value::<UserRequestResult>(pending)
                .unwrap()
                .valid(&request)
        );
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
