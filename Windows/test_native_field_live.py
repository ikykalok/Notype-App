"""Exercise real Win32 messages against synthetic, hidden edit controls."""

import ctypes as ct
from ctypes import wintypes as wt
import subprocess
import sys
import unittest

from windows_input import native_field, replace_native

CHILD = r'''
import ctypes as ct
import sys
from ctypes import wintypes as wt
k = ct.WinDLL("kernel32", use_last_error=True)
k.LoadLibraryW("msftedit.dll")
k.LoadLibraryW("riched20.dll")
u = ct.WinDLL("user32", use_last_error=True)
u.CreateWindowExW.argtypes = [wt.DWORD, wt.LPCWSTR, wt.LPCWSTR, wt.DWORD, ct.c_int, ct.c_int, ct.c_int, ct.c_int, wt.HWND, wt.HMENU, wt.HINSTANCE, ct.c_void_p]
u.CreateWindowExW.restype = wt.HWND
u.SendMessageW.argtypes = [wt.HWND, wt.UINT, wt.WPARAM, wt.LPARAM]
u.GetMessageW.argtypes = [ct.POINTER(wt.MSG), wt.HWND, wt.UINT, wt.UINT]
class_name = sys.argv[1]
initial = sys.argv[2]
sel_start = int(sys.argv[3])
sel_end = int(sys.argv[4])
handle = u.CreateWindowExW(0, class_name, initial, 0x80000000 | 0x0004, 0, 0, 300, 100, None, None, None, None)
if not handle:
    raise OSError("Could not create hidden test control")
u.SendMessageW(handle, 0x00B1, sel_start, sel_end)
print(handle, flush=True)
message = wt.MSG()
while u.GetMessageW(ct.byref(message), None, 0, 0) > 0:
    u.TranslateMessage(ct.byref(message))
    u.DispatchMessageW(ct.byref(message))
'''


class NativeFieldIntegrationTests(unittest.TestCase):
    def spawn_control(self, class_name, initial, start, end):
        child = subprocess.Popen(
            [sys.executable, "-c", CHILD, class_name, initial, str(start), str(end)],
            stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
            creationflags=subprocess.CREATE_NO_WINDOW,
        )
        line = child.stdout.readline()
        self.assertTrue(line.strip(), f"Synthetic {class_name} control did not start")
        return child, int(line.strip())

    def stop_control(self, child):
        child.terminate()
        child.wait(timeout=5)
        child.stdout.close()
        child.stderr.close()

    def test_cross_process_background_edit(self):
        child, handle = self.spawn_control("Edit", "Synthetic old text", 10, 13)
        try:
            field, text = native_field((handle, handle))
            self.assertEqual(text, "Synthetic old text")
            self.assertEqual(field.selection, (10, 13))
            self.assertTrue(replace_native((handle, handle), field, "new"))
            self.assertEqual(native_field((handle, handle))[1], "Synthetic new text")
        finally:
            self.stop_control(child)

    def test_cross_process_richedit_multiline_and_emoji(self):
        for class_name in ("RichEdit20W", "RICHEDIT50W"):
            with self.subTest(class_name=class_name):
                # "a\r\n😀\r\nb" -> RichEdit internal offsets: a(0) \r(1) 😀(2,3) \r(4) b(5)
                child, handle = self.spawn_control(class_name, "a\r\n😀\r\nb", 5, 6)
                try:
                    field, text = native_field((handle, handle))
                    self.assertEqual(text, "a\r\n😀\r\nb")
                    self.assertEqual(field.selection, (5, 6))
                    self.assertTrue(replace_native((handle, handle), field, "line1\nline2"))
                    after_field, after_text = native_field((handle, handle))
                    self.assertEqual(after_text, "a\r\n😀\r\nline1\r\nline2")
                    # Select All includes RichEdit's trailing end-of-paragraph marker.
                    user32 = ct.WinDLL("user32", use_last_error=True)
                    user32.SendMessageW.argtypes = [wt.HWND, wt.UINT, wt.WPARAM, wt.LPARAM]
                    user32.SendMessageW(handle, 0x00B1, 0, -1)
                    all_field, _ = native_field((handle, handle))
                    self.assertTrue(replace_native((handle, handle), all_field, "cleared"))
                    self.assertEqual(native_field((handle, handle))[1], "cleared")
                finally:
                    self.stop_control(child)


if __name__ == "__main__":
    unittest.main()
