#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Event {
    HoldDown,
    HoldUp,
    ToggleDown,
    ToggleUp,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Action {
    Start,
    Stop,
}
#[derive(Default)]
pub struct Session {
    holding: bool,
    hold_down: bool,
    toggled: bool,
    toggle_down: bool,
}
impl Session {
    pub fn event(&mut self, event: Event, busy: bool) -> Option<Action> {
        use Event::*;
        match event {
            ToggleUp => {
                self.toggle_down = false;
                None
            }
            ToggleDown if !self.toggle_down => {
                self.toggle_down = true;
                if busy {
                    return None;
                }
                if self.toggled {
                    self.toggled = false;
                    self.holding = false;
                    Some(Action::Stop)
                } else if self.holding {
                    self.toggled = true;
                    self.holding = false;
                    None
                } else {
                    self.toggled = true;
                    Some(Action::Start)
                }
            }
            HoldDown if !self.hold_down => {
                self.hold_down = true;
                if busy || self.holding || self.toggled {
                    return None;
                }
                self.holding = true;
                Some(Action::Start)
            }
            HoldUp => {
                self.hold_down = false;
                if self.holding {
                    self.holding = false;
                    Some(Action::Stop)
                } else {
                    None
                }
            }
            _ => None,
        }
    }
    pub fn begin_manual(&mut self) {
        self.holding = false;
        self.toggled = true;
    }
    /// End a recording without treating a held key's autorepeat as a new press.
    pub fn reset(&mut self) {
        self.holding = false;
        self.toggled = false;
    }
    /// The old portal can no longer deliver releases; a new session starts fresh.
    pub fn disconnect(&mut self) {
        *self = Self::default();
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Shortcut {
    Hold,
    Toggle,
}
impl Shortcut {
    fn down(self) -> Event {
        match self {
            Self::Hold => Event::HoldDown,
            Self::Toggle => Event::ToggleDown,
        }
    }
    fn up(self) -> Event {
        match self {
            Self::Hold => Event::HoldUp,
            Self::Toggle => Event::ToggleUp,
        }
    }
}
/// The desktop's keyboard autorepeat, in milliseconds.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Autorepeat {
    /// Not known: trust the portal's releases, except once a repeat stream is seen.
    Unknown,
    Off,
    On {
        delay: u64,
        interval: u64,
    },
}
/// Two activations closer than this are one press delivered twice.
const DUPLICATE: u64 = 60;
/// Allowed deviation of the first repeat from the configured delay.
const DELAY_SLACK: u64 = 40;
/// Longest gap that still belongs to a running repeat stream, unless the desktop
/// repeats more slowly than that.
const STREAM_GAP: u64 = 200;
/// How long repeats may be overdue before the key counts as released.
const RELEASE_GRACE: u64 = 350;

#[derive(Default)]
struct Key {
    down: bool,
    streaming: bool,
    /// Compositor timestamp and local arrival of the latest activation. Kept after
    /// an inferred release so that late repeats are not mistaken for a new press.
    last: Option<(u64, u64)>,
}
/// Turns portal activations into exactly one down and one up per physical press.
///
/// GNOME Shell omits `Deactivated` when a modifier is released before the main key,
/// and re-emits `Activated` while the shortcut is held. A held key is therefore
/// recognised by its repeats, and a missing release by the repeats stopping.
pub struct KeyTracker {
    repeat: Autorepeat,
    hold: Key,
    toggle: Key,
}
impl KeyTracker {
    pub fn new(repeat: Autorepeat) -> Self {
        Self {
            repeat,
            hold: Key::default(),
            toggle: Key::default(),
        }
    }
    fn key(&mut self, shortcut: Shortcut) -> &mut Key {
        match shortcut {
            Shortcut::Hold => &mut self.hold,
            Shortcut::Toggle => &mut self.toggle,
        }
    }
    fn stream_gap(&self) -> u64 {
        match self.repeat {
            Autorepeat::On { interval, .. } => STREAM_GAP.max(interval * 3),
            _ => STREAM_GAP,
        }
    }
    /// `stamp` is the portal's event time (0 if absent), `now` a local monotonic time.
    pub fn activated(&mut self, shortcut: Shortcut, stamp: u64, now: u64) -> Vec<Event> {
        let repeat = self.repeat;
        let stream_gap = self.stream_gap();
        let key = self.key(shortcut);
        let gap = key.last.map(|(last, seen)| {
            if stamp != 0 && last != 0 && stamp >= last {
                stamp - last
            } else {
                now.saturating_sub(seen)
            }
        });
        key.last = Some((stamp, now));
        if let Some(gap) = gap {
            let continues = gap <= DUPLICATE
                || (key.streaming && gap <= stream_gap)
                || match repeat {
                    Autorepeat::Unknown => key.down,
                    Autorepeat::Off => false,
                    Autorepeat::On { delay, .. } => {
                        !key.streaming && gap.abs_diff(delay) <= DELAY_SLACK
                    }
                };
            if continues {
                key.streaming |= match repeat {
                    // A duplicate ahead of the first repeat does not start a stream.
                    Autorepeat::On { .. } => gap > DUPLICATE,
                    _ => gap > 0 && gap <= STREAM_GAP,
                };
                return vec![];
            }
        }
        key.streaming = false;
        if std::mem::replace(&mut key.down, true) {
            vec![shortcut.up(), shortcut.down()]
        } else {
            vec![shortcut.down()]
        }
    }
    pub fn deactivated(&mut self, shortcut: Shortcut) -> Vec<Event> {
        let key = std::mem::take(self.key(shortcut));
        if key.down {
            vec![shortcut.up()]
        } else {
            vec![]
        }
    }
    fn key_deadline(&self, key: &Key) -> Option<u64> {
        let (_, seen) = key.last.filter(|_| key.down)?;
        match self.repeat {
            _ if key.streaming => Some(seen + self.stream_gap() + RELEASE_GRACE / 2),
            Autorepeat::On { delay, .. } => Some(seen + delay + RELEASE_GRACE),
            _ => None,
        }
    }
    /// Local time at which a silent key must be considered released.
    pub fn deadline(&self) -> Option<u64> {
        [&self.hold, &self.toggle]
            .into_iter()
            .filter_map(|key| self.key_deadline(key))
            .min()
    }
    pub fn expire(&mut self, now: u64) -> Vec<Event> {
        let mut events = vec![];
        for shortcut in [Shortcut::Hold, Shortcut::Toggle] {
            let due = match shortcut {
                Shortcut::Hold => self.key_deadline(&self.hold),
                Shortcut::Toggle => self.key_deadline(&self.toggle),
            };
            if due.is_some_and(|due| due <= now) {
                self.key(shortcut).down = false;
                events.push(shortcut.up());
            }
        }
        events
    }
}
