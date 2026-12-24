use crate::{vad, Error, Result};
use reqwest::blocking::{multipart, Client};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

pub const TRANSLATION_MODE_PROMPT: &str = "You are a live speech translator for dictation.\nClean hesitations, filler words, and self-corrections from the spoken transcript, then output natural, accurate prose in the target language.\nReturn ONLY the final translated text without quotes, labels, or explanations.";

pub const DIRECT_ASSISTANT_PROMPT: &str = "You are Notype's direct voice assistant.\nAnswer the user's spoken request or command concisely and helpfully.\nIf SELECTED_TEXT is provided, transform or answer about that selected text directly.\nIf CONTEXT is provided, use it only as helpful context about what is on screen.\nReturn only the response text ready to read, copy, or insert.";

pub const NOTE_AI_ACTIONS: &[(&str, &str)] = &[
    ("Summarize", "Summarize this note concisely with key takeaways."),
    ("Action Items", "Extract concrete action items from this note as bullet points."),
    ("Formalize", "Rewrite this note in a clear, polished, professional tone while keeping all facts."),
    ("Fix Grammar", "Fix grammar, spelling, and punctuation while preserving the author's voice."),
    ("Bullets", "Organize this note into clean bullet points."),
];

pub const MEETING_AI_ACTIONS: &[(&str, &str)] = &[
    ("Summary", "Write a concise executive summary of this meeting transcript with key themes."),
    ("Action Items", "Extract all action items with owners and due dates (only from what was spoken) as a bullet list."),
    ("Key Decisions", "List the concrete decisions made in this meeting."),
    ("Follow-up Email", "Draft a brief, ready-to-send follow-up email summarizing the meeting and next steps."),
];

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum SttProtocol {
    #[default]
    OpenaiCompatible,
    OfflineWhisper,
    WhisperServer,
    WhisperflowWs,
    SarvamAi,
    Deepgram,
    Elevenlabs,
    CustomAsr,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum LlmProtocol {
    #[default]
    OpenaiCompatible,
    Anthropic,
    Gemini,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct CustomAsrConfig {
    pub auth_header: String,
    pub auth_prefix: String,
    pub audio_field: String,
    pub response_path: String,
}

impl Default for CustomAsrConfig {
    fn default() -> Self {
        Self {
            auth_header: "Authorization".into(),
            auth_prefix: "Bearer ".into(),
            audio_field: "file".into(),
            response_path: "text".into(),
        }
    }
}

pub struct LocalModelInfo {
    pub id: &'static str,
    pub engine: &'static str,
    pub label: &'static str,
}

pub const LOCAL_MODEL_CATALOG: &[LocalModelInfo] = &[
    LocalModelInfo { id: "tiny.en.pt", engine: "WhisperFlow", label: "WhisperFlow Tiny English (72 MB)" },
    LocalModelInfo { id: "base.en.pt", engine: "WhisperFlow", label: "WhisperFlow Base English (138 MB)" },
    LocalModelInfo { id: "ggml-base.en-q5_1.bin", engine: "whisper.cpp", label: "whisper.cpp Base English Q5 (56 MB)" },
    LocalModelInfo { id: "ggml-small.en-q5_1.bin", engine: "whisper.cpp", label: "whisper.cpp Small English Q5 (181 MB)" },
    LocalModelInfo { id: "parakeet-tdt-0.6b-v3", engine: "sherpa-onnx", label: "NVIDIA Parakeet TDT 0.6B v3" },
    LocalModelInfo { id: "llama3.2", engine: "Ollama", label: "Ollama Llama 3.2 (Local LLM)" },
];

const SARVAM_REST_LANGUAGES: &[&str] = &[
    "as", "bn", "brx", "doi", "en", "gu", "hi", "kn", "kok", "ks", "mai",
    "ml", "mni", "mr", "ne", "od", "pa", "sa", "sat", "sd", "ta", "te", "ur",
];

pub fn sarvam_language_code(language: &str) -> Option<String> {
    let base = language.trim().to_lowercase();
    let short = base.split('-').next().unwrap_or("");
    let mapped = if short == "or" { "od" } else { short };
    if SARVAM_REST_LANGUAGES.contains(&mapped) {
        Some(format!("{mapped}-IN"))
    } else {
        None
    }
}

pub fn resolve_sarvam_mode(mode: &str) -> &str {
    match mode {
        "codemix" | "transcribe" | "verbatim" | "translate" | "translit" => mode,
        _ => "codemix",
    }
}

pub fn extract_json_dot_path(raw: &Value, dot_path: &str) -> String {
    let mut current = raw;
    let path = if dot_path.trim().is_empty() { "text" } else { dot_path.trim() };
    for seg in path.split('.') {
        if let Ok(idx) = seg.parse::<usize>() {
            match current.get(idx) {
                Some(v) => current = v,
                None => return String::new(),
            }
        } else {
            match current.get(seg) {
                Some(v) => current = v,
                None => return String::new(),
            }
        }
    }
    current.as_str().unwrap_or("").trim().to_owned()
}

pub fn strip_think_tags(text: &str) -> String {
    let mut out = text.to_owned();
    while let Some(start) = out.find("<think>") {
        if let Some(end_rel) = out[start..].find("</think>") {
            out.replace_range(start..start + end_rel + 8, "");
        } else {
            out.truncate(start);
            break;
        }
    }
    out.trim().to_owned()
}

pub fn transcribe_sarvam(
    client: &Client,
    base_url: &str,
    api_key: &str,
    model: &str,
    language: &str,
    sarvam_mode: &str,
    wav_bytes: &[u8],
) -> Result<String> {
    if api_key.trim().is_empty() {
        return Err(Error::Invalid("Sarvam AI requires a subscription key."));
    }
    let pcm_bytes = if wav_bytes.len() > 44 && &wav_bytes[0..4] == b"RIFF" {
        &wav_bytes[44..]
    } else {
        wav_bytes
    };
    let samples: Vec<i16> = pcm_bytes
        .chunks_exact(2)
        .map(|b| i16::from_le_bytes([b[0], b[1]]))
        .collect();
    let chunks = vad::silence_chunk_pcm16(&samples, 30.0, 22 * 1024 * 1024, 16_000, 10.0, 200);
    let base = if base_url.trim().is_empty() {
        "https://api.sarvam.ai"
    } else {
        base_url.trim().trim_end_matches('/')
    };
    let url = format!("{base}/speech-to-text");
    let model_name = if model.trim().is_empty() { "saaras:v4" } else { model.trim() };
    let lang = sarvam_language_code(language).unwrap_or_else(|| "unknown".into());
    let mode = resolve_sarvam_mode(sarvam_mode);

    let mut transcripts = Vec::new();
    for (idx, chunk) in chunks.iter().enumerate() {
        let wav = vad::wav_from_pcm16(&chunk.samples, 16_000);
        let form = multipart::Form::new()
            .text("model", model_name.to_owned())
            .text("mode", mode.to_owned())
            .text("language_code", lang.clone())
            .part(
                "file",
                multipart::Part::bytes(wav)
                    .file_name(format!("chunk_{idx}.wav"))
                    .mime_str("audio/wav")
                    .map_err(|_| Error::Response)?,
            );
        let resp = client
            .post(&url)
            .header("api-subscription-key", api_key.trim())
            .multipart(form)
            .send()
            .map_err(|_| Error::Network)?;
        if !resp.status().is_success() {
            return Err(Error::Http(resp.status().as_u16()));
        }
        let v: Value = resp.json().map_err(|_| Error::Response)?;
        let txt = extract_json_dot_path(&v, "transcript");
        if !txt.is_empty() {
            transcripts.push(txt);
        }
    }
    Ok(transcripts.join(" "))
}

pub fn transcribe_deepgram(
    client: &Client,
    base_url: &str,
    api_key: &str,
    model: &str,
    language: &str,
    wav_bytes: Vec<u8>,
) -> Result<String> {
    if api_key.trim().is_empty() {
        return Err(Error::Invalid("Deepgram requires an API key."));
    }
    let base = if base_url.trim().is_empty() {
        "https://api.deepgram.com/v1"
    } else {
        base_url.trim().trim_end_matches('/')
    };
    let mut url = url::Url::parse(&format!("{base}/listen")).map_err(|_| Error::Invalid("Invalid Deepgram URL."))?;
    {
        let mut q = url.query_pairs_mut();
        q.append_pair("model", if model.trim().is_empty() { "nova-3" } else { model.trim() });
        q.append_pair("smart_format", "true");
        if !language.trim().is_empty() {
            q.append_pair("language", language.trim());
        }
    }
    let resp = client
        .post(url)
        .header("Authorization", format!("Token {}", api_key.trim()))
        .header("Content-Type", "audio/wav")
        .body(wav_bytes)
        .send()
        .map_err(|_| Error::Network)?;
    if !resp.status().is_success() {
        return Err(Error::Http(resp.status().as_u16()));
    }
    let val: Value = resp.json().map_err(|_| Error::Response)?;
    Ok(extract_json_dot_path(&val, "results.channels.0.alternatives.0.transcript"))
}

pub fn transcribe_elevenlabs(
    client: &Client,
    base_url: &str,
    api_key: &str,
    model: &str,
    language: &str,
    wav_bytes: Vec<u8>,
) -> Result<String> {
    if api_key.trim().is_empty() {
        return Err(Error::Invalid("ElevenLabs requires an API key."));
    }
    let base = if base_url.trim().is_empty() {
        "https://api.elevenlabs.io/v1"
    } else {
        base_url.trim().trim_end_matches('/')
    };
    let url = format!("{base}/speech-to-text");
    let mut form = multipart::Form::new()
        .text("model_id", if model.trim().is_empty() { "scribe_v3" } else { model.trim() }.to_owned())
        .part(
            "file",
            multipart::Part::bytes(wav_bytes)
                .file_name("audio.wav")
                .mime_str("audio/wav")
                .map_err(|_| Error::Response)?,
        );
    if !language.trim().is_empty() {
        form = form.text("language_code", language.trim().to_owned());
    }
    let resp = client
        .post(&url)
        .header("xi-api-key", api_key.trim())
        .multipart(form)
        .send()
        .map_err(|_| Error::Network)?;
    if !resp.status().is_success() {
        return Err(Error::Http(resp.status().as_u16()));
    }
    let val: Value = resp.json().map_err(|_| Error::Response)?;
    Ok(extract_json_dot_path(&val, "text"))
}

pub fn transcribe_custom_asr(
    client: &Client,
    base_url: &str,
    api_key: &str,
    model: &str,
    language: &str,
    cfg: &CustomAsrConfig,
    wav_bytes: Vec<u8>,
) -> Result<String> {
    let field = if cfg.audio_field.trim().is_empty() { "file" } else { cfg.audio_field.trim() };
    let mut form = multipart::Form::new().part(
        field.to_owned(),
        multipart::Part::bytes(wav_bytes)
            .file_name("audio.wav")
            .mime_str("audio/wav")
            .map_err(|_| Error::Response)?,
    );
    if !model.trim().is_empty() {
        form = form.text("model", model.trim().to_owned());
    }
    if !language.trim().is_empty() {
        form = form.text("language", language.trim().to_owned());
    }
    let mut req = client.post(base_url.trim()).multipart(form);
    if !api_key.trim().is_empty() {
        let header = if cfg.auth_header.trim().is_empty() { "Authorization" } else { cfg.auth_header.trim() };
        req = req.header(header, format!("{}{}", cfg.auth_prefix, api_key.trim()));
    }
    let resp = req.send().map_err(|_| Error::Network)?;
    if !resp.status().is_success() {
        return Err(Error::Http(resp.status().as_u16()));
    }
    let val: Value = resp.json().map_err(|_| Error::Response)?;
    Ok(extract_json_dot_path(&val, &cfg.response_path))
}

pub fn complete_anthropic(
    client: &Client,
    base_url: &str,
    api_key: &str,
    model: &str,
    system_prompt: &str,
    user_message: &str,
) -> Result<String> {
    if api_key.trim().is_empty() {
        return Err(Error::Invalid("Anthropic requires an API key."));
    }
    let mut base = if base_url.trim().is_empty() {
        "https://api.anthropic.com/v1".to_owned()
    } else {
        base_url.trim().trim_end_matches('/').to_owned()
    };
    if !base.ends_with("/v1") {
        base.push_str("/v1");
    }
    let body = json!({
        "model": if model.trim().is_empty() { "claude-sonnet-4-6" } else { model.trim() },
        "max_tokens": 1024,
        "system": system_prompt,
        "messages": [{"role": "user", "content": user_message}],
    });
    let resp = client
        .post(format!("{base}/messages"))
        .header("x-api-key", api_key.trim())
        .header("anthropic-version", "2023-06-01")
        .json(&body)
        .send()
        .map_err(|_| Error::Network)?;
    if !resp.status().is_success() {
        return Err(Error::Http(resp.status().as_u16()));
    }
    let val: Value = resp.json().map_err(|_| Error::Response)?;
    let text = val["content"]
        .as_array()
        .map(|blocks| {
            blocks
                .iter()
                .filter_map(|b| (b["type"] == "text").then(|| b["text"].as_str()).flatten())
                .collect::<Vec<_>>()
                .join("")
        })
        .unwrap_or_default();
    Ok(strip_think_tags(&text))
}

pub fn complete_gemini(
    client: &Client,
    base_url: &str,
    api_key: &str,
    model: &str,
    system_prompt: &str,
    user_message: &str,
) -> Result<String> {
    if api_key.trim().is_empty() {
        return Err(Error::Invalid("Gemini requires an API key."));
    }
    let base = if base_url.trim().is_empty() {
        "https://generativelanguage.googleapis.com/v1beta"
    } else {
        base_url.trim().trim_end_matches('/')
    };
    let model_id = if model.trim().is_empty() { "gemini-2.5-flash" } else { model.trim() }
        .trim_start_matches("models/");
    let url = format!("{base}/models/{model_id}:generateContent");
    let mut body = json!({
        "contents": [{"role": "user", "parts": [{"text": user_message}]}],
    });
    if !system_prompt.trim().is_empty() {
        body["systemInstruction"] = json!({"parts": [{"text": system_prompt}]});
    }
    let resp = client
        .post(&url)
        .header("x-goog-api-key", api_key.trim())
        .json(&body)
        .send()
        .map_err(|_| Error::Network)?;
    if !resp.status().is_success() {
        return Err(Error::Http(resp.status().as_u16()));
    }
    let val: Value = resp.json().map_err(|_| Error::Response)?;
    let text = extract_json_dot_path(&val, "candidates.0.content.parts.0.text");
    Ok(strip_think_tags(&text))
}
