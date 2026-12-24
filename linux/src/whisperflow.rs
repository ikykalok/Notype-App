use crate::{Error, Result};
use reqwest::blocking::Client;
use serde_json::{json, Value};
use std::{
    io::{Read, Write},
    net::TcpStream,
    time::{Duration, SystemTime, UNIX_EPOCH},
};

#[derive(Clone, Debug, PartialEq)]
pub struct ReadyInfo {
    pub status: String,
    pub version: String,
    pub protocol_version: u64,
    pub models: Vec<String>,
    pub model_loaded: bool,
}

#[derive(Default, Debug)]
pub struct StreamState {
    committed: Vec<String>,
    pending_partial: String,
}

impl StreamState {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn apply_server_message(&mut self, raw_json: &str) -> String {
        let Ok(root) = serde_json::from_str::<Value>(raw_json) else {
            return self.current_text();
        };
        let text = root["data"]["text"].as_str().unwrap_or("").trim().to_owned();
        let is_partial = root["is_partial"].as_bool().unwrap_or(true);
        if is_partial {
            self.pending_partial = text;
        } else {
            if !text.is_empty() {
                self.committed.push(text);
            }
            self.pending_partial.clear();
        }
        self.current_text()
    }

    pub fn current_text(&self) -> String {
        let mut parts: Vec<&str> = self
            .committed
            .iter()
            .map(String::as_str)
            .filter(|s| !s.is_empty())
            .collect();
        if !self.pending_partial.is_empty() {
            parts.push(&self.pending_partial);
        }
        parts.join(" ").trim().to_owned()
    }

    pub fn finalized_text(&self) -> String {
        self.committed
            .iter()
            .map(String::as_str)
            .filter(|s| !s.is_empty())
            .collect::<Vec<_>>()
            .join(" ")
    }
}

pub fn to_http_base(raw: &str) -> String {
    let mut u = raw.trim().to_owned();
    if u.is_empty() {
        return "http://127.0.0.1:8181".into();
    }
    if let Some(rest) = u.strip_prefix("ws://") {
        u = format!("http://{rest}");
    } else if let Some(rest) = u.strip_prefix("wss://") {
        u = format!("https://{rest}");
    } else if !u.starts_with("http://") && !u.starts_with("https://") {
        u = format!("http://{u}");
    }
    u = u.trim_end_matches('/').to_owned();
    if let Some(stripped) = u.strip_suffix("/ws") {
        u = stripped.to_owned();
    }
    u
}

pub fn probe_ready(client: &Client, raw_url: &str, api_key: &str) -> Result<ReadyInfo> {
    let url = format!("{}/ready", to_http_base(raw_url));
    let mut req = client.get(&url);
    if !api_key.trim().is_empty() {
        req = req.header("x-api-key", api_key.trim());
    }
    let resp = req.send().map_err(|_| Error::Network)?;
    if !resp.status().is_success() {
        return Err(Error::Http(resp.status().as_u16()));
    }
    let body: Value = resp.json().map_err(|_| Error::Response)?;
    let models = body["models"]
        .as_array()
        .map(|arr| {
            arr.iter()
                .filter_map(|v| v.as_str().map(ToOwned::to_owned))
                .collect()
        })
        .unwrap_or_default();
    Ok(ReadyInfo {
        status: body["status"].as_str().unwrap_or("ok").into(),
        version: body["version"].as_str().unwrap_or("1").into(),
        protocol_version: body["protocol_version"].as_u64().unwrap_or(1),
        models,
        model_loaded: body["model_loaded"].as_bool().unwrap_or(true),
    })
}

pub fn transcribe_pcm_chunk(
    client: &Client,
    raw_url: &str,
    api_key: &str,
    model: &str,
    language: &str,
    wav_or_pcm: &[u8],
) -> Result<String> {
    let pcm = if wav_or_pcm.len() > 44 && &wav_or_pcm[0..4] == b"RIFF" {
        &wav_or_pcm[44..]
    } else {
        wav_or_pcm
    };
    let mut url = url::Url::parse(&format!("{}/transcribe_pcm_chunk", to_http_base(raw_url)))
        .map_err(|_| Error::Invalid("Invalid WhisperFlow URL."))?;
    {
        let mut pairs = url.query_pairs_mut();
        if !model.trim().is_empty() {
            pairs.append_pair("model", model.trim());
        }
        if !language.trim().is_empty() {
            pairs.append_pair("language", language.trim());
        }
    }
    let mut req = client
        .post(url)
        .header("Content-Type", "application/octet-stream")
        .body(pcm.to_vec());
    if !api_key.trim().is_empty() {
        req = req.header("x-api-key", api_key.trim());
    }
    let resp = req.send().map_err(|_| Error::Network)?;
    if !resp.status().is_success() {
        return Err(Error::Http(resp.status().as_u16()));
    }
    let val: Value = resp.json().map_err(|_| Error::Response)?;
    let text = val["text"]
        .as_str()
        .or_else(|| val["data"]["text"].as_str())
        .unwrap_or("")
        .trim()
        .to_owned();
    Ok(text)
}

/// Pure-stdlib RFC 6455 client for local/LAN `ws://` WhisperFlow Protocol v1 streaming.
pub struct WhisperFlowWsSession {
    stream: TcpStream,
    state: StreamState,
}

impl WhisperFlowWsSession {
    pub fn connect(
        raw_url: &str,
        api_key: &str,
        model: &str,
        language: &str,
        prompt: &str,
    ) -> Result<Self> {
        let http_base = to_http_base(raw_url);
        let parsed = url::Url::parse(&http_base).map_err(|_| Error::Invalid("Invalid WebSocket URL."))?;
        let host = parsed.host_str().ok_or(Error::Invalid("Missing host"))?;
        let port = parsed.port().unwrap_or(8181);
        let mut stream = TcpStream::connect((host, port)).map_err(|_| Error::Network)?;
        stream.set_read_timeout(Some(Duration::from_secs(6))).ok();
        stream.set_write_timeout(Some(Duration::from_secs(6))).ok();

        let nonce = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_nanos();
        let ws_key = format!("{:016x}==", nonce & 0xffff_ffff_ffff_ffff);
        let key_header = if api_key.trim().is_empty() {
            String::new()
        } else {
            format!("x-api-key: {}\r\n", api_key.trim())
        };
        let handshake = format!(
            "GET /ws HTTP/1.1\r\nHost: {host}:{port}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: {ws_key}\r\nSec-WebSocket-Version: 13\r\n{key_header}\r\n"
        );
        stream.write_all(handshake.as_bytes()).map_err(|_| Error::Network)?;

        let mut resp_buf = [0u8; 1024];
        let n = stream.read(&mut resp_buf).map_err(|_| Error::Network)?;
        let header_str = String::from_utf8_lossy(&resp_buf[..n]);
        if !header_str.contains("101") {
            return Err(Error::Network);
        }

        let mut session = Self {
            stream,
            state: StreamState::new(),
        };
        let mut start = json!({"type": "start"});
        if !model.trim().is_empty() {
            start["model"] = json!(model.trim());
        }
        if !language.trim().is_empty() {
            start["language"] = json!(language.trim());
        }
        if !prompt.trim().is_empty() {
            start["prompt"] = json!(prompt.trim());
        }
        session.send_frame(0x1, start.to_string().as_bytes())?;
        Ok(session)
    }

    pub fn send_pcm16k(&mut self, pcm_bytes: &[u8]) -> Result<()> {
        if pcm_bytes.is_empty() {
            return Ok(());
        }
        self.send_frame(0x2, pcm_bytes)
    }

    pub fn stop_and_collect(&mut self) -> Result<String> {
        self.send_frame(0x1, br#"{"type":"stop"}"#)?;
        while let Ok((opcode, payload)) = self.read_frame() {
            if opcode == 0x8 {
                break;
            }
            if opcode == 0x1 {
                if let Ok(text) = std::str::from_utf8(&payload) {
                    let is_final = serde_json::from_str::<Value>(text)
                        .ok()
                        .and_then(|v| v["is_partial"].as_bool())
                        == Some(false);
                    self.state.apply_server_message(text);
                    if is_final {
                        break;
                    }
                }
            }
        }
        Ok(self.state.current_text())
    }

    fn send_frame(&mut self, opcode: u8, payload: &[u8]) -> Result<()> {
        let mut frame = Vec::with_capacity(14 + payload.len());
        frame.push(0x80 | opcode);
        let len = payload.len();
        if len < 126 {
            frame.push(0x80 | (len as u8));
        } else if len <= 65_535 {
            frame.push(0x80 | 126);
            frame.extend_from_slice(&(len as u16).to_be_bytes());
        } else {
            frame.push(0x80 | 127);
            frame.extend_from_slice(&(len as u64).to_be_bytes());
        }
        let mask: [u8; 4] = [0x37, 0xfa, 0x21, 0x3d];
        frame.extend_from_slice(&mask);
        for (i, &b) in payload.iter().enumerate() {
            frame.push(b ^ mask[i % 4]);
        }
        self.stream.write_all(&frame).map_err(|_| Error::Network)
    }

    fn read_frame(&mut self) -> Result<(u8, Vec<u8>)> {
        let mut hdr = [0u8; 2];
        self.stream.read_exact(&mut hdr).map_err(|_| Error::Network)?;
        let opcode = hdr[0] & 0x0F;
        let masked = (hdr[1] & 0x80) != 0;
        let mut len = (hdr[1] & 0x7F) as usize;
        if len == 126 {
            let mut ext = [0u8; 2];
            self.stream.read_exact(&mut ext).map_err(|_| Error::Network)?;
            len = u16::from_be_bytes(ext) as usize;
        } else if len == 127 {
            let mut ext = [0u8; 8];
            self.stream.read_exact(&mut ext).map_err(|_| Error::Network)?;
            len = u64::from_be_bytes(ext) as usize;
        }
        if len > 4_194_304 {
            return Err(Error::Response);
        }
        let mut mask = [0u8; 4];
        if masked {
            self.stream.read_exact(&mut mask).map_err(|_| Error::Network)?;
        }
        let mut payload = vec![0u8; len];
        self.stream.read_exact(&mut payload).map_err(|_| Error::Network)?;
        if masked {
            for (i, b) in payload.iter_mut().enumerate() {
                *b ^= mask[i % 4];
            }
        }
        Ok((opcode, payload))
    }
}
