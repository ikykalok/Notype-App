use crate::{Error, Result};
use serde::{Deserialize, Serialize};
use std::{
    fs,
    io::{Read, Write},
    os::unix::fs::{DirBuilderExt, PermissionsExt},
    path::{Path, PathBuf},
};
pub const DEFAULT_HOLD: &str = "CTRL+ALT+space";
pub const DEFAULT_TOGGLE: &str = "CTRL+ALT+SHIFT+space";
const MAX_CONFIG_BYTES: usize = 524_288;

#[derive(Clone, Serialize, Deserialize)]
#[serde(default, deny_unknown_fields)]
pub struct Config {
    pub schema: u32,
    pub transcription_url: String,
    pub cleanup_url: String,
    pub transcription_model: String,
    pub cleanup_model: String,
    pub language: String,
    pub output_language: String,
    pub microphone: String,
    pub exact_wording: bool,
    pub custom_prompt: String,
    pub vocabulary: Vec<String>,
    pub timeout_seconds: u64,
    pub save_history: bool,
    pub hold_shortcut: String,
    pub toggle_shortcut: String,
    pub setup_complete: bool,
    pub run_in_background: bool,
    pub recording_popup: bool,
    pub automatic_insertion: bool,
    /// Paste through the desktop portal where direct insertion is impossible.
    pub portal_paste: bool,
    /// Also paste when the application does not report its focused field.
    pub paste_unverified: bool,
    #[serde(default)]
    pub stt_protocol: crate::adapters::SttProtocol,
    #[serde(default)]
    pub llm_protocol: crate::adapters::LlmProtocol,
    #[serde(default = "default_true")]
    pub vad_trim_silence: bool,
    #[serde(default)]
    pub auto_endpoint: bool,
    #[serde(default = "default_sarvam_mode")]
    pub sarvam_mode: String,
    #[serde(default)]
    pub custom_asr: crate::adapters::CustomAsrConfig,
    #[serde(default)]
    pub snippets: Vec<crate::snippets::VoiceSnippet>,
    #[serde(default)]
    pub translation_mode: bool,
    #[serde(default)]
    pub assistant_mode: bool,
    #[serde(default)]
    pub assistant_attach_context: bool,
    #[serde(default = "default_offline_model")]
    pub offline_model: String,
    #[serde(default = "default_true")]
    pub offline_vad_enabled: bool,
    #[serde(default)]
    pub offline_hybrid_llm: bool,
    #[serde(default)]
    pub offline_tdrz_enabled: bool,
}
fn default_true() -> bool {
    true
}
fn default_sarvam_mode() -> String {
    "codemix".into()
}
fn default_offline_model() -> String {
    "tiny.en-q5_1".into()
}
impl Default for Config {
    fn default() -> Self {
        Self {
            schema: 1,
            transcription_url: "https://api.groq.com/openai/v1".into(),
            cleanup_url: "https://api.groq.com/openai/v1".into(),
            transcription_model: "whisper-large-v3".into(),
            cleanup_model: "openai/gpt-oss-20b".into(),
            language: String::new(),
            output_language: String::new(),
            microphone: String::new(),
            exact_wording: false,
            custom_prompt: String::new(),
            vocabulary: vec![],
            timeout_seconds: 20,
            save_history: false,
            hold_shortcut: DEFAULT_HOLD.into(),
            toggle_shortcut: DEFAULT_TOGGLE.into(),
            setup_complete: false,
            run_in_background: true,
            recording_popup: true,
            automatic_insertion: false,
            portal_paste: false,
            paste_unverified: false,
            stt_protocol: crate::adapters::SttProtocol::OpenaiCompatible,
            llm_protocol: crate::adapters::LlmProtocol::OpenaiCompatible,
            vad_trim_silence: true,
            auto_endpoint: false,
            sarvam_mode: "codemix".into(),
            custom_asr: crate::adapters::CustomAsrConfig::default(),
            snippets: vec![],
            translation_mode: false,
            assistant_mode: false,
            assistant_attach_context: false,
            offline_model: "tiny.en-q5_1".into(),
            offline_vad_enabled: true,
            offline_hybrid_llm: false,
            offline_tdrz_enabled: false,
        }
    }
}
impl Config {
    pub fn validate(&self) -> Result<()> {
        if self.schema != 1 {
            return Err(Error::Invalid("Unsupported settings version."));
        }
        endpoint(&self.transcription_url, "audio/transcriptions")?;
        endpoint(&self.cleanup_url, "chat/completions")?;
        if !(1..=600).contains(&self.timeout_seconds) {
            return Err(Error::Invalid("Timeout must be 1–600 seconds."));
        }
        for model in [&self.transcription_model, &self.cleanup_model] {
            if model.trim().is_empty() || model.len() > 256 || model.chars().any(char::is_control) {
                return Err(Error::Invalid("Enter a valid provider model ID."));
            }
        }
        if self.custom_prompt.len() > 32_000
            || self.output_language.len() > 80
            || self.language.len() > 16
        {
            return Err(Error::Invalid("Prompt or language is too long."));
        }
        if self.microphone.len() > 1024 || self.microphone.chars().any(char::is_control) {
            return Err(Error::Invalid("Microphone identifier is invalid."));
        }
        if self.vocabulary.len() > 500
            || self
                .vocabulary
                .iter()
                .any(|w| w.trim().is_empty() || w.len() > 200 || w.chars().any(char::is_control))
        {
            return Err(Error::Invalid(
                "Vocabulary allows up to 500 terms of 200 bytes, one per line.",
            ));
        }
        if self.hold_shortcut.is_empty()
            || self.toggle_shortcut.is_empty()
            || self.hold_shortcut == self.toggle_shortcut
            || self.hold_shortcut.len() > 100
            || self.toggle_shortcut.len() > 100
            || self.hold_shortcut.chars().any(char::is_control)
            || self.toggle_shortcut.chars().any(char::is_control)
            || self.hold_shortcut.trim().is_empty()
            || self.toggle_shortcut.trim().is_empty()
        {
            return Err(Error::Invalid(
                "Choose two different shortcut combinations.",
            ));
        }
        Ok(())
    }
    pub fn load(path: &Path) -> Result<Self> {
        match fs::File::open(path) {
            Ok(file) => {
                let bytes = read_bounded(file, MAX_CONFIG_BYTES)?;
                let value: Self = serde_json::from_slice(&bytes).map_err(|_| {
                    Error::Invalid(
                        "Settings are invalid. Preserve the file and repair it before starting.",
                    )
                })?;
                value.validate()?;
                Ok(value)
            }
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(Self::default()),
            Err(_) => Err(Error::Storage),
        }
    }
    pub fn save(&self, path: &Path) -> Result<()> {
        self.validate()?;
        let bytes = serde_json::to_vec_pretty(self).map_err(|_| Error::Storage)?;
        if bytes.len() > MAX_CONFIG_BYTES {
            return Err(Error::Storage);
        }
        atomic_save(path, &bytes)
    }
}
pub fn is_local_or_lan_host(host: &str) -> bool {
    if matches!(host, "localhost" | "127.0.0.1" | "[::1]") {
        return true;
    }
    if let Ok(std::net::IpAddr::V4(ip)) = host.parse::<std::net::IpAddr>() {
        return ip.is_loopback() || ip.is_private() || ip.is_link_local();
    }
    false
}
pub fn endpoint(base: &str, suffix: &str) -> Result<url::Url> {
    if base.len() > 2048 || base.chars().any(char::is_control) {
        return Err(Error::Invalid("Provider URL is invalid or too long."));
    }
    let mut url =
        url::Url::parse(base.trim()).map_err(|_| Error::Invalid("Provider URL is invalid."))?;
    let local = url.host_str().is_some_and(is_local_or_lan_host);
    let scheme_ok = url.scheme() == "https"
        || url.scheme() == "wss"
        || ((url.scheme() == "http" || url.scheme() == "ws") && local);
    if !scheme_ok
        || url.host_str().is_none()
        || !url.username().is_empty()
        || url.password().is_some()
        || url.query().is_some()
        || url.fragment().is_some()
    {
        return Err(Error::Invalid(
            "Use HTTPS/WSS (or HTTP/WS on localhost or private LAN), without embedded credentials, query or fragment.",
        ));
    }
    url.set_path(&format!("{}/{}", url.path().trim_end_matches('/'), suffix));
    Ok(url)
}
pub fn read_bounded(reader: impl Read, limit: usize) -> Result<Vec<u8>> {
    let mut bytes = Vec::new();
    reader
        .take(limit as u64 + 1)
        .read_to_end(&mut bytes)
        .map_err(|_| Error::Storage)?;
    if bytes.len() > limit {
        return Err(Error::Storage);
    }
    Ok(bytes)
}
pub fn app_path(kind: &str, fallback: &str, file: &str) -> Result<PathBuf> {
    let root = std::env::var_os(kind)
        .map(PathBuf::from)
        .filter(|p| p.is_absolute())
        .or_else(|| std::env::var_os("HOME").map(|p| PathBuf::from(p).join(fallback)))
        .ok_or(Error::Storage)?;
    if !root.is_absolute() {
        return Err(Error::Storage);
    }
    Ok(root.join("notype").join(file))
}
pub fn atomic_save(path: &Path, bytes: &[u8]) -> Result<()> {
    let parent = path.parent().ok_or(Error::Storage)?;
    fs::DirBuilder::new()
        .recursive(true)
        .mode(0o700)
        .create(parent)
        .map_err(|_| Error::Storage)?;
    let meta = fs::symlink_metadata(parent).map_err(|_| Error::Storage)?;
    if !meta.is_dir() || meta.permissions().mode() & 0o077 != 0 {
        return Err(Error::Invalid(
            "Notype's data directory must be private (mode 0700).",
        ));
    }
    let mut temp = tempfile::NamedTempFile::new_in(parent).map_err(|_| Error::Storage)?;
    temp.write_all(bytes)
        .and_then(|_| temp.as_file().sync_all())
        .map_err(|_| Error::Storage)?;
    temp.persist(path).map_err(|_| Error::Storage)?;
    fs::File::open(parent)
        .and_then(|f| f.sync_all())
        .map_err(|_| Error::Storage)
}
pub fn vocabulary(text: &str) -> Vec<String> {
    let mut result = Vec::new();
    for term in text.lines().map(str::trim).filter(|s| !s.is_empty()) {
        if !result.iter().any(|s: &String| s.eq_ignore_ascii_case(term)) {
            result.push(term.to_owned());
        }
    }
    result
}
