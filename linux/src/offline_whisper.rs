use crate::{
    whisper_normalizers::{self, AlignedSegment, AlignedWord, SileroVadConfig},
    Error, Result,
};
use reqwest::blocking::Client;
use serde_json::Value;
use std::{
    fs::{self, File, OpenOptions},
    io::{Read, Write},
    path::{Path, PathBuf},
    process::Command,
};

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct OfflineModelSpec {
    pub id: &'static str,
    pub filename: &'static str,
    pub title: &'static str,
    pub tier: &'static str,
    pub size_mb: u32,
    pub ram_mb: u32,
    pub multilingual: bool,
    pub supports_translation: bool,
    pub supports_tinydiarize: bool,
    pub download_url: &'static str,
}

pub const OFFLINE_MODEL_CATALOG: &[OfflineModelSpec] = &[
    OfflineModelSpec {
        id: "tiny.en-q5_1",
        filename: "ggml-tiny.en-q5_1.bin",
        title: "Tiny English (Q5_1)",
        tier: "Mobile",
        size_mb: 31,
        ram_mb: 125,
        multilingual: false,
        supports_translation: false,
        supports_tinydiarize: false,
        download_url: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en-q5_1.bin",
    },
    OfflineModelSpec {
        id: "tiny-q5_1",
        filename: "ggml-tiny-q5_1.bin",
        title: "Tiny Multilingual (Q5_1)",
        tier: "Mobile",
        size_mb: 32,
        ram_mb: 125,
        multilingual: true,
        supports_translation: true,
        supports_tinydiarize: false,
        download_url: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny-q5_1.bin",
    },
    OfflineModelSpec {
        id: "base.en-q5_1",
        filename: "ggml-base.en-q5_1.bin",
        title: "Base English (Q5_1)",
        tier: "Mobile",
        size_mb: 57,
        ram_mb: 190,
        multilingual: false,
        supports_translation: false,
        supports_tinydiarize: false,
        download_url: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.en-q5_1.bin",
    },
    OfflineModelSpec {
        id: "base-q5_1",
        filename: "ggml-base-q5_1.bin",
        title: "Base Multilingual (Q5_1)",
        tier: "Mobile",
        size_mb: 57,
        ram_mb: 190,
        multilingual: true,
        supports_translation: true,
        supports_tinydiarize: false,
        download_url: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin",
    },
    OfflineModelSpec {
        id: "small.en-q5_1",
        filename: "ggml-small.en-q5_1.bin",
        title: "Small English (Q5_1)",
        tier: "Balanced",
        size_mb: 190,
        ram_mb: 480,
        multilingual: false,
        supports_translation: false,
        supports_tinydiarize: false,
        download_url: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small.en-q5_1.bin",
    },
    OfflineModelSpec {
        id: "small.en-tdrz",
        filename: "ggml-small.en-tdrz.bin",
        title: "Small English TinyDiarize",
        tier: "Balanced",
        size_mb: 235,
        ram_mb: 650,
        multilingual: false,
        supports_translation: false,
        supports_tinydiarize: true,
        download_url: "https://huggingface.co/akashmjn/tinydiarize-whisper.cpp/resolve/main/ggml-small.en-tdrz.bin",
    },
    OfflineModelSpec {
        id: "small",
        filename: "ggml-small.bin",
        title: "Small Multilingual",
        tier: "Balanced",
        size_mb: 466,
        ram_mb: 852,
        multilingual: true,
        supports_translation: true,
        supports_tinydiarize: false,
        download_url: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small.bin",
    },
    OfflineModelSpec {
        id: "medium-q5_0",
        filename: "ggml-medium-q5_0.bin",
        title: "Medium Multilingual (Q5_0)",
        tier: "Pro",
        size_mb: 539,
        ram_mb: 1200,
        multilingual: true,
        supports_translation: true,
        supports_tinydiarize: false,
        download_url: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-medium-q5_0.bin",
    },
    OfflineModelSpec {
        id: "large-v3-turbo-q5_0",
        filename: "ggml-large-v3-turbo-q5_0.bin",
        title: "Large v3 Turbo (Q5_0)",
        tier: "Pro",
        size_mb: 574,
        ram_mb: 1300,
        multilingual: true,
        supports_translation: false,
        supports_tinydiarize: false,
        download_url: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-turbo-q5_0.bin",
    },
    OfflineModelSpec {
        id: "large-v3-q5_0",
        filename: "ggml-large-v3-q5_0.bin",
        title: "Large v3 (Q5_0)",
        tier: "Pro",
        size_mb: 1080,
        ram_mb: 1900,
        multilingual: true,
        supports_translation: true,
        supports_tinydiarize: false,
        download_url: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-q5_0.bin",
    },
    OfflineModelSpec {
        id: "silero-vad-v6",
        filename: "ggml-silero-v6.2.0.bin",
        title: "Silero VAD GGML (v6.2.0)",
        tier: "VAD",
        size_mb: 1,
        ram_mb: 25,
        multilingual: true,
        supports_translation: false,
        supports_tinydiarize: false,
        download_url: "https://huggingface.co/ggml-org/whisper-vad/resolve/main/ggml-silero-v6.2.0.bin",
    },
];

pub fn find_model_spec(id_or_name: &str) -> Option<&'static OfflineModelSpec> {
    let clean = id_or_name
        .trim()
        .strip_prefix("ggml-")
        .unwrap_or(id_or_name.trim());
    let clean = clean.strip_suffix(".bin").unwrap_or(clean);
    OFFLINE_MODEL_CATALOG
        .iter()
        .find(|s| s.id == clean || s.filename == id_or_name.trim())
}

pub fn validate_ggml_file(path: &Path) -> bool {
    let Ok(meta) = fs::metadata(path) else {
        return false;
    };
    if !meta.is_file() || meta.len() < 4096 {
        return false;
    }
    let Ok(mut fh) = File::open(path) else {
        return false;
    };
    let mut header = [0u8; 4];
    if fh.read_exact(&mut header).is_err() {
        return false;
    }
    matches!(&header, b"lmgg" | b"ggml" | b"GGUF")
}

pub struct OfflineModelManager {
    pub models_dir: PathBuf,
}

impl OfflineModelManager {
    pub fn new(models_dir: PathBuf) -> Self {
        let _ = fs::create_dir_all(&models_dir);
        Self { models_dir }
    }

    pub fn path_for(&self, id_or_name: &str) -> PathBuf {
        let filename = find_model_spec(id_or_name)
            .map(|s| s.filename)
            .unwrap_or(id_or_name.trim());
        self.models_dir.join(filename)
    }

    pub fn is_downloaded(&self, id_or_name: &str) -> bool {
        validate_ggml_file(&self.path_for(id_or_name))
    }

    pub fn import_local_model(&self, src: &Path) -> Result<PathBuf> {
        if !validate_ggml_file(src) {
            return Err(Error::Invalid("Not a valid GGML/GGUF Whisper model."));
        }
        let name = src
            .file_name()
            .and_then(|n| n.to_str())
            .unwrap_or("imported_model.bin");
        let dest = self.models_dir.join(name);
        fs::copy(src, &dest).map_err(|_| Error::Storage)?;
        Ok(dest)
    }

    pub fn delete_model(&self, id_or_name: &str) {
        let p = self.path_for(id_or_name);
        let part = p.with_extension("bin.part");
        let _ = fs::remove_file(p);
        let _ = fs::remove_file(part);
    }

    pub fn download_model(&self, client: &Client, spec: &OfflineModelSpec) -> Result<PathBuf> {
        let dest = self.path_for(spec.id);
        if validate_ggml_file(&dest) {
            return Ok(dest);
        }
        let part = self.models_dir.join(format!("{}.part", spec.filename));
        let existing = fs::metadata(&part).map(|m| m.len()).unwrap_or(0);
        let mut req = client.get(spec.download_url);
        if existing > 0 {
            req = req.header("Range", format!("bytes={existing}-"));
        }
        let mut resp = req.send().map_err(|_| Error::Network)?;
        if !resp.status().is_success() {
            return Err(Error::Http(resp.status().as_u16()));
        }
        let append = resp.status().as_u16() == 206 && existing > 0;
        let mut out = OpenOptions::new()
            .create(true)
            .write(true)
            .append(append)
            .truncate(!append)
            .open(&part)
            .map_err(|_| Error::Storage)?;
        let mut buf = [0u8; 65_536];
        loop {
            let n = resp.read(&mut buf).map_err(|_| Error::Network)?;
            if n == 0 {
                break;
            }
            out.write_all(&buf[..n]).map_err(|_| Error::Storage)?;
        }
        drop(out);
        if !validate_ggml_file(&part) {
            let _ = fs::remove_file(&part);
            return Err(Error::Invalid("Downloaded model failed GGML header validation."));
        }
        fs::rename(&part, &dest).map_err(|_| Error::Storage)?;
        Ok(dest)
    }
}

pub fn find_whisper_cli() -> Option<PathBuf> {
    for cmd in ["whisper-cli", "whisper-cpp", "main"] {
        if let Ok(output) = Command::new("which").arg(cmd).output() {
            if output.status.success() {
                let p = String::from_utf8_lossy(&output.stdout).trim().to_owned();
                if !p.is_empty() {
                    return Some(PathBuf::from(p));
                }
            }
        }
    }
    None
}

pub fn parse_whisper_cpp_json(payload: &Value, tdrz: bool) -> (String, Vec<AlignedSegment>) {
    let mut segs: Vec<AlignedSegment> = Vec::new();
    let items = payload["transcription"].as_array();
    if let Some(list) = items {
        for item in list {
            let s = item["offsets"]["from"].as_f64().unwrap_or(0.0) / 1000.0;
            let e = item["offsets"]["to"].as_f64().unwrap_or(0.0) / 1000.0;
            let txt = item["text"].as_str().unwrap_or("").trim().to_owned();
            if whisper_normalizers::should_suppress_hallucination(&txt, None, None, None).0 {
                continue;
            }
            let mut words = Vec::new();
            if let Some(toks) = item["tokens"].as_array() {
                for tok in toks {
                    let wt = tok["text"].as_str().unwrap_or("");
                    if wt.starts_with('[') && wt.ends_with(']') {
                        continue;
                    }
                    let clean_w = wt.trim();
                    if clean_w.is_empty() {
                        continue;
                    }
                    let w0 = tok["offsets"]["from"].as_f64().unwrap_or(s * 1000.0) / 1000.0;
                    let w1 = tok["offsets"]["to"].as_f64().unwrap_or(e * 1000.0) / 1000.0;
                    let p = tok["p"].as_f64().unwrap_or(1.0);
                    words.push(AlignedWord {
                        word: clean_w.to_owned(),
                        start: w0,
                        end: w1,
                        confidence: p,
                        speaker: None,
                    });
                }
            }
            segs.push(AlignedSegment {
                start: s,
                end: e,
                text: txt,
                speaker: None,
                no_speech_prob: 0.0,
                words,
            });
        }
    }
    if tdrz {
        segs = whisper_normalizers::parse_tinydiarize_turns(&segs);
    }
    let combined = segs
        .iter()
        .map(|s| s.text.as_str())
        .collect::<Vec<_>>()
        .join(" ")
        .trim()
        .to_owned();
    (combined, segs)
}

pub fn transcribe_offline_wav(
    models_dir: &Path,
    wav_bytes: &[u8],
    model_id: &str,
    language: &str,
    translate: bool,
    tdrz: bool,
    vad_config: Option<&SileroVadConfig>,
    vad_model_id: &str,
) -> Result<(String, Vec<AlignedSegment>)> {
    let mgr = OfflineModelManager::new(models_dir.to_path_buf());
    let model_path = mgr.path_for(model_id);
    if !validate_ggml_file(&model_path) {
        return Err(Error::Invalid("Selected offline GGML model is not downloaded."));
    }
    let cli = find_whisper_cli().ok_or(Error::Invalid(
        "whisper-cli executable not found in PATH for offline transcription.",
    ))?;

    let tmp_dir = tempfile::tempdir().map_err(|_| Error::Storage)?;
    let wav_path = tmp_dir.path().join("input.wav");
    fs::write(&wav_path, wav_bytes).map_err(|_| Error::Storage)?;
    let out_base = tmp_dir.path().join("out");

    let mut cmd = Command::new(cli);
    cmd.arg("-m").arg(&model_path)
        .arg("-f").arg(&wav_path)
        .arg("-oj")
        .arg("-of").arg(&out_base)
        .arg("--entropy-thold").arg("2.4")
        .arg("--logprob-thold").arg("-1.0")
        .arg("--no-speech-thold").arg("0.6")
        .arg("-l").arg(if language.trim().is_empty() { "auto" } else { language.trim() });
    if translate {
        cmd.arg("-tr");
    }
    if tdrz {
        cmd.arg("-tdrz");
    }
    let vad_path = mgr.path_for(vad_model_id);
    if let Some(cfg) = vad_config {
        if validate_ggml_file(&vad_path) {
            cmd.arg("--vad")
                .arg("--vad-model").arg(&vad_path)
                .arg("--vad-threshold").arg(format!("{:.2}", cfg.threshold))
                .arg("--vad-min-speech-duration-ms").arg(cfg.min_speech_duration_ms.to_string())
                .arg("--vad-min-silence-duration-ms").arg(cfg.min_silence_duration_ms.to_string())
                .arg("--vad-speech-pad-ms").arg(cfg.speech_pad_ms.to_string());
        }
    }
    let status = cmd.status().map_err(|_| Error::Audio)?;
    if !status.success() {
        return Err(Error::Audio);
    }
    let json_bytes = fs::read(out_base.with_extension("json")).map_err(|_| Error::Response)?;
    let val: Value = serde_json::from_slice(&json_bytes).map_err(|_| Error::Response)?;
    Ok(parse_whisper_cpp_json(&val, tdrz))
}
