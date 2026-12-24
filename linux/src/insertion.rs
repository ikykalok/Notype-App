//! Opt-in insertion. AT-SPI identifies and checks the focused field, and writes to it
//! directly where the application supports that. Otherwise, with separate consent, the
//! result is pasted through the desktop portal after the same checks. Only the focused
//! editable field is read, locally, for change detection.
use crate::{diag, paste};
use futures_util::StreamExt;
use std::{
    collections::HashMap,
    sync::{
        atomic::{AtomicBool, Ordering},
        mpsc, Arc, Mutex,
    },
    time::Duration,
};
use tokio::sync::mpsc as async_mpsc;
use zbus::{
    proxy::CacheProperties,
    wire::{OwnedObjectPath, OwnedVariant},
    Connection, MatchRule, MessageStream, Proxy,
};
use zeroize::Zeroizing;

type Reference = (String, OwnedObjectPath);
const ACCESSIBLE: &str = "org.a11y.atspi.Accessible";
const TEXT: &str = "org.a11y.atspi.Text";
const EDITABLE_TEXT: &str = "org.a11y.atspi.EditableText";
const MAX_TEXT: usize = 32_000;
/// Browsers nest focused fields deeply; the walk is bounded by the capture deadline.
const MAX_DEPTH: usize = 256;
const ROLE_PASSWORD: u32 = 40;
const ROLE_TERMINAL: u32 = 60;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Delivery {
    /// Written to the field and read back.
    Inserted,
    /// Pasted, and the field's text changed accordingly.
    Pasted,
    /// The paste keystroke was sent, but the application cannot confirm it.
    PasteSent,
    /// The accessibility service is not connected.
    Disconnected,
    /// The application does not say which field has focus.
    NoField,
    /// The field is known, but can neither be written directly nor pasted into.
    Unsupported,
    /// Portal access was refused, revoked or timed out.
    PasteDenied,
    OwnWindow,
    Terminal,
    UnsafeField,
    Changed,
    Unconfirmed,
    Cancelled,
}
impl Delivery {
    pub fn message(self) -> &'static str {
        match self {
            Self::Inserted => "Inserted into the focused text field and verified. Result retained here.",
            Self::Pasted => "Pasted into the focused text field and verified. Result retained here and on the clipboard.",
            Self::PasteSent => "Paste sent to the focused application, which cannot confirm it. Check the destination before pasting again.",
            Self::Disconnected => "Result retained. The desktop accessibility service is not connected, so no destination could be checked.",
            Self::NoField => "Result retained. This application does not report its focused field to the desktop, so nothing was inserted.",
            Self::Unsupported => "Result retained. This field does not accept direct insertion. Authorize portal paste in Settings to insert here automatically.",
            Self::PasteDenied => "Result retained. The desktop refused paste access. Authorize portal paste again in Settings.",
            Self::OwnWindow => "Result retained. Notype itself was focused. Start with your global shortcut while the destination field is focused.",
            Self::Terminal => "Result retained. Terminals are skipped because inserted text could run as a command.",
            Self::UnsafeField => "Result retained. Automatic insertion skips password, read-only, selected-text and oversized fields, and controls that are not text fields.",
            Self::Changed => "Result retained. Focus, text or cursor changed during dictation; nothing was inserted.",
            Self::Unconfirmed => "Result retained. Insertion could not be confirmed. Check the destination before copying to avoid a duplicate.",
            Self::Cancelled => "Insertion cancelled. Result retained.",
        }
    }
    /// The destination has, or may have, received the text.
    pub fn may_have_written(self) -> bool {
        matches!(
            self,
            Self::Inserted | Self::Pasted | Self::PasteSent | Self::Unconfirmed
        )
    }
}
/// What happened to one result, including the clipboard.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Report {
    pub delivery: Delivery,
    /// The desktop has read the result into its clipboard.
    pub copied: bool,
}
impl Report {
    pub fn message(self) -> String {
        let hint = match (self.delivery, self.copied) {
            (d, _) if d.may_have_written() => "",
            (Delivery::Cancelled, _) => "",
            (_, true) => " It is on the clipboard: press Ctrl+V in the destination.",
            (_, false) => " Use Copy and paste manually.",
        };
        format!("{}{hint}", self.delivery.message())
    }
}
impl From<Delivery> for Report {
    fn from(delivery: Delivery) -> Self {
        Self {
            delivery,
            copied: false,
        }
    }
}
/// Paste permission for one delivery. Absent when the user has not enabled it.
pub struct PasteAccess {
    pub token: Zeroizing<String>,
    /// Also paste when the active application hides its focused field.
    pub unverified: bool,
}
/// Change to the stored restore token after a delivery.
pub enum TokenUpdate {
    Keep,
    Replace(Zeroizing<String>),
    Forget,
}
type Result<T> = std::result::Result<T, Delivery>;
struct Snapshot {
    field: Reference,
    window: Reference,
    text: Zeroizing<String>,
    caret: i32,
}
/// Destination observed when recording started.
enum Target {
    Field(Snapshot),
    /// Only the active window is known.
    Window(Reference),
}
struct Job {
    target: Result<Target>,
    text: Zeroizing<String>,
    paste: Option<PasteAccess>,
    cancelled: Arc<AtomicBool>,
    expired: Arc<AtomicBool>,
    done: mpsc::Sender<(Report, TokenUpdate)>,
}
impl Job {
    fn stopped(&self) -> bool {
        self.cancelled.load(Ordering::Acquire) || self.expired.load(Ordering::Acquire)
    }
}
enum Command {
    Capture(Option<Reference>, mpsc::Sender<Result<Target>>),
    Deliver(Job),
    Stop,
}
#[derive(Clone)]
pub struct Integration {
    commands: async_mpsc::UnboundedSender<Command>,
    focused: Arc<Mutex<Option<Reference>>>,
    ready: Arc<AtomicBool>,
    enabled: Arc<AtomicBool>,
}
pub struct Ticket {
    target: mpsc::Receiver<Result<Target>>,
    commands: async_mpsc::UnboundedSender<Command>,
}
impl Ticket {
    /// Run on the existing pipeline worker, never on GTK. Tickets are consumed;
    /// a delayed or ambiguous write is never automatically retried.
    pub fn deliver(
        self,
        text: String,
        cancelled: Arc<AtomicBool>,
        paste: Option<PasteAccess>,
    ) -> (Report, TokenUpdate) {
        let text = Zeroizing::new(text);
        if cancelled.load(Ordering::Acquire) {
            return (Delivery::Cancelled.into(), TokenUpdate::Keep);
        }
        let target = self
            .target
            .recv_timeout(Duration::from_secs(3))
            .unwrap_or(Err(Delivery::Disconnected));
        let (done, result) = mpsc::channel();
        let expired = Arc::new(AtomicBool::new(false));
        let job = Job {
            target,
            text,
            paste,
            cancelled,
            expired: expired.clone(),
            done,
        };
        if self.commands.send(Command::Deliver(job)).is_err() {
            return (Delivery::Disconnected.into(), TokenUpdate::Keep);
        }
        let outcome = result
            .recv_timeout(Duration::from_secs(12))
            .unwrap_or((Delivery::Unconfirmed.into(), TokenUpdate::Keep));
        expired.store(true, Ordering::Release);
        outcome
    }
}
impl Integration {
    pub fn start() -> Self {
        let (commands, receive) = async_mpsc::unbounded_channel();
        let focused = Arc::new(Mutex::new(None));
        let ready = Arc::new(AtomicBool::new(false));
        let enabled = Arc::new(AtomicBool::new(true));
        let integration = Self {
            commands,
            focused: focused.clone(),
            ready: ready.clone(),
            enabled: enabled.clone(),
        };
        std::thread::spawn(move || {
            if let Ok(runtime) = tokio::runtime::Builder::new_current_thread()
                .enable_all()
                .build()
            {
                let ended = runtime.block_on(run(receive, focused.clone(), ready.clone(), enabled));
                diag!("insertion", "accessibility connection ended: {ended:?}");
            }
            ready.store(false, Ordering::Release);
            if let Ok(mut focused) = focused.lock() {
                *focused = None;
            }
        });
        integration
    }
    pub fn ready(&self) -> bool {
        self.ready.load(Ordering::Acquire)
    }
    /// Whether desktop accessibility is switched on. Some applications, such as
    /// Firefox, publish nothing while it is off. GTK 4 applications always do.
    pub fn desktop_enabled(&self) -> bool {
        self.enabled.load(Ordering::Acquire)
    }
    /// Remembers the current destination. `None` when not connected.
    pub fn prepare(&self) -> Option<Ticket> {
        if !self.ready() {
            return None;
        }
        let reference = self.focused.lock().ok()?.clone();
        let (send, target) = mpsc::channel();
        self.commands.send(Command::Capture(reference, send)).ok()?;
        Some(Ticket {
            target,
            commands: self.commands.clone(),
        })
    }
    pub fn stop(&self) {
        self.ready.store(false, Ordering::Release);
        let _ = self.commands.send(Command::Stop);
    }
}
fn has(states: &[u32], bit: usize) -> bool {
    states
        .get(bit / 32)
        .is_some_and(|word| word & (1 << (bit % 32)) != 0)
}
async fn proxy<'a>(
    connection: &'a Connection,
    target: &'a Reference,
    interface: &'a str,
) -> Result<Proxy<'a>> {
    zbus::proxy::Builder::new(connection)
        .destination(target.0.as_str())
        .path(target.1.as_str())
        .interface(interface)
        .cache_properties(CacheProperties::No)
        .build()
        .await
        .map_err(|_| Delivery::NoField)
}
async fn states(connection: &Connection, field: &Reference) -> Result<Vec<u32>> {
    proxy(connection, field, ACCESSIBLE)
        .await?
        .call("GetState", &())
        .await
        .map_err(|_| Delivery::NoField)
}
/// Checks that the field is focused, editable and not sensitive. Returns whether the
/// application implements direct insertion for it.
async fn safe_field(connection: &Connection, field: &Reference) -> Result<bool> {
    let p = proxy(connection, field, ACCESSIBLE).await?;
    let role: u32 = p
        .call("GetRole", &())
        .await
        .map_err(|_| Delivery::NoField)?;
    // Check before ever reading Text properties.
    if role == ROLE_PASSWORD {
        return Err(Delivery::UnsafeField);
    }
    let state = states(connection, field).await?;
    // 6 DEFUNCT, 12 FOCUSED, 25 SHOWING, 30 VISIBLE.
    if has(&state, 6) || ![12, 25, 30].iter().all(|b| has(&state, *b)) {
        return Err(Delivery::Changed);
    }
    if role == ROLE_TERMINAL {
        return Err(Delivery::Terminal);
    }
    // 7 EDITABLE, 24 SENSITIVE, 43 READ_ONLY. GTK4 exposes SENSITIVE but not
    // ENABLED. Requiring ENABLED would reject working GTK fields.
    if has(&state, 43) || ![7, 24].iter().all(|b| has(&state, *b)) {
        return Err(Delivery::UnsafeField);
    }
    let interfaces: Vec<String> = p
        .call("GetInterfaces", &())
        .await
        .map_err(|_| Delivery::NoField)?;
    if !interfaces.iter().any(|i| i == TEXT) {
        return Err(Delivery::NoField);
    }
    // Chromium implements Text but not EditableText.
    Ok(interfaces.iter().any(|i| i == EDITABLE_TEXT))
}
async fn active_window(connection: &Connection, field: &Reference) -> Result<Reference> {
    let mut parent = field.clone();
    for _ in 0..MAX_DEPTH {
        let p = proxy(connection, &parent, ACCESSIBLE).await?;
        let role: u32 = p
            .call("GetRole", &())
            .await
            .map_err(|_| Delivery::NoField)?;
        if [16, 23, 69].contains(&role) {
            return if has(&states(connection, &parent).await?, 1) {
                Ok(parent)
            } else {
                Err(Delivery::Changed)
            };
        }
        parent = p
            .get_property("Parent")
            .await
            .map_err(|_| Delivery::NoField)?;
        if parent.0.is_empty() || parent.1.as_str() == "/org/a11y/atspi/null" {
            break;
        }
    }
    Err(Delivery::NoField)
}
async fn content(connection: &Connection, field: &Reference) -> Result<(Zeroizing<String>, i32)> {
    let p = proxy(connection, field, TEXT).await?;
    let count: i32 = p
        .get_property("CharacterCount")
        .await
        .map_err(|_| Delivery::NoField)?;
    let caret: i32 = p
        .get_property("CaretOffset")
        .await
        .map_err(|_| Delivery::NoField)?;
    let selections: i32 = p
        .call("GetNSelections", &())
        .await
        .map_err(|_| Delivery::NoField)?;
    if count < 0 || count as usize > MAX_TEXT || caret < -1 || caret > count || selections != 0 {
        return Err(Delivery::UnsafeField);
    }
    let text: String = p
        .call("GetText", &(0i32, count))
        .await
        .map_err(|_| Delivery::NoField)?;
    let text = Zeroizing::new(text);
    if text.len() > MAX_TEXT || text.chars().count() != count as usize {
        return Err(Delivery::UnsafeField);
    }
    Ok((text, caret))
}
async fn is_own(connection: &Connection, target: &Reference) -> Result<bool> {
    let bus = Proxy::new(
        connection,
        "org.freedesktop.DBus",
        "/org/freedesktop/DBus",
        "org.freedesktop.DBus",
    )
    .await
    .map_err(|_| Delivery::NoField)?;
    let pid: u32 = bus
        .call("GetConnectionUnixProcessID", &(&target.0,))
        .await
        .map_err(|_| Delivery::NoField)?;
    Ok(pid == std::process::id())
}
async fn children(connection: &Connection, target: &Reference) -> Result<Vec<Reference>> {
    proxy(connection, target, ACCESSIBLE)
        .await?
        .call("GetChildren", &())
        .await
        .map_err(|_| Delivery::NoField)
}
/// The single active window among all accessible applications.
async fn find_active_window(connection: &Connection) -> Result<Reference> {
    let root = (
        "org.a11y.atspi.Registry".to_owned(),
        OwnedObjectPath::try_from("/org/a11y/atspi/accessible/root").expect("static path"),
    );
    let applications = children(connection, &root).await?;
    // One unresponsive application must not hide the others.
    let searches = applications.iter().map(|application| async move {
        tokio::time::timeout(Duration::from_millis(400), async {
            for window in children(connection, application).await.ok()? {
                if states(connection, &window).await.is_ok_and(|s| has(&s, 1)) {
                    return Some(window);
                }
            }
            None
        })
        .await
        .ok()
        .flatten()
    });
    let mut active = futures_util::future::join_all(searches)
        .await
        .into_iter()
        .flatten();
    match (active.next(), active.next()) {
        (Some(window), None) => Ok(window),
        _ => Err(Delivery::NoField),
    }
}
async fn capture_field(connection: &Connection, field: Reference) -> Result<Snapshot> {
    if is_own(connection, &field).await? {
        return Err(Delivery::OwnWindow);
    }
    safe_field(connection, &field).await?;
    let window = active_window(connection, &field).await?;
    let (text, caret) = content(connection, &field).await?;
    Ok(Snapshot {
        field,
        window,
        text,
        caret,
    })
}
async fn capture(connection: &Connection, focused: Option<Reference>) -> Result<Target> {
    let missing = match focused {
        Some(field) => match capture_field(connection, field).await {
            Ok(snapshot) => return Ok(Target::Field(snapshot)),
            // The last focus event may belong to an application left behind for one
            // that reports nothing. Any verdict about a live field is final.
            Err(reason @ (Delivery::Changed | Delivery::NoField | Delivery::OwnWindow)) => reason,
            Err(reason) => return Err(reason),
        },
        None => Delivery::NoField,
    };
    let window = find_active_window(connection)
        .await
        .map_err(|_| match missing {
            // Notype is not the active window, or it would have been found.
            Delivery::OwnWindow => Delivery::NoField,
            reason => reason,
        })?;
    if is_own(connection, &window).await? {
        return Err(Delivery::OwnWindow);
    }
    Ok(Target::Window(window))
}
/// Confirms the destination is what it was when recording started. Returns whether
/// the field can be written directly.
async fn unchanged(connection: &Connection, snapshot: &Snapshot) -> Result<bool> {
    let direct = safe_field(connection, &snapshot.field).await?;
    if active_window(connection, &snapshot.field).await? != snapshot.window {
        return Err(Delivery::Changed);
    }
    let (current, caret) = content(connection, &snapshot.field).await?;
    // -1 means the application had not placed its caret yet.
    if current != snapshot.text || (snapshot.caret >= 0 && caret != snapshot.caret) {
        return Err(Delivery::Changed);
    }
    Ok(direct && caret >= 0 && caret == snapshot.caret)
}
async fn insert(connection: &Connection, snapshot: &Snapshot, job: &Job) -> Delivery {
    let text = job.text.as_str();
    // Direct object targeting avoids synthetic keystrokes and global clipboard
    // replacement. There is no atomic cross-process compare-and-insert API.
    let write = async {
        let p = proxy(connection, &snapshot.field, EDITABLE_TEXT).await?;
        if job.stopped() {
            return Err(Delivery::Cancelled);
        }
        let accepted: bool = p
            .call("InsertText", &(snapshot.caret, text, text.len() as i32))
            .await
            .map_err(|_| Delivery::Unconfirmed)?;
        if !accepted {
            return Err(Delivery::Unconfirmed);
        }
        let byte = snapshot
            .text
            .char_indices()
            .nth(snapshot.caret as usize)
            .map_or(snapshot.text.len(), |(i, _)| i);
        let mut expected = Zeroizing::new(snapshot.text.to_string());
        expected.insert_str(byte, text);
        // Firefox applies the edit asynchronously, after replying. Wait for it.
        let mut confirmed = false;
        for _ in 0..30 {
            if let Ok((actual, _)) = content(connection, &snapshot.field).await {
                if actual == expected {
                    confirmed = true;
                    break;
                }
            }
            tokio::time::sleep(Duration::from_millis(40)).await;
        }
        if !confirmed {
            return Err(Delivery::Unconfirmed);
        }
        let p = proxy(connection, &snapshot.field, TEXT).await?;
        if safe_field(connection, &snapshot.field).await.is_ok() {
            let _: zbus::Result<bool> = p
                .call(
                    "SetCaretOffset",
                    &(snapshot.caret + text.chars().count() as i32,),
                )
                .await;
        }
        Ok(())
    };
    match tokio::time::timeout(Duration::from_secs(2), write).await {
        Ok(Ok(())) => Delivery::Inserted,
        Ok(Err(Delivery::Cancelled)) => Delivery::Cancelled,
        _ => Delivery::Unconfirmed,
    }
}
/// Whether `after` gained `inserted`. Browsers may normalise whitespace.
fn gained(before: &str, after: &str, inserted: &str) -> bool {
    let squash =
        |s: &str| Zeroizing::new(s.chars().filter(|c| !c.is_whitespace()).collect::<String>());
    let (before, after, inserted) = (squash(before), squash(after), squash(inserted));
    after.len() == before.len() + inserted.len() && after.contains(inserted.as_str())
}
async fn same_target(connection: &Connection, target: &Target) -> Result<()> {
    match target {
        Target::Field(snapshot) => unchanged(connection, snapshot).await.map(|_| ()),
        Target::Window(window) => {
            if has(&states(connection, window).await?, 1) {
                Ok(())
            } else {
                Err(Delivery::Changed)
            }
        }
    }
}
async fn checked(connection: &Connection, target: &Target) -> Result<()> {
    tokio::time::timeout(Duration::from_secs(1), same_target(connection, target))
        .await
        .unwrap_or(Err(Delivery::NoField))
}
/// Copies through the portal and, if `target` is still valid, pastes.
async fn paste_into(
    connection: &Connection,
    target: std::result::Result<&Target, Delivery>,
    job: &Job,
    access: &PasteAccess,
) -> (Report, TokenUpdate) {
    // A valid token needs no interaction, so waiting longer means a dialog opened.
    let mut session = match paste::open(Some(&access.token), Duration::from_secs(3)).await {
        Ok(session) => session,
        Err(paste::Failure::Unavailable) => {
            let delivery = target.err().unwrap_or(Delivery::Unsupported);
            return (delivery.into(), TokenUpdate::Keep);
        }
        Err(_) => return (Delivery::PasteDenied.into(), TokenUpdate::Forget),
    };
    // Tokens are single-use by contract, even though GNOME returns the same one.
    let update = session
        .token
        .take()
        .map_or(TokenUpdate::Forget, TokenUpdate::Replace);
    let copied = !job.stopped() && session.copy(&job.text).await.is_ok();
    let delivery = async {
        let target = target?;
        // Last check before the keystroke, which goes to whatever has focus.
        checked(connection, target).await?;
        if job.stopped() {
            return Err(Delivery::Cancelled);
        }
        if !copied {
            return Err(Delivery::Unsupported);
        }
        let reads = session.served();
        session
            .press_paste()
            .await
            .map_err(|_| Delivery::PasteSent)?;
        for _ in 0..30 {
            tokio::time::sleep(Duration::from_millis(40)).await;
            match target {
                Target::Field(snapshot) => {
                    if let Ok((now, _)) = content(connection, &snapshot.field).await {
                        if gained(&snapshot.text, &now, &job.text) {
                            return Ok(Delivery::Pasted);
                        }
                    }
                }
                Target::Window(_) if session.served() > reads => break,
                Target::Window(_) => {}
            }
        }
        Ok(Delivery::PasteSent)
    }
    .await
    .unwrap_or_else(|reason| reason);
    session.close().await;
    (Report { delivery, copied }, update)
}
async fn deliver(connection: &Connection, job: &Job) -> (Report, TokenUpdate) {
    if job.stopped() {
        return (Delivery::Cancelled.into(), TokenUpdate::Keep);
    }
    if job.text.is_empty() || job.text.len() > MAX_TEXT || job.text.contains('\0') {
        return (Delivery::UnsafeField.into(), TokenUpdate::Keep);
    }
    let blocked = match &job.target {
        Ok(target @ Target::Field(snapshot)) => {
            let check =
                tokio::time::timeout(Duration::from_secs(1), unchanged(connection, snapshot));
            match check.await.unwrap_or(Err(Delivery::NoField)) {
                Ok(true) => {
                    return (
                        insert(connection, snapshot, job).await.into(),
                        TokenUpdate::Keep,
                    )
                }
                Ok(false) => match &job.paste {
                    Some(access) => return paste_into(connection, Ok(target), job, access).await,
                    None => Delivery::Unsupported,
                },
                Err(reason) => reason,
            }
        }
        Ok(target @ Target::Window(_)) => match &job.paste {
            Some(access) if access.unverified => {
                return paste_into(connection, Ok(target), job, access).await
            }
            _ => Delivery::NoField,
        },
        Err(reason) => *reason,
    };
    // Nothing may be typed, but the result can still be placed on the clipboard.
    match &job.paste {
        Some(access) => paste_into(connection, Err(blocked), job, access).await,
        None => (blocked.into(), TokenUpdate::Keep),
    }
}
async fn run(
    mut commands: async_mpsc::UnboundedReceiver<Command>,
    focused: Arc<Mutex<Option<Reference>>>,
    ready: Arc<AtomicBool>,
    enabled: Arc<AtomicBool>,
) -> Result<()> {
    let connect = async {
        let session = Connection::session()
            .await
            .map_err(|_| Delivery::Disconnected)?;
        let bus = Proxy::new(&session, "org.a11y.Bus", "/org/a11y/bus", "org.a11y.Bus")
            .await
            .map_err(|_| Delivery::Disconnected)?;
        let address: String = bus
            .call("GetAddress", &())
            .await
            .map_err(|_| Delivery::Disconnected)?;
        let status = Proxy::new(&session, "org.a11y.Bus", "/org/a11y/bus", "org.a11y.Status").await;
        if let Ok(status) = status {
            if let Ok(on) = status.get_property::<bool>("IsEnabled").await {
                enabled.store(on, Ordering::Release);
            }
        }
        zbus::connection::Builder::address(address.as_str())
            .build()
            .await
            .map_err(|_| Delivery::Disconnected)
    };
    let connection = tokio::time::timeout(Duration::from_secs(3), connect)
        .await
        .map_err(|_| Delivery::Disconnected)??;
    let setup = async {
        let rule = MatchRule::builder()
            .msg_type(zbus::message::Type::Signal)
            .interface("org.a11y.atspi.Event.Object")
            .member("StateChanged")
            .add_arg("focused")
            .build()
            .map_err(|_| Delivery::Disconnected)?;
        let events = MessageStream::for_match_rule(
            rule,
            &connection,
            Some(std::num::NonZeroUsize::new(64).unwrap()),
        )
        .await
        .map_err(|_| Delivery::Disconnected)?;
        let registry = Proxy::new(
            &connection,
            "org.a11y.atspi.Registry",
            "/org/a11y/atspi/registry",
            "org.a11y.atspi.Registry",
        )
        .await
        .map_err(|_| Delivery::Disconnected)?;
        let _: () = registry
            .call(
                "RegisterEvent",
                &("object:state-changed:focused", Vec::<String>::new(), ""),
            )
            .await
            .map_err(|_| Delivery::Disconnected)?;
        Ok::<_, Delivery>((events, registry))
    };
    let (mut events, registry) = tokio::time::timeout(Duration::from_secs(2), setup)
        .await
        .map_err(|_| Delivery::Disconnected)??;
    ready.store(true, Ordering::Release);
    loop {
        tokio::select! {
            event = events.next() => {
                let Some(Ok(event)) = event else { break; };
                let header = event.header();
                let (Some(sender), Some(path)) = (header.sender(), header.path()) else { continue; };
                let Ok((_, enabled, _, _, _)) = event.body().deserialize::<(String, i32, i32, OwnedVariant, HashMap<String, OwnedVariant>)>() else { continue; };
                let reference = (sender.to_string(), OwnedObjectPath::from(path.to_owned()));
                if let Ok(mut target) = focused.lock() {
                    if enabled == 1 { *target = Some(reference); }
                    else if target.as_ref() == Some(&reference) { *target = None; }
                }
            }
            command = commands.recv() => match command {
                Some(Command::Capture(reference, send)) => {
                    let target = tokio::time::timeout(Duration::from_millis(1500), capture(&connection, reference)).await.unwrap_or(Err(Delivery::NoField));
                    diag!("insertion", "captured {}", match &target {
                        Ok(Target::Field(_)) => "field".to_owned(),
                        Ok(Target::Window(_)) => "window only".to_owned(),
                        Err(reason) => format!("nothing: {reason:?}"),
                    });
                    let _ = send.send(target);
                }
                Some(Command::Deliver(job)) => {
                    let outcome = deliver(&connection, &job).await;
                    diag!("insertion", "delivery {:?}", outcome.0);
                    let _ = job.done.send(outcome);
                }
                Some(Command::Stop) | None => break,
            }
        }
    }
    ready.store(false, Ordering::Release);
    let _ = tokio::time::timeout(Duration::from_millis(500), async {
        let _: zbus::Result<()> = registry
            .call("DeregisterEvent", &("object:state-changed:focused", ""))
            .await;
    })
    .await;
    let _ = connection.close().await;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn paste_confirmation_requires_exactly_the_inserted_text() {
        assert!(gained("old", "synthetic old", "synthetic "));
        assert!(gained("ab", "a synthetic\u{a0}text b", " synthetic text "));
        assert!(!gained("old", "old", "synthetic"));
        assert!(!gained("synthetic", "synthetic", "synthetic"));
        assert!(!gained("old", "synthetic", "synthetic"), "replaced text");
    }
    #[test]
    fn reports_never_claim_success_for_failures() {
        for delivery in [
            Delivery::Disconnected,
            Delivery::NoField,
            Delivery::Unsupported,
            Delivery::PasteDenied,
            Delivery::OwnWindow,
            Delivery::Terminal,
            Delivery::UnsafeField,
            Delivery::Changed,
        ] {
            assert!(!delivery.may_have_written());
            let manual = Report::from(delivery).message();
            assert!(manual.starts_with("Result retained.") && manual.contains("Use Copy"));
            let copied = Report {
                delivery,
                copied: true,
            };
            assert!(copied.message().contains("Ctrl+V"));
        }
        for delivery in [Delivery::PasteSent, Delivery::Unconfirmed] {
            let message = Report::from(delivery).message();
            assert!(message.contains("Check the destination"));
        }
    }
}
