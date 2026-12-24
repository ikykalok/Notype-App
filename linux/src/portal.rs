//! GlobalShortcuts with a dedicated D-Bus connection per registration. Dropping an
//! attempt cannot leave another attempt's session or listeners alive.
use crate::{
    config::{DEFAULT_HOLD, DEFAULT_TOGGLE},
    diag,
    shortcuts::{Autorepeat, Event, KeyTracker, Shortcut},
};
use futures_util::StreamExt;
use std::{collections::HashMap, time::Duration};
use tokio::sync::oneshot;
use zbus::{
    wire::{OwnedObjectPath, OwnedVariant, Variant},
    Connection, Proxy,
};

static SESSION_GATE: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());

pub(crate) const DEST: &str = "org.freedesktop.portal.Desktop";
pub(crate) const PATH: &str = "/org/freedesktop/portal/desktop";
const INTERFACE: &str = "org.freedesktop.portal.GlobalShortcuts";
pub const APP_ID: &str = "so.notype.linux";
pub(crate) type Dict = HashMap<String, OwnedVariant>;
type Entry = (String, Dict);

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Bindings {
    pub hold: String,
    pub toggle: String,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Failure {
    Unavailable,
    Identity,
    Session,
    Binding,
    Denied,
    Timeout,
    InvalidBindings,
    InvalidEvent,
    Disconnected,
}
impl Failure {
    pub fn message(self) -> &'static str {
        match self {
            Self::Unavailable => "This desktop does not expose GlobalShortcuts. Use Record, or check your desktop portal installation.",
            Self::Identity => "The desktop could not identify Notype. Install its desktop entry and enable shortcuts again.",
            Self::Session => "The desktop rejected the shortcut session. Check that Notype is installed with its desktop entry, then enable again.",
            Self::Binding => "The desktop could not bind the shortcuts. Check Notype's desktop entry and choose unused combinations, then enable again.",
            Self::Denied => "Shortcut approval was cancelled or denied. You can enable shortcuts again when ready.",
            Self::Timeout => "The desktop did not finish shortcut registration in time. Try enabling shortcuts again.",
            Self::InvalidBindings => "The desktop did not provide two distinct shortcuts. Enable again and choose different bindings.",
            Self::InvalidEvent => "The desktop returned an invalid shortcut event. Recording was cancelled; enable shortcuts again to reconnect.",
            Self::Disconnected => "The desktop shortcut session ended. Recording was cancelled; enable shortcuts again to reconnect.",
        }
    }
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Notice {
    Progress(Stage),
    Ready(Bindings),
    Unavailable(Failure),
    Event(Event),
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Stage {
    Identity,
    Session,
    Approval,
}
impl Stage {
    pub fn message(self) -> &'static str {
        match self {
            Self::Identity => "Identifying Notype with the desktop portal…",
            Self::Session => "Creating the desktop shortcut session…",
            Self::Approval => {
                "Waiting for desktop approval. Assign both shortcuts and finish the desktop dialog."
            }
        }
    }
}

#[derive(Clone, Copy)]
pub struct Timeouts {
    pub connect: Duration,
    pub approval: Duration,
    pub close: Duration,
}
impl Default for Timeouts {
    fn default() -> Self {
        Self {
            connect: Duration::from_secs(10),
            approval: Duration::from_secs(120),
            close: Duration::from_secs(2),
        }
    }
}
pub(crate) fn value(s: &str) -> OwnedVariant {
    Variant::from(s).try_to_owned().expect("string is owned")
}
/// Portal shortcut IDs. GNOME stores the approved keys per ID and silently ignores a
/// new preferred trigger for an ID it knows, so a changed preference needs a new ID to
/// be offered for approval. Defaults keep the plain IDs and their existing approval.
struct Ids {
    hold: String,
    toggle: String,
}
impl Ids {
    fn new(hold: &str, toggle: &str) -> Self {
        let id = |name: &str, trigger: &str, default: &str| {
            if trigger == default {
                name.to_owned()
            } else {
                format!("{name}-{trigger}")
            }
        };
        Self {
            hold: id("hold", hold, DEFAULT_HOLD),
            toggle: id("toggle", toggle, DEFAULT_TOGGLE),
        }
    }
    fn shortcut(&self, id: &str) -> Option<Shortcut> {
        if id == self.hold {
            Some(Shortcut::Hold)
        } else if id == self.toggle {
            Some(Shortcut::Toggle)
        } else {
            None
        }
    }
}
fn bindings(ids: &Ids, shortcuts: Vec<Entry>) -> Result<Bindings, Failure> {
    let mut hold = None;
    let mut toggle = None;
    for (id, info) in shortcuts {
        let description = info
            .get("trigger_description")
            .and_then(|v| <&str>::try_from(v).ok())
            .filter(|s| !s.trim().is_empty() && s.len() <= 256 && !s.chars().any(char::is_control))
            .ok_or(Failure::InvalidBindings)?
            .to_owned();
        match ids.shortcut(&id) {
            Some(Shortcut::Hold) if hold.is_none() => hold = Some(description),
            Some(Shortcut::Toggle) if toggle.is_none() => toggle = Some(description),
            _ => return Err(Failure::InvalidBindings),
        }
    }
    let result = Bindings {
        hold: hold.ok_or(Failure::InvalidBindings)?,
        toggle: toggle.ok_or(Failure::InvalidBindings)?,
    };
    if result.hold == result.toggle {
        return Err(Failure::InvalidBindings);
    }
    Ok(result)
}
pub(crate) async fn proxy<'a>(
    connection: &'a Connection,
    path: &'a str,
    interface: &'a str,
) -> zbus::Result<Proxy<'a>> {
    Proxy::new(connection, DEST, path, interface).await
}
pub(crate) async fn close_path(
    connection: &Connection,
    path: &str,
    interface: &str,
    timeout: Duration,
) {
    let _ = tokio::time::timeout(timeout, async {
        if let Ok(p) = proxy(connection, path, interface).await {
            let _: zbus::Result<()> = p.call("Close", &()).await;
        }
    })
    .await;
}
pub(crate) async fn response(
    stream: &mut zbus::proxy::SignalStream<'_>,
    rejected: Failure,
) -> Result<Dict, Failure> {
    let message = stream.next().await.ok_or(Failure::Disconnected)?;
    let (code, results): (u32, Dict) = message
        .body()
        .deserialize()
        .map_err(|_| Failure::InvalidBindings)?;
    if code == 1 {
        return Err(Failure::Denied);
    }
    if code != 0 {
        return Err(rejected);
    }
    Ok(results)
}

pub(crate) async fn register_host(connection: &Connection) -> Result<(), Failure> {
    // Flatpak gets its identity from the sandbox. Native builds must associate
    // this dedicated connection before any portal request (not GTK's connection).
    if std::path::Path::new("/.flatpak-info").exists() {
        return Ok(());
    }
    match connection
        .call_method(
            Some(DEST),
            PATH,
            Some("org.freedesktop.host.portal.Registry"),
            "Register",
            &(APP_ID, Dict::new()),
        )
        .await
    {
        Ok(_) => Ok(()),
        // Older portals have no registry and derive host identity themselves.
        Err(zbus::Error::FDO(error))
            if matches!(
                *error,
                zbus::fdo::Error::UnknownInterface(_) | zbus::fdo::Error::UnknownMethod(_)
            ) =>
        {
            Ok(())
        }
        Err(_) => Err(Failure::Identity),
    }
}

enum Received {
    Events(Vec<Event>),
    Bindings(Bindings),
}
fn portal_signal(
    signal: &zbus::Message,
    session: &str,
    ids: &Ids,
    keys: &mut KeyTracker,
    now: u64,
) -> Result<Received, Failure> {
    let header = signal.header();
    let member = header.member().map(|m| m.as_str()).unwrap_or_default();
    let ignored = Ok(Received::Events(vec![]));
    match member {
        "ShortcutsChanged" => {
            let (path, shortcuts): (OwnedObjectPath, Vec<Entry>) = signal
                .body()
                .deserialize()
                .map_err(|_| Failure::InvalidBindings)?;
            if path.as_str() != session {
                return ignored;
            }
            let bindings = bindings(ids, shortcuts)?;
            diag!(
                "portal",
                "bindings changed hold={:?} toggle={:?}",
                bindings.hold,
                bindings.toggle
            );
            Ok(Received::Bindings(bindings))
        }
        "Activated" | "Deactivated" => {
            let (path, id, stamp, _): (OwnedObjectPath, String, u64, Dict) = signal
                .body()
                .deserialize()
                .map_err(|_| Failure::InvalidEvent)?;
            if path.as_str() != session {
                return ignored;
            }
            let Some(shortcut) = ids.shortcut(&id) else {
                return ignored;
            };
            let events = if member == "Activated" {
                keys.activated(shortcut, stamp, now)
            } else {
                keys.deactivated(shortcut)
            };
            diag!(
                "portal",
                "{member} id={id} stamp={stamp} session={session} -> {events:?}"
            );
            Ok(Received::Events(events))
        }
        _ => ignored,
    }
}

/// The connection is always closed, including cancellation during CreateSession.
/// Public to permit protocol tests against a private, synthetic portal service.
pub async fn run(
    hold: &str,
    toggle: &str,
    autorepeat: Autorepeat,
    mut cancel: oneshot::Receiver<()>,
    notify: impl Fn(Notice),
    timeouts: Timeouts,
) {
    let _registration = tokio::select! {
        biased;
        _ = &mut cancel => return,
        guard = tokio::time::timeout(timeouts.connect, SESSION_GATE.lock()) => match guard {
            Ok(guard) => guard,
            Err(_) => { notify(Notice::Unavailable(Failure::Timeout)); return; }
        }
    };
    let connection = tokio::select! {
        biased;
        _ = &mut cancel => return,
        result = tokio::time::timeout(timeouts.connect, Connection::session()) => match result {
            Ok(Ok(c)) => c,
            _ => { notify(Notice::Unavailable(Failure::Unavailable)); return; }
        }
    };
    let sender = connection
        .unique_name()
        .expect("session bus assigns a name")
        .as_str()
        .trim_start_matches(':')
        .replace('.', "_");
    let session_path = format!("/org/freedesktop/portal/desktop/session/{sender}/notype");
    let create_path = format!("/org/freedesktop/portal/desktop/request/{sender}/create");
    let bind_path = format!("/org/freedesktop/portal/desktop/request/{sender}/bind");
    let ids = Ids::new(hold, toggle);
    let work = async {
        notify(Notice::Progress(Stage::Identity));
        register_host(&connection).await?;
        let p = proxy(&connection, PATH, INTERFACE)
            .await
            .map_err(|_| Failure::Unavailable)?;
        let version: u32 = p
            .get_property("version")
            .await
            .map_err(|_| Failure::Unavailable)?;
        if version < 1 {
            return Err(Failure::Unavailable);
        }
        // Watch the service owner before registration, so an old session can never
        // be accepted as a new one after a portal restart.
        let bus = Proxy::new(
            &connection,
            "org.freedesktop.DBus",
            "/org/freedesktop/DBus",
            "org.freedesktop.DBus",
        )
        .await
        .map_err(|_| Failure::Unavailable)?;
        let owner = bus
            .receive_signal_with_args("NameOwnerChanged", &[(0, DEST)])
            .await
            .map_err(|_| Failure::Unavailable)?;
        let create = proxy(&connection, &create_path, "org.freedesktop.portal.Request")
            .await
            .map_err(|_| Failure::Unavailable)?;
        let mut created = create
            .receive_signal("Response")
            .await
            .map_err(|_| Failure::Unavailable)?;
        let options = Dict::from([
            ("handle_token".into(), value("create")),
            ("session_handle_token".into(), value("notype")),
        ]);
        notify(Notice::Progress(Stage::Session));
        let handle: OwnedObjectPath = p
            .call("CreateSession", &(options,))
            .await
            .map_err(|_| Failure::Session)?;
        if handle.as_str() != create_path {
            return Err(Failure::Unavailable);
        }
        let created = response(&mut created, Failure::Session).await?;
        if created
            .get("session_handle")
            .and_then(|v| <&str>::try_from(v).ok())
            != Some(session_path.as_str())
        {
            return Err(Failure::Unavailable);
        }
        diag!(
            "portal",
            "session created path={session_path} version={version} {autorepeat:?}"
        );
        let session = proxy(&connection, &session_path, "org.freedesktop.portal.Session")
            .await
            .map_err(|_| Failure::Unavailable)?;
        let closed = session
            .receive_signal("Closed")
            .await
            .map_err(|_| Failure::Unavailable)?;
        // One stream for every portal signal. Separate streams would let a queued
        // press overtake the release that precedes it. Subscribed before binding.
        let signals = p
            .receive_all_signals()
            .await
            .map_err(|_| Failure::Unavailable)?;
        let bind = proxy(&connection, &bind_path, "org.freedesktop.portal.Request")
            .await
            .map_err(|_| Failure::Unavailable)?;
        let mut bound = bind
            .receive_signal("Response")
            .await
            .map_err(|_| Failure::Unavailable)?;
        let shortcuts = vec![
            (
                ids.hold.as_str(),
                Dict::from([
                    ("description".into(), value("Hold to dictate")),
                    ("preferred_trigger".into(), value(hold)),
                ]),
            ),
            (
                ids.toggle.as_str(),
                Dict::from([
                    ("description".into(), value("Toggle dictation")),
                    ("preferred_trigger".into(), value(toggle)),
                ]),
            ),
        ];
        let session_object =
            OwnedObjectPath::try_from(session_path.as_str()).map_err(|_| Failure::Unavailable)?;
        notify(Notice::Progress(Stage::Approval));
        let handle: OwnedObjectPath = p
            .call(
                "BindShortcuts",
                &(
                    &session_object,
                    shortcuts,
                    "",
                    Dict::from([("handle_token".into(), value("bind"))]),
                ),
            )
            .await
            .map_err(|_| Failure::Binding)?;
        if handle.as_str() != bind_path {
            return Err(Failure::Unavailable);
        }
        let mut results = response(&mut bound, Failure::Binding).await?;
        let approved: Vec<Entry> = results
            .remove("shortcuts")
            .ok_or(Failure::InvalidBindings)?
            .try_into()
            .map_err(|_| Failure::InvalidBindings)?;
        let approved = bindings(&ids, approved)?;
        diag!(
            "portal",
            "bound hold={:?} toggle={:?}",
            approved.hold,
            approved.toggle
        );
        notify(Notice::Ready(approved));
        Ok::<_, Failure>((p, session, closed, signals, owner))
    };
    // A deadline covers both CreateSession and BindShortcuts, including all bus
    // calls. Cancellation drops their futures before the best-effort Close calls.
    let registered = tokio::select! {
        biased;
        _ = &mut cancel => None,
        result = tokio::time::timeout(timeouts.approval, work) => Some(result.unwrap_or(Err(Failure::Timeout))),
    };
    let mut failure = None;
    if let Some(result) = registered {
        match result {
            Err(error) => failure = Some(error),
            Ok((_p, _session, mut closed, mut signals, mut owner)) => {
                let origin = tokio::time::Instant::now();
                let mut keys = KeyTracker::new(autorepeat);
                let end = loop {
                    let wake = keys.deadline();
                    let timer = tokio::time::sleep_until(
                        origin + Duration::from_millis(wake.unwrap_or_default()),
                    );
                    // Biased: queued signals are always handled before a deadline.
                    let events = tokio::select! {
                        biased;
                        _ = &mut cancel => break None,
                        _ = connection.closed() => break Some(Failure::Disconnected),
                        _ = closed.next() => break Some(Failure::Disconnected),
                        _ = owner.next() => break Some(Failure::Disconnected),
                        signal = signals.next() => {
                            let Some(signal) = signal else { break Some(Failure::Disconnected); };
                            let now = origin.elapsed().as_millis() as u64;
                            match portal_signal(&signal, &session_path, &ids, &mut keys, now) {
                                Ok(Received::Events(events)) => events,
                                Ok(Received::Bindings(b)) => { notify(Notice::Ready(b)); continue; }
                                Err(error) => break Some(error),
                            }
                        }
                        _ = timer, if wake.is_some() => {
                            let events = keys.expire(origin.elapsed().as_millis() as u64);
                            if !events.is_empty() {
                                diag!("portal", "release inferred, repeats stopped: {events:?}");
                            }
                            events
                        }
                    };
                    for event in events {
                        notify(Notice::Event(event));
                    }
                };
                failure = end;
            }
        }
    }
    close_path(
        &connection,
        &bind_path,
        "org.freedesktop.portal.Request",
        timeouts.close,
    )
    .await;
    close_path(
        &connection,
        &create_path,
        "org.freedesktop.portal.Request",
        timeouts.close,
    )
    .await;
    close_path(
        &connection,
        &session_path,
        "org.freedesktop.portal.Session",
        timeouts.close,
    )
    .await;
    let _ = tokio::time::timeout(timeouts.close, connection.close()).await;
    if let Some(error) = failure {
        diag!("portal", "session ended: {error:?}");
        notify(Notice::Unavailable(error));
    }
}
pub fn start(
    hold: String,
    toggle: String,
    autorepeat: Autorepeat,
    notify: impl Fn(Notice) + Send + 'static,
) -> oneshot::Sender<()> {
    let (stop, cancel) = oneshot::channel();
    std::thread::spawn(move || {
        match tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
        {
            Ok(runtime) => runtime.block_on(run(
                &hold,
                &toggle,
                autorepeat,
                cancel,
                notify,
                Timeouts::default(),
            )),
            Err(_) => notify(Notice::Unavailable(Failure::Unavailable)),
        }
    });
    stop
}

#[cfg(test)]
mod tests {
    use super::*;
    fn entry(id: &str, keys: &str) -> Entry {
        let info = Dict::from([("trigger_description".into(), value(keys))]);
        (id.to_owned(), info)
    }
    #[test]
    fn changed_preferences_get_new_ids_and_defaults_keep_theirs() {
        let ids = Ids::new(DEFAULT_HOLD, DEFAULT_TOGGLE);
        assert_eq!((ids.hold.as_str(), ids.toggle.as_str()), ("hold", "toggle"));
        let ids = Ids::new("F9", DEFAULT_TOGGLE);
        assert_eq!(ids.shortcut("hold-F9"), Some(Shortcut::Hold));
        assert_eq!(ids.shortcut("hold"), None);
        let bound = bindings(
            &ids,
            vec![entry("hold-F9", "Press F9"), entry("toggle", "T")],
        );
        assert_eq!(bound.unwrap().hold, "Press F9");
    }
}
