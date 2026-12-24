pub const DEFAULT_SAMPLE_RATE: u32 = 16_000;
pub const DEFAULT_SILENCE_THRESHOLD: i32 = 400;
pub const DEFAULT_LEAD_TRIM_FRAMES: usize = 800;
pub const DEFAULT_TAIL_TRIM_FRAMES: usize = 5_920;
pub const DEFAULT_PAUSE_MS: f64 = 600.0;

#[derive(Clone, Debug, PartialEq)]
pub struct AudioChunk {
    pub start_seconds: f64,
    pub end_seconds: f64,
    pub samples: Vec<i16>,
}

pub fn rms_energy(samples: &[i16]) -> f64 {
    if samples.is_empty() {
        return 0.0;
    }
    let sum_sq: f64 = samples.iter().map(|&s| (s as f64) * (s as f64)).sum();
    (sum_sq / samples.len() as f64).sqrt()
}

pub fn zero_crossing_rate(samples: &[i16]) -> f64 {
    if samples.len() < 2 {
        return 0.0;
    }
    let mut crossings = 0usize;
    let mut prev = samples[0] >= 0;
    for &s in &samples[1..] {
        let cur = s >= 0;
        if cur != prev {
            crossings += 1;
            prev = cur;
        }
    }
    crossings as f64 / (samples.len() - 1) as f64
}

pub fn is_silent(samples: &[i16], threshold: i32) -> bool {
    if samples.is_empty() {
        return true;
    }
    let mut peak = 0i32;
    let mut sum_abs = 0i64;
    for &s in samples {
        let a = (s as i32).abs();
        if a > peak {
            peak = a;
        }
        sum_abs += a as i64;
    }
    let mean_abs = sum_abs as f64 / samples.len() as f64;
    let zcr = zero_crossing_rate(samples);
    if (peak as f64) < (threshold as f64) * 1.1 && mean_abs < (threshold as f64) * 0.35 {
        return true;
    }
    zcr > 0.45 && mean_abs < (threshold as f64) * 0.5
}

pub fn trim_silence(
    samples: &[i16],
    threshold: i32,
    lead_keep_frames: usize,
    tail_keep_frames: usize,
) -> Vec<i16> {
    let Some(first) = samples.iter().position(|&s| (s as i32).abs() >= threshold) else {
        return Vec::new();
    };
    let Some(last) = samples.iter().rposition(|&s| (s as i32).abs() >= threshold) else {
        return Vec::new();
    };
    let start = first.saturating_sub(lead_keep_frames);
    let end = (last + 1 + tail_keep_frames).min(samples.len());
    samples[start..end].to_vec()
}

pub fn resample_pcm16(samples: &[i16], from_rate: u32, to_rate: u32) -> Vec<i16> {
    if samples.is_empty() || from_rate == 0 || to_rate == 0 || from_rate == to_rate {
        return samples.to_vec();
    }
    let ratio = from_rate as f64 / to_rate as f64;
    let out_len = ((samples.len() as f64 / ratio) as usize).max(1);
    let mut out = Vec::with_capacity(out_len);
    let n = samples.len();
    for i in 0..out_len {
        let pos = i as f64 * ratio;
        let idx = pos as usize;
        if idx >= n - 1 {
            out.push(samples[n - 1]);
        } else {
            let frac = pos - idx as f64;
            let interp =
                (samples[idx] as f64) * (1.0 - frac) + (samples[idx + 1] as f64) * frac;
            out.push(interp.round().clamp(i16::MIN as f64, i16::MAX as f64) as i16);
        }
    }
    out
}

pub fn wav_from_pcm16(samples: &[i16], sample_rate: u32) -> Vec<u8> {
    let data_size = (samples.len() * 2) as u32;
    let mut out = Vec::with_capacity(44 + data_size as usize);
    out.extend_from_slice(b"RIFF");
    out.extend_from_slice(&(36 + data_size).to_le_bytes());
    out.extend_from_slice(b"WAVEfmt ");
    out.extend_from_slice(&16u32.to_le_bytes());
    out.extend_from_slice(&1u16.to_le_bytes());
    out.extend_from_slice(&1u16.to_le_bytes());
    out.extend_from_slice(&sample_rate.to_le_bytes());
    out.extend_from_slice(&(sample_rate * 2).to_le_bytes());
    out.extend_from_slice(&2u16.to_le_bytes());
    out.extend_from_slice(&16u16.to_le_bytes());
    out.extend_from_slice(b"data");
    out.extend_from_slice(&data_size.to_le_bytes());
    for &s in samples {
        out.extend_from_slice(&s.to_le_bytes());
    }
    out
}

pub fn silence_chunk_pcm16(
    samples: &[i16],
    max_seconds: f64,
    max_bytes: usize,
    sample_rate: u32,
    snap_seconds: f64,
    quiet_frame_ms: usize,
) -> Vec<AudioChunk> {
    if samples.is_empty() {
        return Vec::new();
    }
    let max_by_time = ((max_seconds * sample_rate as f64) as usize).max(1);
    let max_by_bytes = (max_bytes.saturating_sub(44) / 2).max(1);
    let max_frames = max_by_time.min(max_by_bytes);
    let hold_frames = ((snap_seconds * sample_rate as f64) as usize).min(max_frames / 2);
    let quiet_frames = ((sample_rate as usize * quiet_frame_ms) / 1000).max(1);

    let mut chunks = Vec::new();
    let mut pos = 0usize;
    let total = samples.len();

    while pos < total {
        let remaining = total - pos;
        let cut = if remaining <= max_frames {
            total
        } else {
            let search_start = pos + hold_frames;
            let search_end = pos + max_frames;
            let frame_count = ((search_end - search_start) / quiet_frames).max(1);
            let mut best_frame = 0usize;
            let mut best_energy = f64::INFINITY;
            for f in 0..frame_count {
                let f_start = search_start + f * quiet_frames;
                let f_end = (f_start + quiet_frames).min(total);
                let energy: f64 = samples[f_start..f_end]
                    .iter()
                    .map(|&s| (s as f64) * (s as f64))
                    .sum();
                if energy < best_energy {
                    best_energy = energy;
                    best_frame = f;
                }
            }
            (search_start + best_frame * quiet_frames + quiet_frames / 2)
                .clamp(pos + 1, pos + max_frames)
        };
        chunks.push(AudioChunk {
            start_seconds: pos as f64 / sample_rate as f64,
            end_seconds: cut as f64 / sample_rate as f64,
            samples: samples[pos..cut].to_vec(),
        });
        pos = cut;
    }
    chunks
}

pub struct PauseEndpointDetector {
    sample_rate: u32,
    pause_ms: f64,
    threshold: i32,
    pub has_speech: bool,
    pub silent_ms: f64,
}

impl PauseEndpointDetector {
    pub fn new(sample_rate: u32, pause_ms: f64, threshold: i32) -> Self {
        Self {
            sample_rate: sample_rate.max(1),
            pause_ms,
            threshold,
            has_speech: false,
            silent_ms: 0.0,
        }
    }

    pub fn feed(&mut self, samples: &[i16]) -> bool {
        if samples.is_empty() {
            return false;
        }
        let chunk_ms = (samples.len() as f64 / self.sample_rate as f64) * 1000.0;
        if is_silent(samples, self.threshold) {
            if self.has_speech {
                self.silent_ms += chunk_ms;
            }
        } else {
            self.has_speech = true;
            self.silent_ms = 0.0;
        }
        self.has_speech && self.silent_ms >= self.pause_ms
    }

    pub fn reset(&mut self) {
        self.has_speech = false;
        self.silent_ms = 0.0;
    }
}
