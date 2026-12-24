use notype_linux::{
    adapters,
    config::{endpoint, Config},
    notes_meetings::{self, ImportedTranscriptSegment, MeetingSegment, MeetingSession, TypewriterNote},
    offline_whisper::{OfflineModelManager, OFFLINE_MODEL_CATALOG},
    snippets::{self, VoiceSnippet},
    vad,
    whisper_normalizers::{self, AlignedSegment, AlignedWord, SileroVadConfig, TranslationStrategy},
    whisperflow::StreamState,
};
use serde_json::json;

#[test]
fn vad_silence_trim_and_endpoint_detector() {
    let silence = vec![0i16; 16_000];
    assert!(vad::is_silent(&silence, vad::DEFAULT_SILENCE_THRESHOLD));
    assert!(vad::trim_silence(&silence, vad::DEFAULT_SILENCE_THRESHOLD, 800, 5920).is_empty());

    let speech: Vec<i16> = (0..8_000).map(|i| (8000.0 * (i as f64 * 0.2).sin()) as i16).collect();
    let mut padded = vec![0i16; 8_000];
    padded.extend_from_slice(&speech);
    padded.extend(vec![0i16; 16_000]);
    assert!(!vad::is_silent(&padded, vad::DEFAULT_SILENCE_THRESHOLD));
    let trimmed = vad::trim_silence(&padded, vad::DEFAULT_SILENCE_THRESHOLD, 800, 5920);
    assert!(trimmed.len() < padded.len() && trimmed.len() >= speech.len());

    let mut detector = vad::PauseEndpointDetector::new(16_000, 200.0, vad::DEFAULT_SILENCE_THRESHOLD);
    assert!(!detector.feed(&speech));
    let pause_chunk = vec![0i16; 1_600];
    assert!(!detector.feed(&pause_chunk));
    assert!(detector.feed(&pause_chunk));
}

#[test]
fn whisperflow_stream_state_and_ws_lan_endpoint() {
    let mut state = StreamState::new();
    assert_eq!(state.apply_server_message(r#"{"is_partial":true,"data":{"text":"hello"}}"#), "hello");
    assert_eq!(state.apply_server_message(r#"{"is_partial":false,"data":{"text":"Hello, world."}}"#), "Hello, world.");
    assert_eq!(state.finalized_text(), "Hello, world.");

    assert!(endpoint("ws://127.0.0.1:8181", "ws").is_ok());
    assert!(endpoint("http://192.168.1.42:31415/v1", "models").is_ok());
    assert!(endpoint("http://example.com/v1", "models").is_err());
}

#[test]
fn snippets_unicode_boundary_and_turkish_folding() {
    let list = vec![
        VoiceSnippet {
            id: "1".into(),
            trigger: "insert email".into(),
            replacement: "team@notype.app".into(),
        },
        VoiceSnippet {
            id: "2".into(),
            trigger: "İstanbul note".into(),
            replacement: "Signed at İstanbul".into(),
        },
    ];
    let expanded = snippets::expand_snippets("Please insert email and read istanbul note", &list, None);
    assert_eq!(expanded, "Please team@notype.app and read Signed at İstanbul");
    assert_eq!(snippets::expand_snippets("reinsert emailx", &list, None), "reinsert emailx");
}

#[test]
fn adapters_and_notes_meetings_helpers() {
    assert_eq!(adapters::sarvam_language_code("hi").as_deref(), Some("hi-IN"));
    assert_eq!(adapters::sarvam_language_code("en-US").as_deref(), Some("en-IN"));
    assert_eq!(adapters::sarvam_language_code(""), None);
    let payload = json!({"data":{"results":[{"transcript":"Namaste"}]}});
    assert_eq!(adapters::extract_json_dot_path(&payload, "data.results.0.transcript"), "Namaste");
    assert_eq!(adapters::strip_think_tags("<think>reasoning</think>Cleaned"), "Cleaned");

    let segs = vec![ImportedTranscriptSegment {
        start_seconds: 0.0,
        end_seconds: 2.5,
        text: "Hello".into(),
    }];
    assert!(notes_meetings::export_srt(&segs).contains("00:00:00,000 --> 00:00:02,500"));

    let mut session = MeetingSession {
        id: "m1".into(),
        title: "Sync".into(),
        folder: "Meetings".into(),
        pinned: false,
        segments: vec![MeetingSegment {
            id: "s1".into(),
            start_ms: 0,
            end_ms: 1000,
            speaker: "Speaker 1".into(),
            text: "Hi".into(),
        }],
        ai_summary: String::new(),
        updated_epoch: 1,
    };
    notes_meetings::rename_meeting_speaker(&mut session, "Speaker 1", "Harsh");
    assert_eq!(session.segments[0].speaker, "Harsh");

    let notes = vec![
        TypewriterNote {
            id: "1".into(),
            title: "Alpha".into(),
            content: "Draft body".into(),
            folder: "Work".into(),
            pinned: false,
            updated_epoch: 10,
        },
        TypewriterNote {
            id: "2".into(),
            title: "Beta".into(),
            content: "Pinned note".into(),
            folder: "Work".into(),
            pinned: true,
            updated_epoch: 5,
        },
    ];
    let found = notes_meetings::search_notes(&notes, "", Some("Work"));
    assert_eq!(found[0].id, "2");

    // Ensure backward-compatible partial config loads with defaults
    let cfg: Config = serde_json::from_str(r#"{"schema":1}"#).unwrap();
    assert!(cfg.vad_trim_silence);
}

#[test]
fn offline_catalog_normalizers_interleaved_batch_and_subtitles() {
    assert!(OFFLINE_MODEL_CATALOG.len() >= 10);
    let tmp = tempfile::tempdir().unwrap();
    let mgr = OfflineModelManager::new(tmp.path().to_path_buf());
    let src = tmp.path().join("ggml-tiny.en-q5_1.bin");
    let mut bytes = b"lmgg".to_vec();
    bytes.resize(5000, 0);
    std::fs::write(&src, bytes).unwrap();
    assert!(mgr.is_downloaded("tiny.en-q5_1"));

    assert!(whisper_normalizers::WHISPER_LANGUAGES.len() >= 99);
    assert_eq!(
        whisper_normalizers::normalize_english("I saw 1 cat and $1 or 1.5%"),
        "i saw one cat and $1 or 1.5%"
    );
    assert_eq!(
        whisper_normalizers::resolve_translation_strategy("large-v3-turbo", "English", false),
        TranslationStrategy::WarnTurboRequiresLlmOrMultilingual
    );

    let speech: Vec<i16> = (0..16_000).map(|i| (8000.0 * (i as f64 * 0.2).sin()) as i16).collect();
    let mut full = speech.clone();
    full.extend(vec![0i16; 32_000]);
    full.extend(&speech);
    let merged = whisper_normalizers::vad_cut_and_merge(
        &full,
        16_000,
        &SileroVadConfig {
            max_speech_duration_s: 1.5,
            ..Default::default()
        },
    );
    assert!(merged.len() >= 2);
    let batched = whisper_normalizers::interleaved_batch_transcribe(&merged, 2, 120, |chunk, _ctx| {
        format!("S@{}", chunk.start_seconds.round() as i64)
    });
    assert_eq!(batched.len(), merged.len());

    let segs = vec![AlignedSegment {
        start: 0.0,
        end: 3.0,
        text: "Hello world".into(),
        speaker: None,
        no_speech_prob: 0.0,
        words: vec![
            AlignedWord { word: "Hello".into(), start: 0.1, end: 0.5, confidence: 0.9, speaker: None },
            AlignedWord { word: "world".into(), start: 1.8, end: 2.4, confidence: 0.5, speaker: None },
        ],
    }];
    let diarized = whisper_normalizers::assign_word_speakers(
        &[(0.0, 1.4, "SPEAKER_00"), (1.5, 3.0, "SPEAKER_01")],
        &segs,
        true,
    );
    assert_eq!(diarized[0].words[0].speaker.as_deref(), Some("SPEAKER_00"));
    assert_eq!(diarized[0].words[1].speaker.as_deref(), Some("SPEAKER_01"));

    let vtt = whisper_normalizers::export_pro_subtitles(&diarized, "vtt", true, false);
    let tsv = whisper_normalizers::export_pro_subtitles(&diarized, "tsv", false, false);
    let ass = whisper_normalizers::export_pro_subtitles(&diarized, "ass", false, true);
    assert!(vtt.starts_with("WEBVTT"));
    assert!(tsv.contains("start\tend\ttext"));
    assert!(ass.contains("Dialogue: 0,"));
}
