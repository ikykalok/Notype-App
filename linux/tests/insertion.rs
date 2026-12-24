#![cfg(feature = "desktop")]
//! Synthetic AT-SPI server in a separate process on a private, non-activating bus.
use notype_linux::insertion::{Delivery, Integration, PasteAccess, Report, TokenUpdate};
use std::{
    collections::HashMap,
    process::{Command, Stdio},
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc, Mutex,
    },
    time::Duration,
};
use zbus::{
    wire::{OwnedObjectPath, OwnedVariant},
    Connection, Proxy,
};
type Ref = (String, OwnedObjectPath);
const FIELD: &str = "/synthetic/field";
const WINDOW: &str = "/synthetic/window";
const SERVICE: &str = "so.notype.SyntheticField";
fn path(p: &str) -> OwnedObjectPath {
    p.try_into().unwrap()
}
struct Data {
    text: String,
    caret: i32,
    mode: u32,
    writes: u32,
    reads: u32,
    registered: bool,
    /// Keysyms and states received by the synthetic portal.
    keys: Vec<(i32, u32)>,
    sessions: i32,
    clipboard: String,
}
impl Default for Data {
    fn default() -> Self {
        Self {
            text: "αβ suffix".into(),
            caret: 2,
            mode: 0,
            writes: 0,
            reads: 0,
            registered: false,
            keys: vec![],
            sessions: 0,
            clipboard: String::new(),
        }
    }
}
type Shared = Arc<Mutex<Data>>;
struct Bus;
#[zbus::interface(name = "org.a11y.Bus")]
impl Bus {
    fn get_address(&self) -> String {
        std::env::var("DBUS_SESSION_BUS_ADDRESS").unwrap()
    }
}
struct Registry(Shared);
#[zbus::interface(name = "org.a11y.atspi.Registry")]
impl Registry {
    fn register_event(&self, event: &str, properties: Vec<String>, app: &str) {
        assert_eq!(event, "object:state-changed:focused");
        assert!(properties.is_empty());
        assert!(app.is_empty());
        self.0.lock().unwrap().registered = true;
    }
    fn deregister_event(&self, event: &str, app: &str) {
        assert_eq!(event, "object:state-changed:focused");
        assert!(app.is_empty());
        self.0.lock().unwrap().registered = false;
    }
}
struct Accessible(Shared, bool);
#[zbus::interface(name = "org.a11y.atspi.Accessible")]
impl Accessible {
    fn get_role(&self) -> u32 {
        if self.1 {
            23
        } else if self.0.lock().unwrap().mode == 1 {
            40
        } else if self.0.lock().unwrap().mode == 14 {
            60
        } else {
            79
        }
    }
    fn get_state(&self) -> Vec<u32> {
        let mode = self.0.lock().unwrap().mode;
        let bits: &[u32] = if self.1 {
            if mode == 7 {
                &[]
            } else {
                &[1]
            }
        } else if mode == 2 {
            &[8, 12, 24, 25, 30]
        } else if mode == 11 {
            &[7, 12, 24, 25, 30]
        } else if mode == 6 {
            &[7, 8, 24, 25, 30]
        } else {
            &[7, 8, 12, 24, 25, 30]
        };
        vec![bits.iter().fold(0, |state, b| state | (1 << b)), 0]
    }
    fn get_interfaces(&self) -> Vec<String> {
        let mut interfaces = vec!["org.a11y.atspi.Text".to_owned()];
        // Chromium exposes editable fields without the EditableText interface.
        if ![13, 16, 17].contains(&self.0.lock().unwrap().mode) {
            interfaces.push("org.a11y.atspi.EditableText".into());
        }
        interfaces
    }
    #[zbus(property)]
    fn parent(&self) -> Ref {
        (
            SERVICE.into(),
            path(if self.1 {
                "/org/a11y/atspi/null"
            } else {
                WINDOW
            }),
        )
    }
}
struct Text(Shared);
#[zbus::interface(name = "org.a11y.atspi.Text")]
impl Text {
    #[zbus(property)]
    fn character_count(&self) -> i32 {
        self.0.lock().unwrap().text.chars().count() as i32
    }
    #[zbus(property)]
    fn caret_offset(&self) -> i32 {
        self.0.lock().unwrap().caret
    }
    fn get_n_selections(&self) -> i32 {
        i32::from(self.0.lock().unwrap().mode == 3)
    }
    fn get_text(&self, start: i32, end: i32) -> String {
        let mut d = self.0.lock().unwrap();
        d.reads += 1;
        assert!(start >= 0 && end >= start);
        d.text
            .chars()
            .skip(start as usize)
            .take((end - start) as usize)
            .collect()
    }
    fn set_caret_offset(&self, caret: i32) -> bool {
        self.0.lock().unwrap().caret = caret;
        true
    }
}
fn type_text(data: &Shared, position: i32, text: &str) {
    let mut d = data.lock().unwrap();
    let byte = d
        .text
        .char_indices()
        .nth(position as usize)
        .map_or(d.text.len(), |(i, _)| i);
    d.text.insert_str(byte, text);
}
/// Synthetic RemoteDesktop portal. Ctrl+V inserts the offered clipboard text.
struct Remote(Shared);
fn portal_paths(header: &zbus::message::Header<'_>, step: &str) -> (OwnedObjectPath, String) {
    let sender = header.sender().unwrap().as_str()[1..].replace('.', "_");
    let base = "/org/freedesktop/portal/desktop";
    (
        path(&format!("{base}/request/{sender}/{step}")),
        format!("{base}/session/{sender}/notype_paste"),
    )
}
async fn respond(
    c: &Connection,
    request: &OwnedObjectPath,
    code: u32,
    results: HashMap<String, OwnedVariant>,
) {
    c.emit_signal(
        None::<&str>,
        request,
        "org.freedesktop.portal.Request",
        "Response",
        &(code, results),
    )
    .await
    .unwrap();
}
fn text_value(s: &str) -> OwnedVariant {
    zbus::wire::Variant::from(s).try_to_owned().unwrap()
}
async fn transfer(c: &Connection, session: &str, serial: u32) {
    c.emit_signal(
        None::<&str>,
        "/org/freedesktop/portal/desktop",
        "org.freedesktop.portal.Clipboard",
        "SelectionTransfer",
        &(path(session), "text/plain;charset=utf-8", serial),
    )
    .await
    .unwrap();
}
#[zbus::interface(name = "org.freedesktop.portal.RemoteDesktop")]
impl Remote {
    #[zbus(property, name = "version")]
    fn version(&self) -> u32 {
        2
    }
    async fn create_session(
        &self,
        _options: HashMap<String, OwnedVariant>,
        #[zbus(connection)] c: &Connection,
        #[zbus(header)] header: zbus::message::Header<'_>,
    ) -> OwnedObjectPath {
        let (request, session) = portal_paths(&header, "create");
        c.object_server()
            .at(session.as_str(), PortalSession(self.0.clone()))
            .await
            .unwrap();
        self.0.lock().unwrap().sessions += 1;
        let results = HashMap::from([("session_handle".into(), text_value(&session))]);
        respond(c, &request, 0, results).await;
        request
    }
    async fn select_devices(
        &self,
        _session: OwnedObjectPath,
        options: HashMap<String, OwnedVariant>,
        #[zbus(connection)] c: &Connection,
        #[zbus(header)] header: zbus::message::Header<'_>,
    ) -> OwnedObjectPath {
        assert_eq!(
            u32::try_from(&options["types"]).unwrap(),
            1,
            "Keyboard only"
        );
        assert_eq!(<&str>::try_from(&options["restore_token"]).unwrap(), "old");
        let (request, _) = portal_paths(&header, "select");
        respond(c, &request, 0, HashMap::new()).await;
        request
    }
    async fn start(
        &self,
        _session: OwnedObjectPath,
        _parent: &str,
        _options: HashMap<String, OwnedVariant>,
        #[zbus(connection)] c: &Connection,
        #[zbus(header)] header: zbus::message::Header<'_>,
    ) -> OwnedObjectPath {
        let (request, _) = portal_paths(&header, "start");
        let mode = self.0.lock().unwrap().mode;
        if mode == 16 {
            respond(c, &request, 1, HashMap::new()).await;
        } else {
            let results = HashMap::from([
                ("devices".into(), 1u32.into()),
                ("clipboard_enabled".into(), true.into()),
                ("restore_token".into(), text_value("new")),
            ]);
            respond(c, &request, 0, results).await;
        }
        request
    }
    async fn notify_keyboard_keysym(
        &self,
        session: OwnedObjectPath,
        _options: HashMap<String, OwnedVariant>,
        key: i32,
        state: u32,
        #[zbus(connection)] c: &Connection,
    ) {
        let mode = {
            let mut d = self.0.lock().unwrap();
            d.keys.push((key, state));
            d.mode
        };
        // Mode 17 swallows the keystroke.
        if (key, state) == (0x76, 1) && mode != 17 {
            transfer(c, session.as_str(), 2).await;
        }
    }
}
struct PortalSession(Shared);
#[zbus::interface(name = "org.freedesktop.portal.Session")]
impl PortalSession {
    fn close(&self) {
        self.0.lock().unwrap().sessions -= 1;
    }
}
struct Clipboard(Shared);
#[zbus::interface(name = "org.freedesktop.portal.Clipboard")]
impl Clipboard {
    #[zbus(property, name = "version")]
    fn version(&self) -> u32 {
        1
    }
    fn request_clipboard(&self, _s: OwnedObjectPath, _o: HashMap<String, OwnedVariant>) {}
    async fn set_selection(
        &self,
        session: OwnedObjectPath,
        _options: HashMap<String, OwnedVariant>,
        #[zbus(connection)] c: &Connection,
    ) {
        // GNOME's clipboard manager reads a new selection at once.
        transfer(c, session.as_str(), 1).await;
    }
    fn selection_write(&self, _session: OwnedObjectPath, serial: u32) -> zbus::OwnedFd {
        let (mut read, write) = std::io::pipe().unwrap();
        let data = self.0.clone();
        std::thread::spawn(move || {
            let mut text = String::new();
            std::io::Read::read_to_string(&mut read, &mut text).unwrap();
            if serial == 2 {
                let caret = data.lock().unwrap().caret;
                type_text(&data, caret, &text);
            } else {
                data.lock().unwrap().clipboard = text;
            }
        });
        std::os::fd::OwnedFd::from(write).into()
    }
    fn selection_write_done(&self, _session: OwnedObjectPath, _serial: u32, success: bool) {
        assert!(success);
    }
}
struct Editable(Shared);
#[zbus::interface(name = "org.a11y.atspi.EditableText")]
impl Editable {
    async fn insert_text(&self, position: i32, text: &str, length: i32) -> bool {
        assert_eq!(
            length,
            text.len() as i32,
            "AT-SPI length is bytes, position is characters"
        );
        let mode = self.0.lock().unwrap().mode;
        if mode == 10 {
            tokio::time::sleep(Duration::from_secs(3)).await;
        }
        if mode == 12 {
            // Firefox replies before the edit is visible.
            let data = self.0.clone();
            data.lock().unwrap().writes += 1;
            let text = text.to_owned();
            tokio::spawn(async move {
                tokio::time::sleep(Duration::from_millis(250)).await;
                type_text(&data, position, &text);
            });
            return true;
        }
        let mut d = self.0.lock().unwrap();
        d.writes += 1;
        if mode == 8 {
            return false;
        }
        let byte = d
            .text
            .char_indices()
            .nth(position as usize)
            .map_or(d.text.len(), |(i, _)| i);
        d.text
            .insert_str(byte, if mode == 9 { "changed" } else { text });
        true
    }
}
struct Control(Shared, Arc<AtomicBool>);
#[zbus::interface(name = "so.notype.SyntheticControl")]
impl Control {
    fn reset(&self, mode: u32) {
        *self.0.lock().unwrap() = Data {
            mode,
            registered: true,
            ..Data::default()
        };
    }
    fn mutate(&self, mode: u32) {
        let mut d = self.0.lock().unwrap();
        match mode {
            4 => d.text = "Synthetic changed content".into(),
            5 => d.caret = 0,
            _ => d.mode = mode,
        }
    }
    fn stats(&self) -> (u32, u32, String, i32, bool) {
        let d = self.0.lock().unwrap();
        (d.writes, d.reads, d.text.clone(), d.caret, d.registered)
    }
    async fn focus(&self, #[zbus(connection)] c: &Connection) {
        let zero: OwnedVariant = 0i32.into();
        c.emit_signal(
            None::<&str>,
            FIELD,
            "org.a11y.atspi.Event.Object",
            "StateChanged",
            &(
                "focused",
                1i32,
                0i32,
                zero,
                HashMap::<String, OwnedVariant>::new(),
            ),
        )
        .await
        .unwrap();
    }
    /// Pasted key events, open portal sessions and clipboard text.
    fn portal(&self) -> (Vec<(i32, u32)>, i32, String) {
        let d = self.0.lock().unwrap();
        (d.keys.clone(), d.sessions, d.clipboard.clone())
    }
    fn shutdown(&self) {
        self.1.store(true, Ordering::Release);
    }
}
#[test]
#[ignore = "Private bus fixture, launched by integration test"]
fn fixture() {
    if std::env::var("NOTYPE_ATSPI_FIXTURE").as_deref() != Ok("1") {
        return;
    }
    assert_eq!(std::env::var("NOTYPE_DESKTOP_TEST").as_deref(), Ok("1"));
    tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .unwrap()
        .block_on(async {
            let data = Arc::new(Mutex::new(Data::default()));
            let quit = Arc::new(AtomicBool::new(false));
            let _connection = zbus::connection::Builder::session()
                .name(SERVICE)
                .name("org.a11y.Bus")
                .name("org.a11y.atspi.Registry")
                .name("org.freedesktop.portal.Desktop")
                .serve_at("/org/freedesktop/portal/desktop", Remote(data.clone()))
                .serve_at("/org/freedesktop/portal/desktop", Clipboard(data.clone()))
                .serve_at("/org/a11y/bus", Bus)
                .serve_at("/org/a11y/atspi/registry", Registry(data.clone()))
                .serve_at(FIELD, Accessible(data.clone(), false))
                .serve_at(FIELD, Text(data.clone()))
                .serve_at(FIELD, Editable(data.clone()))
                .serve_at(WINDOW, Accessible(data.clone(), true))
                .serve_at("/Control", Control(data, quit.clone()))
                .build()
                .await
                .unwrap();
            while !quit.load(Ordering::Acquire) {
                tokio::time::sleep(Duration::from_millis(20)).await;
            }
        });
}
struct Child(std::process::Child);
impl Drop for Child {
    fn drop(&mut self) {
        let _ = self.0.kill();
        let _ = self.0.wait();
    }
}
#[test]
#[ignore = "Run with tests/run_desktop.py on a private bus"]
fn guarded_cross_process_insertion() {
    assert_eq!(std::env::var("NOTYPE_DESKTOP_TEST").as_deref(), Ok("1"));
    let _child = Child(
        Command::new(std::env::current_exe().unwrap())
            .args(["--ignored", "--exact", "fixture", "--nocapture"])
            .env("NOTYPE_ATSPI_FIXTURE", "1")
            .stdout(Stdio::null())
            .spawn()
            .unwrap(),
    );
    tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .unwrap()
        .block_on(async {
            let connection = Connection::session().await.unwrap();
            let control = Proxy::new(
                &connection,
                SERVICE,
                "/Control",
                "so.notype.SyntheticControl",
            )
            .await
            .unwrap();
            let ready = async {
                loop {
                    if control
                        .call::<_, _, (u32, u32, String, i32, bool)>("Stats", &())
                        .await
                        .is_ok()
                    {
                        break;
                    }
                    tokio::time::sleep(Duration::from_millis(20)).await;
                }
            };
            tokio::time::timeout(Duration::from_secs(5), ready)
                .await
                .unwrap();
            let integration = Integration::start();
            tokio::time::timeout(Duration::from_secs(5), async {
                while !integration.ready() {
                    tokio::time::sleep(Duration::from_millis(10)).await;
                }
            })
            .await
            .unwrap();
            for (initial, mutation, expected) in [
                (0u32, 0u32, Delivery::Inserted),
                (11, 0, Delivery::Inserted),
                (1, 0, Delivery::UnsafeField),
                (2, 0, Delivery::UnsafeField),
                (3, 0, Delivery::UnsafeField),
                (0, 4, Delivery::Changed),
                (0, 5, Delivery::Changed),
                (0, 6, Delivery::Changed),
                (0, 7, Delivery::Changed),
                (0, 8, Delivery::Unconfirmed),
                (0, 9, Delivery::Unconfirmed),
                (0, 10, Delivery::Unconfirmed),
                (12, 0, Delivery::Inserted),
                (13, 0, Delivery::Unsupported),
                (14, 0, Delivery::Terminal),
            ] {
                let _: () = control.call("Reset", &(initial,)).await.unwrap();
                let _: () = control.call("Focus", &()).await.unwrap();
                tokio::time::sleep(Duration::from_millis(50)).await;
                let ticket = integration
                    .prepare()
                    .expect("Focus event must identify fixture field");
                tokio::time::sleep(Duration::from_millis(100)).await;
                if mutation != 0 {
                    let _: () = control.call("Mutate", &(mutation,)).await.unwrap();
                }
                let delivery = tokio::task::spawn_blocking(move || {
                    ticket.deliver(" café 🦀".into(), Arc::new(AtomicBool::new(false)), None)
                })
                .await
                .unwrap();
                let delivery = delivery.0.delivery;
                assert_eq!(delivery, expected, "scenario {initial}/{mutation}");
                if mutation == 10 {
                    tokio::time::sleep(Duration::from_millis(1200)).await;
                }
                let (writes, reads, text, caret, _): (u32, u32, String, i32, bool) =
                    control.call("Stats", &()).await.unwrap();
                assert_eq!(
                    writes,
                    u32::from(expected == Delivery::Inserted || expected == Delivery::Unconfirmed),
                    "No automatic retry"
                );
                if initial == 1 {
                    assert_eq!(reads, 0, "Never read password text");
                }
                if expected == Delivery::Inserted {
                    assert_eq!(text, "αβ café 🦀 suffix");
                    assert_eq!(caret, 9);
                }
            }
            // Fields without direct insertion, and refusals, with paste authorized.
            let pasted = [(0xffe3, 1u32), (0x76, 1), (0x76, 0), (0xffe3, 0)].to_vec();
            for (initial, mutation, expected, copied, types) in [
                (13u32, 0u32, Delivery::Pasted, true, true),
                (17, 0, Delivery::PasteSent, true, true),
                // Direct insertion never touches the portal or the clipboard.
                (0, 0, Delivery::Inserted, false, false),
                // Refused destinations get the clipboard, never a keystroke.
                (13, 5, Delivery::Changed, true, false),
                (1, 0, Delivery::UnsafeField, true, false),
                (14, 0, Delivery::Terminal, true, false),
                (2, 0, Delivery::UnsafeField, true, false),
                (16, 0, Delivery::PasteDenied, false, false),
            ] {
                let _: () = control.call("Reset", &(initial,)).await.unwrap();
                let _: () = control.call("Focus", &()).await.unwrap();
                tokio::time::sleep(Duration::from_millis(50)).await;
                let ticket = integration.prepare().unwrap();
                tokio::time::sleep(Duration::from_millis(100)).await;
                if mutation != 0 {
                    let _: () = control.call("Mutate", &(mutation,)).await.unwrap();
                }
                let (report, update) = tokio::task::spawn_blocking(move || {
                    ticket.deliver(
                        " café 🦀".into(),
                        Arc::new(AtomicBool::new(false)),
                        Some(PasteAccess {
                            token: "old".to_owned().into(),
                            unverified: false,
                        }),
                    )
                })
                .await
                .unwrap();
                let scenario = format!("paste scenario {initial}/{mutation}");
                assert_eq!(
                    report,
                    Report {
                        delivery: expected,
                        copied
                    },
                    "{scenario}"
                );
                match update {
                    TokenUpdate::Replace(token) => assert_eq!(*token, "new", "{scenario}"),
                    TokenUpdate::Forget => assert_eq!(expected, Delivery::PasteDenied),
                    TokenUpdate::Keep => assert_eq!(expected, Delivery::Inserted),
                }
                let (keys, sessions, clipboard): (Vec<(i32, u32)>, i32, String) =
                    control.call("Portal", &()).await.unwrap();
                let expected_keys = if types { pasted.clone() } else { vec![] };
                assert_eq!(keys, expected_keys, "{scenario}");
                assert_eq!(sessions, 0, "{scenario}: session left open");
                assert_eq!(clipboard == " café 🦀", copied, "{scenario}");
                let (_, _, text, _, _): (u32, u32, String, i32, bool) =
                    control.call("Stats", &()).await.unwrap();
                assert_eq!(
                    text.contains("café"),
                    matches!(expected, Delivery::Inserted | Delivery::Pasted),
                    "{scenario}"
                );
            }
            let _: () = control.call("Reset", &(0u32,)).await.unwrap();
            let _: () = control.call("Focus", &()).await.unwrap();
            tokio::time::sleep(Duration::from_millis(50)).await;
            let ticket = integration.prepare().unwrap();
            assert_eq!(
                tokio::task::spawn_blocking(move || ticket.deliver(
                    "Synthetic".into(),
                    Arc::new(AtomicBool::new(true)),
                    None
                ))
                .await
                .unwrap()
                .0
                .delivery,
                Delivery::Cancelled
            );
            let (writes, _, _, _, _): (u32, u32, String, i32, bool) =
                control.call("Stats", &()).await.unwrap();
            assert_eq!(writes, 0);
            integration.stop();
            assert!(integration.prepare().is_none());
            tokio::time::timeout(Duration::from_secs(2), async {
                loop {
                    let (_, _, _, _, registered): (u32, u32, String, i32, bool) =
                        control.call("Stats", &()).await.unwrap();
                    if !registered {
                        break;
                    }
                    tokio::time::sleep(Duration::from_millis(20)).await;
                }
            })
            .await
            .unwrap();
            let _: () = control.call("Shutdown", &()).await.unwrap();
        });
}
