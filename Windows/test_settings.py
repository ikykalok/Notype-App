"""API keys and shortcuts must survive a restart."""

from pathlib import Path
from types import SimpleNamespace
import tempfile
import unittest
from unittest.mock import MagicMock, patch

import app
import settings
from settings import Settings


class Variable:
    def __init__(self, value):
        self.value = value

    def get(self):
        return self.value

    def set(self, value):
        self.value = value


class Vault:
    def __init__(self):
        self.saved = {}

    def get_password(self, _service, name):
        return self.saved.get(name)

    def set_password(self, _service, name, key):
        self.saved[name] = key

    def delete_password(self, _service, name):
        from keyring.errors import PasswordDeleteError
        if self.saved.pop(name, None) is None:
            raise PasswordDeleteError()


class PersistenceTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.vault = Vault()
        for patcher in (patch.object(settings, "DIRECTORY", Path(folder.name)),
                        patch.object(settings, "FILE", Path(folder.name) / "settings.json"),
                        patch.object(settings, "credential_store", return_value=self.vault),
                        patch.dict("os.environ", {"GROQ_API_KEY": ""})):
            patcher.start()
            self.addCleanup(patcher.stop)

    def window(self, saved=None, **options):
        saved = saved or Settings()
        return SimpleNamespace(
            settings=saved, shortcuts=app.get_shortcuts(saved), saved_keys=["", ""],
            keys=[Variable(" synthetic-key "), Variable("")], detail=Variable(""),
            options={name: Variable(value) for name, value in options.items()},
            refresh_shortcut_label=MagicMock())

    def test_key_survives_restart_without_save_button(self):
        app.Notype.save_key(self.window(remember_keys=True))
        self.assertEqual(settings.load_keys(Settings.load()), ["synthetic-key", ""])

    def test_ticking_remember_is_kept_with_the_key(self):
        off = Settings(remember_keys=False)
        off.save()
        app.Notype.save_key(self.window(off, remember_keys=True))
        self.assertEqual(settings.load_keys(Settings.load()), ["synthetic-key", ""])

    def test_key_is_not_stored_when_remember_is_off(self):
        app.Notype.save_key(self.window(Settings(remember_keys=False), remember_keys=False))
        self.assertEqual(self.vault.saved, {})

    def test_recorded_shortcut_survives_restart(self):
        window = self.window(hold="Ctrl+Alt+D")
        app.Notype.save_shortcut(window, "hold")
        self.assertEqual(Settings.load().hold, "Ctrl+Alt+D")
        self.assertEqual(window.shortcuts, app.get_shortcuts(Settings.load()))

    def test_conflicting_shortcut_is_rejected_and_restored(self):
        window = self.window(hold="Ctrl+Alt+V")
        with patch.object(app.messagebox, "showerror") as error:
            app.Notype.save_shortcut(window, "hold")
        error.assert_called_once()
        self.assertEqual(window.options["hold"].get(), "Ctrl+Shift+Space")
        self.assertFalse(settings.FILE.exists())


if __name__ == "__main__":
    unittest.main()
