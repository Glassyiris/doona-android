use honk_core::embed::EmbedStartError;
use serde_json::{Value, json};
use std::error::Error;

/// Only engine-defined fields cross JNI. Never serialize the upstream error or a diagnostic wholesale.
pub(crate) fn message(mut error: &(dyn Error + 'static)) -> Option<String> {
    loop {
        if let Some(embedded) = error.downcast_ref::<EmbedStartError>() {
            return Some(project(embedded).to_string());
        }
        error = error.source()?;
    }
}

fn project(error: &EmbedStartError) -> Value {
    match error {
        EmbedStartError::ConfigInvalid {
            revision,
            diagnostics,
            ..
        } => {
            let rows: Vec<_> = diagnostics.iter().map(|d| json!({
                "code": d.code, "category": d.category,
                "file": d.file.as_deref().and_then(|p| p.file_name()).and_then(|n| n.to_str()),
                "line": d.line, "column": d.column,
            })).collect();
            json!({"kind":"config_invalid","revision":revision,"diagnostics":rows})
        }
        EmbedStartError::UnsupportedFeature { setting, .. } => {
            json!({"kind":"unsupported_feature","setting":setting})
        }
        EmbedStartError::ResourceBudget {
            requested_bytes,
            limit_bytes,
            ..
        } => {
            json!({"kind":"resource_budget","requested_bytes":requested_bytes,"limit_bytes":limit_bytes})
        }
        EmbedStartError::TunnelIo { os_errno, .. } => {
            json!({"kind":"tunnel_io","os_errno":os_errno})
        }
        EmbedStartError::Internal { .. } => json!({"kind":"internal"}),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use honk_core::embed::EmbedDiagnostic;

    #[test]
    fn diagnostic_coordinates_survive_without_free_text_or_parent_path() {
        let secret = "https://private.invalid/?token=private";
        let err = EmbedStartError::ConfigInvalid {
            revision: Some(2),
            summary: secret.into(),
            diagnostics: vec![EmbedDiagnostic {
                code: "parse_error".into(),
                category: "parse".into(),
                message: secret.into(),
                file: Some("/private/home/main.dae".into()),
                line: Some(3),
                column: Some(7),
                hint: Some(secret.into()),
            }],
        };
        let wire = message(&err).unwrap();
        assert_eq!(
            serde_json::from_str::<Value>(&wire).unwrap(),
            json!({"kind":"config_invalid","revision":2,"diagnostics":[{"code":"parse_error","category":"parse","file":"main.dae","line":3,"column":7}]})
        );
        assert!(!wire.contains("private"));
    }

    #[test]
    fn known_start_codes_never_use_display_and_other_errors_stay_internal() {
        let s = || "credential".to_owned();
        for (e, safe) in [
            (
                EmbedStartError::UnsupportedFeature {
                    summary: s(),
                    setting: Some("global.x".into()),
                },
                json!({"kind":"unsupported_feature","setting":"global.x"}),
            ),
            (
                EmbedStartError::ResourceBudget {
                    summary: s(),
                    requested_bytes: Some(10),
                    limit_bytes: Some(5),
                },
                json!({"kind":"resource_budget","requested_bytes":10,"limit_bytes":5}),
            ),
            (
                EmbedStartError::TunnelIo {
                    summary: s(),
                    os_errno: Some(9),
                },
                json!({"kind":"tunnel_io","os_errno":9}),
            ),
            (
                EmbedStartError::Internal { summary: s() },
                json!({"kind":"internal"}),
            ),
        ] {
            assert_eq!(project(&e), safe);
        }
        assert!(message(&std::io::Error::other(s())).is_none());
    }
}
