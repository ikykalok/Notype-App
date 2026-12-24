//! Event sequences below were recorded from GNOME Shell 50.1: `Deactivated` is only
//! emitted when the main key is released before every modifier, and a held key
//! re-emits `Activated` after the repeat delay and then at the repeat interval.
use notype_linux::shortcuts::{Action, Autorepeat, Event, KeyTracker, Session, Shortcut};

const GNOME: Autorepeat = Autorepeat::On {
    delay: 500,
    interval: 30,
};

/// Drives tracker + recording session the way the portal loop and UI do.
struct Rig {
    keys: KeyTracker,
    session: Session,
    now: u64,
    actions: Vec<(u64, Action)>,
}
impl Rig {
    fn new(repeat: Autorepeat) -> Self {
        Self {
            keys: KeyTracker::new(repeat),
            session: Session::default(),
            now: 0,
            actions: vec![],
        }
    }
    fn feed(&mut self, events: Vec<Event>) {
        for event in events {
            if let Some(action) = self.session.event(event, false) {
                self.actions.push((self.now, action));
            }
        }
    }
    fn advance(&mut self, to: u64) {
        while let Some(deadline) = self.keys.deadline().filter(|d| *d <= to) {
            self.now = deadline;
            let events = self.keys.expire(deadline);
            self.feed(events);
        }
        self.now = to;
    }
    fn down(&mut self, key: Shortcut, at: u64) {
        self.advance(at);
        // Compositor timestamps have an unrelated origin.
        let events = self.keys.activated(key, 98_000_000 + at, at);
        self.feed(events);
    }
    fn up(&mut self, key: Shortcut, at: u64) {
        self.advance(at);
        let events = self.keys.deactivated(key);
        self.feed(events);
    }
    fn hold_repeating(&mut self, key: Shortcut, from: u64, to: u64) {
        self.down(key, from);
        let mut at = from + 500;
        while at < to {
            self.down(key, at);
            at += 30;
        }
        self.advance(to);
    }
    fn kinds(&self) -> Vec<Action> {
        self.actions.iter().map(|a| a.1).collect()
    }
}
use Action::{Start, Stop};

#[test]
fn hold_starts_and_stops_once_with_normal_release() {
    let mut rig = Rig::new(GNOME);
    rig.hold_repeating(Shortcut::Hold, 1000, 3000);
    rig.up(Shortcut::Hold, 3000);
    rig.advance(10_000);
    assert_eq!(rig.actions, [(1000, Start), (3000, Stop)]);
}
#[test]
fn hold_stops_when_a_modifier_is_released_first() {
    let mut rig = Rig::new(GNOME);
    rig.hold_repeating(Shortcut::Hold, 1000, 3000);
    rig.advance(10_000);
    assert_eq!(rig.kinds(), [Start, Stop]);
    let stopped = rig.actions[1].0;
    assert!((3000..3500).contains(&stopped), "stopped at {stopped}");
}
#[test]
fn short_hold_with_lost_release_stops_after_the_repeat_delay() {
    let mut rig = Rig::new(GNOME);
    rig.down(Shortcut::Hold, 1000);
    rig.advance(10_000);
    assert_eq!(rig.kinds(), [Start, Stop]);
    assert!(rig.actions[1].0 <= 2000);
}
#[test]
fn toggle_stops_on_second_press_after_a_lost_release() {
    for second in [1300, 1700, 4000, 60_000] {
        let mut rig = Rig::new(GNOME);
        rig.down(Shortcut::Toggle, 1000);
        rig.down(Shortcut::Toggle, second);
        rig.advance(second + 5000);
        assert_eq!(rig.actions, [(1000, Start), (second, Stop)]);
    }
}
#[test]
fn long_toggle_press_is_one_activation() {
    let mut rig = Rig::new(GNOME);
    rig.hold_repeating(Shortcut::Toggle, 1000, 4000);
    rig.up(Shortcut::Toggle, 4000);
    assert_eq!(rig.kinds(), [Start]);
    rig.hold_repeating(Shortcut::Toggle, 6000, 8000);
    rig.advance(9000);
    assert_eq!(rig.actions, [(1000, Start), (6000, Stop)]);
}
#[test]
fn stalled_delivery_does_not_turn_repeats_into_presses() {
    let mut rig = Rig::new(GNOME);
    rig.hold_repeating(Shortcut::Toggle, 1000, 1600);
    // The compositor stalls: queued repeats arrive late but keep their timestamps.
    rig.advance(3600);
    let mut at = 1620;
    while at < 3600 {
        let events = rig.keys.activated(Shortcut::Toggle, 98_000_000 + at, 3600);
        rig.feed(events);
        at += 30;
    }
    assert_eq!(rig.kinds(), [Start]);
}
#[test]
fn duplicate_deliveries_are_ignored() {
    let mut rig = Rig::new(GNOME);
    rig.down(Shortcut::Toggle, 1000);
    rig.down(Shortcut::Toggle, 1000);
    rig.up(Shortcut::Toggle, 1100);
    rig.up(Shortcut::Toggle, 1100);
    assert_eq!(rig.kinds(), [Start]);
    rig.down(Shortcut::Toggle, 3000);
    rig.up(Shortcut::Toggle, 3100);
    assert_eq!(rig.kinds(), [Start, Stop]);
}
#[test]
fn rapid_real_presses_all_count() {
    let mut rig = Rig::new(GNOME);
    for n in 0..4 {
        rig.down(Shortcut::Toggle, 1000 + n * 250);
        rig.up(Shortcut::Toggle, 1080 + n * 250);
    }
    assert_eq!(rig.kinds(), [Start, Stop, Start, Stop]);
}
#[test]
fn without_autorepeat_a_hold_is_never_guessed_released() {
    for repeat in [Autorepeat::Off, Autorepeat::Unknown] {
        let mut rig = Rig::new(repeat);
        rig.down(Shortcut::Hold, 1000);
        rig.advance(60_000);
        assert_eq!(rig.kinds(), [Start]);
        rig.up(Shortcut::Hold, 60_000);
        assert_eq!(rig.kinds(), [Start, Stop]);
    }
}
#[test]
fn disabled_autorepeat_makes_every_activation_a_press() {
    let mut rig = Rig::new(Autorepeat::Off);
    rig.down(Shortcut::Toggle, 1000);
    rig.down(Shortcut::Toggle, 1500);
    assert_eq!(rig.kinds(), [Start, Stop]);
}
#[test]
fn missing_timestamps_fall_back_to_arrival_time() {
    let mut keys = KeyTracker::new(GNOME);
    assert_eq!(
        keys.activated(Shortcut::Toggle, 0, 1000),
        [Event::ToggleDown]
    );
    assert!(keys.activated(Shortcut::Toggle, 0, 1500).is_empty());
    assert_eq!(
        keys.activated(Shortcut::Toggle, 0, 4000),
        [Event::ToggleUp, Event::ToggleDown]
    );
}
#[test]
fn slow_repeat_interval_and_early_duplicate_keep_one_hold() {
    let mut rig = Rig::new(Autorepeat::On {
        delay: 500,
        interval: 400,
    });
    for at in [1000, 1030, 1500, 1900, 2300, 2700] {
        rig.down(Shortcut::Hold, at);
    }
    rig.up(Shortcut::Hold, 2900);
    assert_eq!(rig.actions, [(1000, Start), (2900, Stop)]);
}
