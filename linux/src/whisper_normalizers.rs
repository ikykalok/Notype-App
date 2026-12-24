use crate::vad;
use serde::{Deserialize, Serialize};
use std::{
    cmp::Ordering,
    collections::HashMap,
};

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct AlignedWord {
    pub word: String,
    pub start: f64,
    pub end: f64,
    pub confidence: f64,
    pub speaker: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct AlignedSegment {
    pub start: f64,
    pub end: f64,
    pub text: String,
    pub speaker: Option<String>,
    pub no_speech_prob: f64,
    pub words: Vec<AlignedWord>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct SileroVadConfig {
    pub threshold: f32,
    pub min_speech_duration_ms: u32,
    pub min_silence_duration_ms: u32,
    pub max_speech_duration_s: f64,
    pub speech_pad_ms: u32,
    pub samples_overlap_s: f64,
}

impl Default for SileroVadConfig {
    fn default() -> Self {
        Self {
            threshold: 0.50,
            min_speech_duration_ms: 250,
            min_silence_duration_ms: 100,
            max_speech_duration_s: 28.0,
            speech_pad_ms: 30,
            samples_overlap_s: 0.10,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TranslationStrategy {
    None,
    SttTranslate,
    TranscribeThenLlmTranslate,
    WarnTurboRequiresLlmOrMultilingual,
}

/// Canonical 99-language Whisper registry from openai/whisper/tokenizer.py.
pub const WHISPER_LANGUAGES: &[(&str, &str)] = &[
    ("en", "english"), ("zh", "chinese"), ("de", "german"), ("es", "spanish"), ("ru", "russian"),
    ("ko", "korean"), ("fr", "french"), ("ja", "japanese"), ("pt", "portuguese"), ("tr", "turkish"),
    ("pl", "polish"), ("ca", "catalan"), ("nl", "dutch"), ("ar", "arabic"), ("sv", "swedish"),
    ("it", "italian"), ("id", "indonesian"), ("hi", "hindi"), ("fi", "finnish"), ("vi", "vietnamese"),
    ("he", "hebrew"), ("uk", "ukrainian"), ("el", "greek"), ("ms", "malay"), ("cs", "czech"),
    ("ro", "romanian"), ("da", "danish"), ("hu", "hungarian"), ("ta", "tamil"), ("no", "norwegian"),
    ("th", "thai"), ("ur", "urdu"), ("hr", "croatian"), ("bg", "bulgarian"), ("lt", "lithuanian"),
    ("la", "latin"), ("mi", "maori"), ("ml", "malayalam"), ("cy", "welsh"), ("sk", "slovak"),
    ("te", "telugu"), ("fa", "persian"), ("lv", "latvian"), ("bn", "bengali"), ("sr", "serbian"),
    ("az", "azerbaijani"), ("sl", "slovenian"), ("kn", "kannada"), ("et", "estonian"), ("mk", "macedonian"),
    ("br", "breton"), ("eu", "basque"), ("is", "icelandic"), ("hy", "armenian"), ("ne", "nepali"),
    ("mn", "mongolian"), ("bs", "bosnian"), ("kk", "kazakh"), ("sq", "albanian"), ("sw", "swahili"),
    ("gl", "galician"), ("mr", "marathi"), ("pa", "punjabi"), ("si", "sinhala"), ("km", "khmer"),
    ("sn", "shona"), ("yo", "yoruba"), ("so", "somali"), ("af", "afrikaans"), ("oc", "occitan"),
    ("ka", "georgian"), ("be", "belarusian"), ("tg", "tajik"), ("sd", "sindhi"), ("gu", "gujarati"),
    ("am", "amharic"), ("yi", "yiddish"), ("lo", "lao"), ("uz", "uzbek"), ("fo", "faroese"),
    ("ht", "haitian creole"), ("ps", "pashto"), ("tk", "turkmen"), ("nn", "nynorsk"), ("mt", "maltese"),
    ("sa", "sanskrit"), ("lb", "luxembourgish"), ("my", "myanmar"), ("bo", "tibetan"), ("tl", "tagalog"),
    ("mg", "malagasy"), ("as", "assamese"), ("tt", "tatar"), ("haw", "hawaiian"), ("ln", "lingala"),
    ("ha", "hausa"), ("ba", "bashkir"), ("jw", "javanese"), ("su", "sundanese"), ("yue", "cantonese"),
];

pub fn normalize_basic(input: &str) -> String {
    let mut s = input.to_lowercase();
    while let (Some(a), Some(b)) = (s.find('['), s.find(']')) {
        if b > a {
            s.replace_range(a..=b, " ");
        } else {
            break;
        }
    }
    s.chars()
        .map(|c| if c.is_alphanumeric() || c.is_whitespace() { c } else { ' ' })
        .collect::<String>()
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
}

/// EnglishTextNormalizer ported from openai/whisper including standalone "1" -> "one" rule.
pub fn normalize_english(input: &str) -> String {
    let mut s = input.to_lowercase();
    for (pat, rep) in [
        ("won't", "will not"),
        ("can't", "can not"),
        ("let's", "let us"),
        ("n't", " not"),
        ("'re", " are"),
        ("'s", " is"),
        ("'d", " would"),
        ("'ll", " will"),
        ("'ve", " have"),
        ("'m", " am"),
    ] {
        s = s.replace(pat, rep);
    }
    let words: Vec<&str> = s.split_whitespace().collect();
    let num_map: HashMap<&str, u64> = HashMap::from([
        ("zero", 0), ("one", 1), ("two", 2), ("three", 3), ("four", 4), ("five", 5),
        ("six", 6), ("seven", 7), ("eight", 8), ("nine", 9), ("ten", 10),
        ("twenty", 20), ("thirty", 30), ("forty", 40), ("fifty", 50),
    ]);
    let mut out: Vec<String> = Vec::new();
    for tok in words {
        if matches!(tok, "hmm" | "mm" | "mhm" | "mmm" | "uh" | "um") {
            continue;
        }
        let cleaned: String = tok
            .chars()
            .filter(|&c| c.is_alphanumeric() || matches!(c, '.' | '%' | '$' | '¢' | '€' | '£'))
            .collect();
        if cleaned.is_empty() {
            continue;
        }
        if cleaned == "1" {
            out.push("one".into());
        } else if cleaned == "1s" {
            out.push("ones".into());
        } else if let Some(n) = num_map.get(cleaned.as_str()) {
            out.push(n.to_string());
        } else {
            out.push(cleaned);
        }
    }
    out.join(" ")
}

pub fn is_turbo_model(model: &str) -> bool {
    model.trim().to_lowercase().contains("turbo")
}

pub fn resolve_translation_strategy(
    stt_model: &str,
    target_language: &str,
    llm_available: bool,
) -> TranslationStrategy {
    let target = target_language.trim().to_lowercase();
    if target.is_empty() {
        return TranslationStrategy::None;
    }
    if is_turbo_model(stt_model) {
        return if llm_available {
            TranslationStrategy::TranscribeThenLlmTranslate
        } else {
            TranslationStrategy::WarnTurboRequiresLlmOrMultilingual
        };
    }
    if llm_available {
        return TranslationStrategy::TranscribeThenLlmTranslate;
    }
    if target == "en" || target == "english" {
        TranslationStrategy::SttTranslate
    } else {
        TranslationStrategy::TranscribeThenLlmTranslate
    }
}

/// Pure-Rust LZ-77 token repetition compression-ratio proxy (plus no_speech_prob guard).
pub fn should_suppress_hallucination(
    text: &str,
    compression_ratio_override: Option<f64>,
    avg_logprob: Option<f64>,
    no_speech_prob: Option<f64>,
) -> (bool, String) {
    let clean = text.trim();
    if clean.is_empty() {
        return (true, "empty".into());
    }
    let ratio = compression_ratio_override.unwrap_or_else(|| {
        let words: Vec<&str> = clean.split_whitespace().collect();
        if words.len() < 6 {
            return 1.0;
        }
        let mut uniq = std::collections::HashSet::new();
        for w in &words {
            uniq.insert(w.to_lowercase());
        }
        words.len() as f64 / uniq.len().max(1) as f64
    });
    if ratio > 2.4 && clean.len() >= 24 {
        return (true, format!("compression_ratio={ratio:.2}"));
    }
    if let Some(nsp) = no_speech_prob {
        if nsp > 0.6 && avg_logprob.map_or(true, |lp| lp < -1.0) {
            return (true, format!("no_speech={nsp:.2}"));
        }
    }
    (false, String::new())
}

pub fn parse_tinydiarize_turns(segments: &[AlignedSegment]) -> Vec<AlignedSegment> {
    let mut out = Vec::new();
    let mut spk_idx = 0usize;
    for seg in segments {
        let has_turn = seg.text.contains("[SPEAKER_TURN]");
        let clean = seg.text.replace("[SPEAKER_TURN]", "").trim().to_owned();
        if !clean.is_empty() {
            let mut copy = seg.clone();
            copy.text = clean;
            copy.speaker = Some(format!("Speaker {}", (spk_idx % 2) + 1));
            out.push(copy);
        }
        if has_turn {
            spk_idx += 1;
        }
    }
    out
}

pub fn assign_word_speakers(
    diarize_segments: &[(f64, f64, &str)],
    segments: &[AlignedSegment],
    fill_nearest: bool,
) -> Vec<AlignedSegment> {
    if segments.is_empty() || diarize_segments.is_empty() {
        return segments.to_vec();
    }
    let mut sorted = diarize_segments.to_vec();
    sorted.sort_by(|a, b| a.0.partial_cmp(&b.0).unwrap_or(Ordering::Equal));

    let pick_speaker = |s: f64, e: f64| -> Option<String> {
        let lo = sorted.partition_point(|x| x.0 < e);
        let mut totals: HashMap<&str, f64> = HashMap::new();
        for &(ds, de, spk) in &sorted[..lo] {
            if de > s {
                let overlap = de.min(e) - ds.max(s);
                if overlap > 0.0 {
                    *totals.entry(spk).or_insert(0.0) += overlap;
                }
            }
        }
        if let Some((best, _)) = totals
            .into_iter()
            .max_by(|a, b| a.1.partial_cmp(&b.1).unwrap_or(Ordering::Equal))
        {
            return Some(best.to_owned());
        }
        if !fill_nearest {
            return None;
        }
        let mid = (s + e) * 0.5;
        sorted
            .iter()
            .min_by(|a, b| {
                let da = (((a.0 + a.1) * 0.5) - mid).abs();
                let db = (((b.0 + b.1) * 0.5) - mid).abs();
                da.partial_cmp(&db).unwrap_or(Ordering::Equal)
            })
            .map(|x| x.2.to_owned())
    };

    segments
        .iter()
        .map(|seg| {
            let mut copy = seg.clone();
            let seg_spk = pick_speaker(seg.start, seg.end).or_else(|| seg.speaker.clone());
            copy.speaker = seg_spk.clone();
            for w in &mut copy.words {
                w.speaker = pick_speaker(w.start, w.end).or_else(|| seg_spk.clone());
            }
            copy
        })
        .collect()
}

pub fn vad_cut_and_merge(
    samples: &[i16],
    sample_rate: u32,
    cfg: &SileroVadConfig,
) -> Vec<vad::AudioChunk> {
    if samples.is_empty() || sample_rate == 0 {
        return Vec::new();
    }
    let win = ((0.03 * sample_rate as f64) as usize).max(1);
    let min_silence_wins = (((cfg.min_silence_duration_ms as f64) / 1000.0) / 0.03) as usize;
    let min_silence_wins = min_silence_wins.max(1);
    let min_speech_s = (cfg.min_speech_duration_ms as f64) / 1000.0;
    let pad_s = (cfg.speech_pad_ms as f64) / 1000.0;
    let total_dur = samples.len() as f64 / sample_rate as f64;

    let mut probs = Vec::new();
    for frame in samples.chunks(win) {
        let rms = vad::rms_energy(frame) / 32768.0;
        probs.push(((rms / 0.02) as f32).min(1.0));
    }

    let mut intervals = Vec::new();
    let mut in_speech = false;
    let mut start_idx = 0usize;
    let mut silent_run = 0usize;
    for (idx, &p) in probs.iter().enumerate() {
        if p >= cfg.threshold {
            if !in_speech {
                in_speech = true;
                start_idx = idx;
            }
            silent_run = 0;
        } else if in_speech {
            silent_run += 1;
            if silent_run >= min_silence_wins {
                let end_idx = (idx + 1 - silent_run).max(start_idx + 1);
                let s = (start_idx as f64 * 0.03 - pad_s).max(0.0);
                let e = (end_idx as f64 * 0.03 + pad_s).min(total_dur);
                if e - s >= min_speech_s {
                    intervals.push((s, e));
                }
                in_speech = false;
                silent_run = 0;
            }
        }
    }
    if in_speech {
        let s = (start_idx as f64 * 0.03 - pad_s).max(0.0);
        if total_dur - s >= min_speech_s {
            intervals.push((s, total_dur));
        }
    }
    if intervals.is_empty() {
        return Vec::new();
    }

    let mut merged = Vec::new();
    let (mut cur_s, mut cur_e) = intervals[0];
    for &(s, e) in &intervals[1..] {
        if e - cur_s <= cfg.max_speech_duration_s {
            cur_e = cur_e.max(e);
        } else {
            merged.push((cur_s, cur_e));
            cur_s = s;
            cur_e = e;
        }
    }
    merged.push((cur_s, cur_e));

    let overlap = cfg.samples_overlap_s.max(0.0);
    let mut spans = Vec::new();
    for (s, e) in merged {
        let mut pos = s;
        while e - pos > cfg.max_speech_duration_s {
            let end_pos = pos + cfg.max_speech_duration_s;
            spans.push((pos, end_pos));
            pos = (end_pos - overlap).max(pos + 0.1);
        }
        spans.push((pos, e));
    }

    spans
        .into_iter()
        .filter_map(|(s, e)| {
            let i0 = ((s * sample_rate as f64).round() as usize).min(samples.len());
            let i1 = ((e * sample_rate as f64).round() as usize).clamp(i0, samples.len());
            (i1 > i0).then(|| vad::AudioChunk {
                start_seconds: s,
                end_seconds: e,
                samples: samples[i0..i1].to_vec(),
            })
        })
        .collect()
}

pub fn interleaved_batch_transcribe<F>(
    chunks: &[vad::AudioChunk],
    batch_size: usize,
    max_context_chars: usize,
    transcribe_chunk: F,
) -> Vec<(vad::AudioChunk, String)>
where
    F: Fn(&vad::AudioChunk, &str) -> String + Sync,
{
    if chunks.is_empty() {
        return Vec::new();
    }
    let b = if batch_size <= 1 { 1 } else { batch_size.min(chunks.len()) };
    let k = chunks.len() / b;
    let m = chunks.len() % b;
    let mut streams: Vec<Vec<(usize, &vad::AudioChunk)>> = Vec::with_capacity(b);
    let mut off = 0usize;
    for s in 0..b {
        let len = k + usize::from(s < m);
        streams.push((0..len).map(|i| (off + i, &chunks[off + i])).collect());
        off += len;
    }

    let mut results = vec![String::new(); chunks.len()];
    let mut tail_ctx = vec![String::new(); b];
    let max_steps = streams.iter().map(Vec::len).max().unwrap_or(0);

    for step in 0..max_steps {
        let step_out: Vec<(usize, usize, String)> = std::thread::scope(|scope| {
            let mut handles = Vec::new();
            for s_idx in 0..b {
                if let Some(&(orig_idx, chunk)) = streams[s_idx].get(step) {
                    let prev_slice = if tail_ctx[s_idx].len() > max_context_chars {
                        let start = tail_ctx[s_idx].len() - max_context_chars;
                        tail_ctx[s_idx]
                            .char_indices()
                            .find(|&(idx, _)| idx >= start)
                            .map(|(idx, _)| &tail_ctx[s_idx][idx..])
                            .unwrap_or("")
                    } else {
                        tail_ctx[s_idx].as_str()
                    };
                    let f = &transcribe_chunk;
                    handles.push(scope.spawn(move || {
                        let txt = f(chunk, prev_slice).trim().to_owned();
                        (s_idx, orig_idx, txt)
                    }));
                }
            }
            handles.into_iter().filter_map(|h| h.join().ok()).collect()
        });
        for (s_idx, orig_idx, txt) in step_out {
            results[orig_idx] = txt.clone();
            if !txt.is_empty() {
                tail_ctx[s_idx] = format!("{} {txt}", tail_ctx[s_idx]).trim().to_owned();
            }
        }
    }

    if b > 1 {
        let redo_out: Vec<(usize, String)> = std::thread::scope(|scope| {
            let mut handles = Vec::new();
            for s_idx in 1..b {
                if let Some(&(orig_idx, chunk)) = streams[s_idx].first() {
                    let wrap_ctx = tail_ctx[s_idx - 1].as_str();
                    if !wrap_ctx.is_empty() {
                        let f = &transcribe_chunk;
                        handles.push(scope.spawn(move || (orig_idx, f(chunk, wrap_ctx).trim().to_owned())));
                    }
                }
            }
            handles.into_iter().filter_map(|h| h.join().ok()).collect()
        });
        for (orig_idx, txt) in redo_out {
            if !txt.is_empty() {
                results[orig_idx] = txt;
            }
        }
    }

    chunks.iter().cloned().zip(results).collect()
}

pub fn export_pro_subtitles(
    segments: &[AlignedSegment],
    format: &str,
    include_speakers: bool,
    highlight_words: bool,
) -> String {
    let fmt_ts = |secs: f64, sep: char, always_h: bool| -> String {
        let ms_tot = (secs.max(0.0) * 1000.0).round() as u64;
        let h = ms_tot / 3_600_000;
        let m = (ms_tot % 3_600_000) / 60_000;
        let s = (ms_tot % 60_000) / 1000;
        let ms = ms_tot % 1000;
        if always_h || h > 0 {
            format!("{h:02}:{m:02}:{s:02}{sep}{ms:03}")
        } else {
            format!("{m:02}:{s:02}{sep}{ms:03}")
        }
    };
    match format.trim_start_matches('.').to_lowercase().as_str() {
        "tsv" => {
            let mut lines = vec!["start\tend\ttext".to_owned()];
            for s in segments {
                let pref = if include_speakers {
                    s.speaker.as_deref().map(|sp| format!("[{sp}] ")).unwrap_or_default()
                } else {
                    String::new()
                };
                lines.push(format!("{}\t{}\t{}{}", (s.start * 1000.0).round() as u64, (s.end * 1000.0).round() as u64, pref, s.text.trim()));
            }
            lines.join("\n") + "\n"
        }
        "vtt" => {
            let mut cues = Vec::new();
            for s in segments {
                let pref = if include_speakers {
                    s.speaker.as_deref().map(|sp| format!("[{sp}] ")).unwrap_or_default()
                } else {
                    String::new()
                };
                cues.push(format!("{} --> {}\n{}{}", fmt_ts(s.start, '.', false), fmt_ts(s.end, '.', false), pref, s.text.trim()));
            }
            format!("WEBVTT\n\n{}\n", cues.join("\n\n"))
        }
        "ass" => {
            let header = "[Script Info]\nScriptType: v4.00+\n\n[V4+ Styles]\nFormat: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\nStyle: Default,Arial,20,&H00FFFFFF,&H0000FFFF,&H00000000,&H64000000,1,2,1,2,10,10,10,1\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n";
            let fmt_ass = |sec: f64| -> String {
                let cs = (sec.max(0.0) * 100.0).round() as u64;
                format!("{}:{:02}:{:02}.{:02}", cs / 360_000, (cs % 360_000) / 6_000, (cs % 6_000) / 100, cs % 100)
            };
            let mut events = Vec::new();
            for s in segments {
                let pref = if include_speakers {
                    s.speaker.as_deref().map(|sp| format!("[{sp}] ")).unwrap_or_default()
                } else {
                    String::new()
                };
                if highlight_words && !s.words.is_empty() {
                    for (hi, w) in s.words.iter().enumerate() {
                        let line = s.words.iter().enumerate().map(|(i, item)| {
                            if i == hi { format!("{{\\u1}}{}{{\\u0}}", item.word) } else { item.word.clone() }
                        }).collect::<Vec<_>>().join(" ");
                        events.push(format!("Dialogue: 0,{},{},Default,,0,0,0,,{}{}", fmt_ass(w.start), fmt_ass(w.end.max(w.start + 0.05)), pref, line));
                    }
                } else {
                    events.push(format!("Dialogue: 0,{},{},Default,,0,0,0,,{}{}", fmt_ass(s.start), fmt_ass(s.end), pref, s.text.trim()));
                }
            }
            format!("{header}{}\n", events.join("\n"))
        }
        _ => segments.iter().enumerate().map(|(idx, s)| {
            format!("{}\n{} --> {}\n{}", idx + 1, fmt_ts(s.start, ',', true), fmt_ts(s.end, ',', true), s.text.trim())
        }).collect::<Vec<_>>().join("\n\n") + "\n",
    }
}
