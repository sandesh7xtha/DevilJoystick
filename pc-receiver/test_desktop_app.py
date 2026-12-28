import unittest
from urllib.parse import parse_qs, urlsplit
from unittest.mock import Mock
from types import SimpleNamespace

from desktop_app import ReceiverDesktopApp, build_setup_uri


class DesktopSetupQrTests(unittest.TestCase):
    def test_setup_uri_encodes_hotspot_credentials_and_receiver(self):
        uri = build_setup_uri("Laptop Hotspot", "pass word&safe", "192.168.137.1")
        parsed = urlsplit(uri)
        query = parse_qs(parsed.query)
        self.assertEqual((parsed.scheme, parsed.netloc), ("devilgamepad", "setup"))
        self.assertEqual(query["ssid"], ["Laptop Hotspot"])
        self.assertEqual(query["password"], ["pass word&safe"])
        self.assertEqual(query["host"], ["192.168.137.1"])
        self.assertEqual(query["port"], ["5005"])

    def test_setup_uri_rejects_missing_ssid_and_invalid_ip(self):
        with self.assertRaises(ValueError):
            build_setup_uri(" ", "password", "192.168.137.1")
        with self.assertRaises(ValueError):
            build_setup_uri("Hotspot", "password", "not-an-ip")

    def test_start_host_generates_qr_then_starts_receiver(self):
        app = ReceiverDesktopApp.__new__(ReceiverDesktopApp)
        app.ssid = Mock()
        app.password = Mock()
        app.status = Mock()
        app.host_start_pending = True
        app._append_log = Mock()
        app.generate_qr = Mock(return_value=True)
        app.start_receiver = Mock()
        configuration = SimpleNamespace(
            ssid="Laptop Hotspot",
            passphrase="password123",
            already_running=False,
        )

        app._handle_hotspot_started(configuration)

        app.ssid.set.assert_called_once_with("Laptop Hotspot")
        app.password.set.assert_called_once_with("password123")
        self.assertFalse(app.host_start_pending)
        app.generate_qr.assert_called_once_with()
        app.start_receiver.assert_called_once_with()

    def test_host_does_not_start_receiver_if_qr_generation_fails(self):
        app = ReceiverDesktopApp.__new__(ReceiverDesktopApp)
        app.ssid = Mock()
        app.password = Mock()
        app.status = Mock()
        app.host_start_pending = True
        app._append_log = Mock()
        app.generate_qr = Mock(return_value=False)
        app.start_receiver = Mock()
        configuration = SimpleNamespace(
            ssid="Laptop Hotspot",
            passphrase="password123",
            already_running=True,
        )

        app._handle_hotspot_started(configuration)

        app.generate_qr.assert_called_once_with()
        app.start_receiver.assert_not_called()

    def test_qr_size_adapts_to_smaller_window_without_becoming_tiny(self):
        size = ReceiverDesktopApp.qr_size_for_window(480, 440)
        self.assertEqual(size, 140)
        self.assertLess(
            ReceiverDesktopApp.qr_size_for_window(600, 520),
            ReceiverDesktopApp.qr_size_for_window(720, 640),
        )
        self.assertEqual(ReceiverDesktopApp.qr_size_for_window(720, 640), 230)


if __name__ == "__main__":
    unittest.main()
