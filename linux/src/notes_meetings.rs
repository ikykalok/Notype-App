use crate::{vad, Error, Result};
use serde::{Deserialize, Serialize};
use std::{path::Path, process::Command};

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct ImportedTranscriptSegment {
    pub start_seconds: f64,
    pub end_seconds: f64,
    pub text: String,
}

fn format_srt_ts(seconds: f64) -> String {
    let ms_total = (seconds.max(0.0) * 1000.0).round() as u64;
    let h = ms_total / 3_600_000;
    let m = (ms_total % 3_600_000) / 60_000;
    let s = (ms_total % 60_000) / 1000;
    let ms = ms_total % 1000;
    format!("{h:02}:{m:02}:{s:02},{ms:03}")
}

pub fn export_srt(segments: &[ImportedTranscriptSegment]) -> String {
    segments
        .iter()
        .enumerate()
        .map(|(i, s)| {
            format!(
                "{}\n{} --> {}\n{}\n",
                i + 1,
                format_srt_ts(s.start_seconds),
                format_srt_ts(s.end_seconds),
                s.text
            )
        })
        .collect::<Vec<_>>()
        .join("\n")
}

pub fn export_markdown(title: &str, segments: &[ImportedTranscriptSegment]) -> String {
    let lines: Vec<String> = segments
        .iter()
        .map(|s| {
            let secs = s.start_seconds.max(0.0).round() as u64;
            format!("- **[{:02}:{:02}]** {}", secs / 60, secs % 60, s.text)
        })
        .collect();
    format!("# {title}\n\n{}\n", lines.join("\n"))
}

pub fn export_plain_text(segments: &[ImportedTranscriptSegment]) -> String {
    segments
        .iter()
        .map(|s| s.text.as_str())
        .collect::<Vec<_>>()
        .join("\n\n")
}

pub fn parse_wav_pcm16_16k(bytes: &[u8]) -> Result<Vec<i16>> {
    if bytes.len() < 44 || &bytes[0..4] != b"RIFF" || &bytes[8..12] != b"WAVE" {
        return Err(Error::Invalid("Not a valid RIFF WAVE file."));
    }
    let channels = u16::from_le_bytes([bytes[22], bytes[23]]).max(1) as usize;
    let rate = u32::from_le_bytes([bytes[24], bytes[25], bytes[26], bytes[27]]);
    let mut pos = 12usize;
    let mut pcm_slice: &[u8] = &[];
    while pos + 8 <= bytes.len() {
        let id = &bytes[pos..pos + 4];
        let size = u32::from_le_bytes([bytes[pos + 4], bytes[pos + 5], bytes[pos + 6], bytes[pos + 7]]) as usize;
        let start = pos + 8;
        let end = (start + size).min(bytes.len());
        if id == b"data" {
            pcm_slice = &bytes[start..end];
            break;
        }
        pos = end + (size % 2);
    }
    if pcm_slice.is_empty() {
        return Err(Error::Invalid("WAVE file has no audio data."));
    }
    let all: Vec<i16> = pcm_slice
        .chunks_exact(2)
        .map(|b| i16::from_le_bytes([b[0], b[1]]))
        .collect();
    let mono: Vec<i16> = if channels == 1 {
        all
    } else {
        all.chunks(channels)
            .map(|frame| {
                let sum: i32 = frame.iter().map(|&s| s as i32).sum();
                (sum / channels as i32).clamp(i16::MIN as i32, i16::MAX as i32) as i16
            })
            .collect()
    };
    Ok(vad::resample_pcm16(&mono, rate, 16_000))
}

/// Decodes .wav directly or any audio/video file via ffmpeg into 16 kHz mono PCM16.
pub fn decode_media_to_pcm16k_mono(path: &Path) -> Result<Vec<i16>> {
    if path.extension().and_then(|e| e.to_str()).is_some_and(|e| e.eq_ignore_ascii_case("wav")) {
        if let Ok(bytes) = std::fs::read(path) {
            if let Ok(pcm) = parse_wav_pcm16_16k(&bytes) {
                return Ok(pcm);
            }
        }
    }
    let out = Command::new("ffmpeg")
        .args(["-v", "error", "-i"])
        .arg(path)
        .args(["-ac", "1", "-ar", "16000", "-f", "s16le", "-"])
        .output()
        .map_err(|_| Error::Audio)?;
    if !out.status.success() {
        return Err(Error::Audio);
    }
    Ok(out
        .stdout
        .chunks_exact(2)
        .map(|b| i16::from_le_bytes([b[0], b[1]]))
        .collect())
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct TypewriterNote {
    pub id: String,
    pub title: String,
    pub content: String,
    #[serde(default)]
    pub folder: String,
    #[serde(default)]
    pub pinned: bool,
    pub updated_epoch: u64,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct MeetingSegment {
    pub id: String,
    pub start_ms: u64,
    pub end_ms: u64,
    pub speaker: String,
    pub text: String,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct MeetingSession {
    pub id: String,
    pub title: String,
    #[serde(default)]
    pub folder: String,
    #[serde(default)]
    pub pinned: bool,
    #[serde(default)]
    pub segments: Vec<MeetingSegment>,
    #[serde(default)]
    pub ai_summary: String,
    pub updated_epoch: u64,
}

pub fn rename_meeting_speaker(session: &mut MeetingSession, old_name: &str, new_name: &str) {
    let clean = new_name.trim();
    if clean.is_empty() {
        return;
    }
    for seg in &mut session.segments {
        if seg.speaker == old_name {
            seg.speaker = clean.to_owned();
        }
    }
}

pub fn search_notes<'a>(notes: &'a [TypewriterNote], query: &str, folder: Option<&str>) -> Vec<&'a TypewriterNote> {
    let q = query.trim().to_lowercase();
    let mut matches: Vec<&TypewriterNote> = notes
        .iter()
        .filter(|n| {
            let folder_ok = folder.map_or(true, |f| n.folder == f);
            let q_ok = q.is_empty()
                || n.title.to_lowercase().contains(&q)
                || n.content.to_lowercase().contains(&q);
            folder_ok && q_ok
        })
        .collect();
    matches.sort_by(|a, b| b.pinned.cmp(&a.pinned).then(b.updated_epoch.cmp(&a.updated_epoch)));
    matches
}
