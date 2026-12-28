import asyncio
import sys
import types
import unittest
from unittest.mock import patch

from hotspot_control import start_saved_hotspot, stop_saved_hotspot


class FakeTetheringManager:
    def __init__(self, state, operation_status):
        self.tethering_operational_state = state
        self.operation_status = operation_status
        self.start_calls = 0
        self.stop_calls = 0

    def get_current_access_point_configuration(self):
        return types.SimpleNamespace(ssid="Laptop Hotspot", passphrase="private-pass")

    async def start_tethering_async(self):
        self.start_calls += 1
        return types.SimpleNamespace(status=self.operation_status, additional_error_message="")

    async def stop_tethering_async(self):
        self.stop_calls += 1
        return types.SimpleNamespace(status=self.operation_status, additional_error_message="")


class HotspotControlTests(unittest.TestCase):
    def run_with_manager(self, manager, action):
        connectivity = types.ModuleType("winsdk.windows.networking.connectivity")
        connectivity.NetworkInformation = types.SimpleNamespace(
            get_internet_connection_profile=lambda: object()
        )
        networkoperators = types.ModuleType("winsdk.windows.networking.networkoperators")
        networkoperators.NetworkOperatorTetheringManager = types.SimpleNamespace(
            create_from_connection_profile=lambda profile: manager
        )
        networkoperators.TetheringOperationalState = types.SimpleNamespace(ON="on", OFF="off")
        networkoperators.TetheringOperationStatus = types.SimpleNamespace(SUCCESS="success")
        with patch.dict(
            sys.modules,
            {
                "winsdk.windows.networking.connectivity": connectivity,
                "winsdk.windows.networking.networkoperators": networkoperators,
            },
        ):
            return asyncio.run(action())

    def test_start_reads_saved_credentials_and_starts_hotspot(self):
        manager = FakeTetheringManager("off", "success")
        result = self.run_with_manager(manager, start_saved_hotspot)
        self.assertEqual((result.ssid, result.passphrase), ("Laptop Hotspot", "private-pass"))
        self.assertFalse(result.already_running)
        self.assertEqual(manager.start_calls, 1)

    def test_start_does_not_restart_an_already_running_hotspot(self):
        manager = FakeTetheringManager("on", "success")
        result = self.run_with_manager(manager, start_saved_hotspot)
        self.assertTrue(result.already_running)
        self.assertEqual(manager.start_calls, 0)

    def test_start_surfaces_windows_operation_errors(self):
        manager = FakeTetheringManager("off", "radio-off")
        with self.assertRaisesRegex(RuntimeError, "radio-off"):
            self.run_with_manager(manager, start_saved_hotspot)

    def test_stop_only_calls_windows_when_hotspot_is_on(self):
        manager = FakeTetheringManager("off", "success")
        self.assertFalse(self.run_with_manager(manager, stop_saved_hotspot))
        self.assertEqual(manager.stop_calls, 0)
