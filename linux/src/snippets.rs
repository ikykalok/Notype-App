use serde::{Deserialize, Serialize};
use std::time::{SystemTime, UNIX_EPOCH};

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct VoiceSnippet {
    pub id: String,
    pub trigger: String,
    pub replacement: String,
}

pub fn fold_capital_i_dot(value: &str) -> String {
    value.replace('İ', "i")
}

fn is_word_char(c: char) -> bool {
    c.is_alphanumeric() || c == '_'
}

fn calendar_date_utc(epoch_secs: u64) -> (i64, u32, u32, u32, u32, u32, &'static str) {
    let days = (epoch_secs / 86_400) as i64;
    let rem = epoch_secs % 86_400;
    let hour = (rem / 3_600) as u32;
    let minute = ((rem % 3_600) / 60) as u32;
    let weekday = match (days + 4).rem_euclid(7) {
        0 => "Sunday",
        1 => "Monday",
        2 => "Tuesday",
        3 => "Wednesday",
        4 => "Thursday",
        5 => "Friday",
        _ => "Saturday",
    };
    // Howard Hinnant civil-from-days algorithm
    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = (z - era * 146_097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365;
    let y = (yoe as i64) + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = (if mp < 10 { mp + 3 } else { mp - 9 }) as u32;
    let year = y + if m <= 2 { 1 } else { 0 };
    (year, m, d, hour, minute, (rem % 60) as u32, weekday)
}

pub fn resolve_variables(template: &str, clipboard: Option<&str>) -> String {
    if !template.contains("{{") {
        return template.to_owned();
    }
    let epoch = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs();
    let (y, m, d, hr, min, _, weekday) = calendar_date_utc(epoch);
    let iso_date = format!("{y:04}-{m:02}-{d:02}");
    let time_str = format!("{hr:02}:{min:02}");
    let datetime = format!("{iso_date} {time_str}");

    let mut out = template
        .replace("{{date_iso}}", &iso_date)
        .replace("{{date}}", &iso_date)
        .replace("{{time}}", &time_str)
        .replace("{{datetime}}", &datetime)
        .replace("{{weekday}}", weekday)
        .replace("{{timezone}}", "UTC");
    if let Some(clip) = clipboard {
        out = out.replace("{{clipboard}}", clip);
    }
    out
}

pub fn expand_snippets(
    text: &str,
    snippets: &[VoiceSnippet],
    clipboard: Option<&str>,
) -> String {
    if text.is_empty() || snippets.is_empty() {
        return text.to_owned();
    }
    let mut ordered: Vec<(&str, String)> = snippets
        .iter()
        .filter(|s| !s.trigger.trim().is_empty())
        .map(|s| {
            let folded = fold_capital_i_dot(s.trigger.trim())
                .replace('I', "i")
                .replace('ı', "i")
                .to_lowercase();
            (s.replacement.as_str(), folded)
        })
        .collect();
    ordered.sort_by(|a, b| b.1.chars().count().cmp(&a.1.chars().count()));

    let chars: Vec<char> = text.chars().collect();
    let folded_chars: Vec<char> = text
        .chars()
        .map(|c| match c {
            'İ' | 'I' | 'ı' => 'i',
            other => other.to_lowercase().next().unwrap_or(other),
        })
        .collect();

    let mut out = String::with_capacity(text.len());
    let mut i = 0usize;
    while i < chars.len() {
        let prev_is_word = i > 0 && is_word_char(chars[i - 1]);
        let mut matched: Option<(usize, &str)> = None;
        if !prev_is_word {
            for (rep, key) in &ordered {
                let kchars: Vec<char> = key.chars().collect();
                let klen = kchars.len();
                if i + klen <= folded_chars.len() && folded_chars[i..i + klen] == kchars[..] {
                    let next_is_word =
                        i + klen < chars.len() && is_word_char(chars[i + klen]);
                    if !next_is_word {
                        matched = Some((klen, *rep));
                        break;
                    }
                }
            }
        }
        if let Some((klen, rep)) = matched {
            out.push_str(&resolve_variables(rep, clipboard));
            i += klen;
        } else {
            out.push(chars[i]);
            i += 1;
        }
    }
    out
}
