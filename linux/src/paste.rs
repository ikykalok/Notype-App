//! Consent-based paste through the RemoteDesktop and Clipboard portals. The user
//! grants keyboard and clipboard access in the desktop's own dialog; later sessions
//! use the restore token. A session exists only while one result is delivered.
use crate::{
    diag,
    portal::{
        close_path, proxy, register_host, response, value, Dict, Failure as Portal, DEST, PATH,
    },
};
use futures_util::StreamExt;
use std::{
    io::Write,
    sync::{
        atomic::{AtomicUsize, Ordering},
        Arc,
    },
    time::Duration,
};
use zbus::{
    wire::{OwnedObjectPath, Variant},
    Connection, Proxy,
};
use zeroize::Zeroizing;

const REMOTE: &str = "org.freedesktop.portal.RemoteDesktop";
const CLIPBOARD: &str = "org.freedesktop.portal.Clipboard";
const REQUEST: &str = "org.freedesktop.portal.Request";
const SESSION: &str = "org.freedesktop.portal.Session";
const KEYBOARD: u32 = 1;
const MIME_TYPES: [&str; 2] = ["text/plain;charset=utf-8", "text/plain"];
const CONTROL_L: i32 = 0xffe3;
const KEY_V: i32 = 0x76;
/// Secret Service account that holds the restore token.
pub const TOKEN_ACCOUNT: &str = "portal:remote-desktop";

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Failure {
    /// The portal, or its clipboard support, does not exist on this desktop.
    Unavailable,
    /// Consent is missing, was refused, or did not include both permissions.
    Denied,
    /// Consent was given without permission to remember it.
    NotRemembered,
    Timeout,
}
impl Failure {
    pub fn message(self) -> &'static str {
        match self {
            Self::Unavailable => "This desktop does not offer consent-based pasting. Use Copy and paste manually.",
            Self::Denied => "Paste access was not granted. In the desktop dialog turn on both Allow Remote Interaction and Allow Clipboard Access, then choose Share.",
            Self::NotRemembered => "Paste access was granted once only. Authorize again and keep Remember This Selection ticked.",
            Self::Timeout => "The desktop did not answer in time. Try authorizing paste access again.",
        }
    }
}
impl From<Portal> for Failure {
    fn from(failure: Portal) -> Self {
        match failure {
            Portal::Denied => Self::Denied,
            Portal::Timeout => Self::Timeout,
            _ => Self::Unavailable,
        }
    }
}

pub struct Session {
    connection: Connection,
    path: OwnedObjectPath,
    served: Arc<AtomicUsize>,
    pub token: Option<Zeroizing<String>>,
}
fn integer(results: &Dict, key: &str) -> u32 {
    results
        .get(key)
        .and_then(|v| u32::try_from(v).ok())
        .unwrap_or(0)
}
/// Opens a session with keyboard and clipboard access. Without a valid `token` the
/// desktop asks the user, so interactive callers must allow a long `timeout`.
pub async fn open(token: Option<&str>, timeout: Duration) -> Result<Session, Failure> {
    let connection = tokio::time::timeout(Duration::from_secs(3), Connection::session())
        .await
        .map_err(|_| Failure::Timeout)?
        .map_err(|_| Failure::Unavailable)?;
    let sender = connection
        .unique_name()
        .expect("session bus assigns a name")
        .as_str()
        .trim_start_matches(':')
        .replace('.', "_");
    let path = format!("/org/freedesktop/portal/desktop/session/{sender}/notype_paste");
    let request = |step: &str| format!("/org/freedesktop/portal/desktop/request/{sender}/{step}");
    let work = async {
        register_host(&connection).await?;
        let remote = proxy(&connection, PATH, REMOTE)
            .await
            .map_err(|_| Failure::Unavailable)?;
        // Version 2 introduced restore tokens.
        let version: u32 = remote
            .get_property("version")
            .await
            .map_err(|_| Failure::Unavailable)?;
        let clipboard = proxy(&connection, PATH, CLIPBOARD)
            .await
            .map_err(|_| Failure::Unavailable)?;
        let clipboard_version: u32 = clipboard
            .get_property("version")
            .await
            .map_err(|_| Failure::Unavailable)?;
        if version < 2 || clipboard_version < 1 {
            return Err(Failure::Unavailable);
        }
        let session = OwnedObjectPath::try_from(path.as_str()).map_err(|_| Failure::Unavailable)?;

        let handle = request("create");
        let listener = proxy(&connection, &handle, REQUEST)
            .await
            .map_err(|_| Failure::Unavailable)?;
        let mut answer = listener
            .receive_signal("Response")
            .await
            .map_err(|_| Failure::Unavailable)?;
        let _: OwnedObjectPath = remote
            .call(
                "CreateSession",
                &(Dict::from([
                    ("handle_token".into(), value("create")),
                    ("session_handle_token".into(), value("notype_paste")),
                ]),),
            )
            .await
            .map_err(|_| Failure::Unavailable)?;
        let created = response(&mut answer, Portal::Session).await?;
        if created
            .get("session_handle")
            .and_then(|v| <&str>::try_from(v).ok())
            != Some(path.as_str())
        {
            return Err(Failure::Unavailable);
        }

        let handle = request("select");
        let listener = proxy(&connection, &handle, REQUEST)
            .await
            .map_err(|_| Failure::Unavailable)?;
        let mut answer = listener
            .receive_signal("Response")
            .await
            .map_err(|_| Failure::Unavailable)?;
        let mut options = Dict::from([
            ("handle_token".into(), value("select")),
            ("types".into(), KEYBOARD.into()),
            // Keep the permission until the user revokes it.
            ("persist_mode".into(), 2u32.into()),
        ]);
        if let Some(token) = token {
            options.insert("restore_token".into(), value(token));
        }
        let _: OwnedObjectPath = remote
            .call("SelectDevices", &(&session, options))
            .await
            .map_err(|_| Failure::Unavailable)?;
        response(&mut answer, Portal::Session).await?;
        let _: () = clipboard
            .call("RequestClipboard", &(&session, Dict::new()))
            .await
            .map_err(|_| Failure::Unavailable)?;

        let handle = request("start");
        let listener = proxy(&connection, &handle, REQUEST)
            .await
            .map_err(|_| Failure::Unavailable)?;
        let mut answer = listener
            .receive_signal("Response")
            .await
            .map_err(|_| Failure::Unavailable)?;
        let _: OwnedObjectPath = remote
            .call(
                "Start",
                &(
                    &session,
                    "",
                    Dict::from([("handle_token".into(), value("start"))]),
                ),
            )
            .await
            .map_err(|_| Failure::Unavailable)?;
        let started = response(&mut answer, Portal::Denied).await?;
        let clipboard = started
            .get("clipboard_enabled")
            .and_then(|v| bool::try_from(v).ok())
            .unwrap_or(false);
        let devices = integer(&started, "devices");
        diag!(
            "paste",
            "session started devices={devices} clipboard={clipboard}"
        );
        if devices & KEYBOARD == 0 || !clipboard {
            return Err(Failure::Denied);
        }
        let token = started
            .get("restore_token")
            .and_then(|v| <&str>::try_from(v).ok())
            .filter(|t| !t.is_empty() && t.len() <= 4096)
            .map(|t| Zeroizing::new(t.to_owned()));
        Ok((session, token))
    };
    match tokio::time::timeout(timeout, work)
        .await
        .unwrap_or(Err(Failure::Timeout))
    {
        Ok((path, token)) => Ok(Session {
            connection,
            path,
            served: Arc::default(),
            token,
        }),
        Err(failure) => {
            diag!("paste", "session failed: {failure:?}");
            // Closing the request also dismisses a consent dialog left open.
            let close = Duration::from_millis(500);
            close_path(&connection, &request("start"), REQUEST, close).await;
            close_path(&connection, &path, SESSION, close).await;
            let _ = tokio::time::timeout(close, connection.close()).await;
            Err(failure)
        }
    }
}
impl Session {
    async fn portal(&self, interface: &'static str) -> Result<Proxy<'_>, Failure> {
        proxy(&self.connection, PATH, interface)
            .await
            .map_err(|_| Failure::Unavailable)
    }
    /// How many times the text was handed to a clipboard reader.
    pub fn served(&self) -> usize {
        self.served.load(Ordering::Acquire)
    }
    /// Replaces the clipboard. Succeeds only once the text was actually read, which
    /// desktops with a clipboard manager do immediately so it outlives the session.
    pub async fn copy(&self, text: &str) -> Result<(), Failure> {
        let connection = self.connection.clone();
        let mut transfers = Proxy::new(&connection, DEST, PATH, CLIPBOARD)
            .await
            .map_err(|_| Failure::Unavailable)?
            .receive_signal("SelectionTransfer")
            .await
            .map_err(|_| Failure::Unavailable)?;
        let path = self.path.clone();
        let served = self.served.clone();
        let text = Zeroizing::new(text.to_owned());
        // Ends when `close` shuts the connection down.
        tokio::spawn(async move {
            let Ok(clipboard) = Proxy::new(&connection, DEST, PATH, CLIPBOARD).await else {
                return;
            };
            while let Some(message) = transfers.next().await {
                let Ok((session, mime, serial)) = message
                    .body()
                    .deserialize::<(OwnedObjectPath, String, u32)>()
                else {
                    continue;
                };
                if session != path {
                    continue;
                }
                let mut written = false;
                if MIME_TYPES.contains(&mime.as_str()) {
                    let pipe: zbus::Result<zbus::OwnedFd> =
                        clipboard.call("SelectionWrite", &(&path, serial)).await;
                    if let Ok(pipe) = pipe {
                        // Results are limited to 32 KB, below the pipe capacity.
                        let mut pipe = std::fs::File::from(std::os::fd::OwnedFd::from(pipe));
                        written = pipe.write_all(text.as_bytes()).is_ok();
                    }
                }
                let _: zbus::Result<()> = clipboard
                    .call("SelectionWriteDone", &(&path, serial, written))
                    .await;
                if written {
                    served.fetch_add(1, Ordering::Release);
                }
            }
        });
        let types = Variant::from(MIME_TYPES.to_vec())
            .try_to_owned()
            .map_err(|_| Failure::Unavailable)?;
        let _: () = self
            .portal(CLIPBOARD)
            .await?
            .call(
                "SetSelection",
                &(&self.path, Dict::from([("mime_types".into(), types)])),
            )
            .await
            .map_err(|_| Failure::Unavailable)?;
        for _ in 0..50 {
            if self.served() > 0 {
                return Ok(());
            }
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
        Err(Failure::Timeout)
    }
    /// Sends Ctrl+V. Keys are always released, even if an earlier call failed.
    pub async fn press_paste(&self) -> Result<(), Failure> {
        let remote = self.portal(REMOTE).await?;
        let mut result = Ok(());
        for (key, state) in [(CONTROL_L, 1u32), (KEY_V, 1), (KEY_V, 0), (CONTROL_L, 0)] {
            if state == 1 && result.is_err() {
                continue;
            }
            let sent: zbus::Result<()> = remote
                .call(
                    "NotifyKeyboardKeysym",
                    &(&self.path, Dict::new(), key, state),
                )
                .await;
            if sent.is_err() {
                result = Err(Failure::Unavailable);
            }
        }
        result
    }
    pub async fn close(self) {
        let close = Duration::from_millis(500);
        close_path(&self.connection, self.path.as_str(), SESSION, close).await;
        let _ = tokio::time::timeout(close, self.connection.close()).await;
    }
}
/// Shows the desktop's consent dialog and returns a token for later sessions.
/// Blocking: call from a worker thread, never from GTK.
pub fn authorize() -> Result<Zeroizing<String>, Failure> {
    tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .map_err(|_| Failure::Unavailable)?
        .block_on(async {
            let mut session = open(None, Duration::from_secs(120)).await?;
            let token = session.token.take();
            session.close().await;
            token.ok_or(Failure::NotRemembered)
        })
}
