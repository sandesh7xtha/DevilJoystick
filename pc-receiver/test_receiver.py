import socket
import struct
import threading
import time
import unittest

from receiver import (
    KEYBOARD_EVENT_FLAG,
    KEYBOARD_MODE_FLAG,
    MOUSE_CLICK_FLAG,
    MOUSE_CLICK_SHIFT,
    MOUSE_MODE_FLAG,
    MOUSE_SCROLL_FLAG,
    MOUSE_SHORTCUT_FLAG,
    MOUSE_SHORTCUT_SHIFT,
    MOUSE_LEFT_BUTTON,
    MOUSE_RIGHT_BUTTON,
    MOUSE_ZOOM_FLAG,
    AsyncMouseController,
    ControllerPipeline,
    MAX_DEVICES,
    MultiDeviceReceiver,
    PACKET_FORMAT,
    PACKET_SIZE,
    PadState,
    udp_listener,
)


class FakeGamepad:
    XUSB_GAMEPAD_A = "A"
    XUSB_GAMEPAD_B = "B"
    XUSB_GAMEPAD_X = "X"
    XUSB_GAMEPAD_Y = "Y"
    XUSB_GAMEPAD_LEFT_SHOULDER = "LB"
    XUSB_GAMEPAD_RIGHT_SHOULDER = "RB"
    XUSB_GAMEPAD_BACK = "BACK"
    XUSB_GAMEPAD_START = "START"
    XUSB_GAMEPAD_LEFT_THUMB = "L3"
    XUSB_GAMEPAD_RIGHT_THUMB = "R3"
    XUSB_GAMEPAD_DPAD_UP = "UP"
    XUSB_GAMEPAD_DPAD_DOWN = "DOWN"
    XUSB_GAMEPAD_DPAD_LEFT = "LEFT"
    XUSB_GAMEPAD_DPAD_RIGHT = "RIGHT"

    def __init__(self):
        self.axes = (0, 0, 0, 0)
        self.triggers = (0, 0)
        self.buttons = set()
        self.updates = 0

    def left_joystick(self, x_value, y_value):
        self.axes = (x_value, y_value, self.axes[2], self.axes[3])

    def right_joystick(self, x_value, y_value):
        self.axes = (self.axes[0], self.axes[1], x_value, y_value)

    def left_trigger(self, value):
        self.triggers = (value, self.triggers[1])

    def right_trigger(self, value):
        self.triggers = (self.triggers[0], value)

    def press_button(self, button):
        self.buttons.add(button)

    def release_button(self, button):
        self.buttons.discard(button)

    def update(self):
        self.updates += 1


class FakeMouseButtons:
    left = "left"
    right = "right"


class FakeMouseController:
    def __init__(self):
        self.moves = []
        self.buttons = set()
        self.clicks = []
        self.scrolls = []
        self.zooms = []
        self.shortcuts = []

    def move(self, dx, dy):
        self.moves.append((dx, dy))

    def press(self, button):
        self.buttons.add(button)

    def release(self, button):
        self.buttons.discard(button)

    def click(self, button, count):
        self.clicks.append((button, count))

    def scroll(self, dx, dy):
        self.scrolls.append((dx, dy))

    def zoom(self, amount):
        self.zooms.append(amount)

    def shortcut(self, keys):
        self.shortcuts.append(keys)


class FakeKeyboardKeys:
    backspace = "backspace"
    tab = "tab"
    enter = "enter"
    esc = "esc"
    delete = "delete"
    ctrl = "ctrl"
    alt = "alt"
    shift = "shift"
    cmd = "cmd"


class FakeKeyboardController:
    def __init__(self):
        self.events = []
        self.typed = []

    def press(self, key):
        self.events.append(("press", key))

    def release(self, key):
        self.events.append(("release", key))

    def type(self, text):
        self.typed.append(text)


class ReceiverTests(unittest.TestCase):
    def test_wire_packet_round_trip_is_16_bytes(self):
        state = PadState(65535, -32768, 32767, -1, 1, 255, 7, 0x2001, 0x1234)
        packet = state.pack()
        self.assertEqual(struct.calcsize(PACKET_FORMAT), 16)
        self.assertEqual(PACKET_SIZE, 16)
        self.assertEqual(PadState.unpack(packet), state)

    def test_watchdog_clears_all_controls_after_200ms(self):
        now = [10.0]
        gamepad = FakeGamepad()
        pipeline = ControllerPipeline(gamepad, clock=lambda: now[0])
        pressed = PadState(12, -100, 200, 300, -400, 255, 128, 0x3FFF, 0)
        self.assertTrue(pipeline.receive(pressed.pack(), "UDP"))
        self.assertEqual(gamepad.axes, (-100, 200, 300, -400))
        self.assertEqual(gamepad.triggers, (255, 128))
        self.assertTrue(gamepad.buttons)

        self.assertFalse(pipeline.check_watchdog(now=10.199))
        self.assertTrue(pipeline.check_watchdog(now=10.201))
        self.assertEqual(gamepad.axes, (0, 0, 0, 0))
        self.assertEqual(gamepad.triggers, (0, 0))
        self.assertFalse(gamepad.buttons)

    def test_out_of_order_sequence_is_rejected_with_wraparound(self):
        gamepad = FakeGamepad()
        pipeline = ControllerPipeline(gamepad)
        self.assertTrue(pipeline.receive(PadState(65535, 1, 2, 3, 4, 0, 0, 0, 0).pack(), "UDP"))
        self.assertTrue(pipeline.receive(PadState(0, 5, 6, 7, 8, 0, 0, 0, 0).pack(), "UDP"))
        self.assertFalse(pipeline.receive(PadState(65534, 9, 9, 9, 9, 0, 0, 0, 0).pack(), "UDP"))
        self.assertEqual(gamepad.axes, (5, 6, 7, 8))

    def test_new_sender_sequence_is_accepted_after_watchdog_timeout(self):
        now = [1.0]
        gamepad = FakeGamepad()
        pipeline = ControllerPipeline(gamepad, clock=lambda: now[0])
        self.assertTrue(pipeline.receive(PadState(30000, 50, 0, 0, 0, 0, 0, 0, 0).pack(), "UDP"))
        now[0] += 0.201
        self.assertTrue(pipeline.receive(PadState(0, 100, 0, 0, 0, 0, 0, 0, 0).pack(), "UDP"))
        self.assertEqual(gamepad.axes[0], 100)

    def test_reset_flag_applies_neutral_state_immediately(self):
        gamepad = FakeGamepad()
        pipeline = ControllerPipeline(gamepad)
        active = PadState(1, 100, -100, 50, -50, 180, 90, 0x3FFF, 0)
        reset = PadState(2, 100, -100, 50, -50, 180, 90, 0x3FFF, 1)
        self.assertTrue(pipeline.receive(active.pack(), "TCP"))
        self.assertTrue(pipeline.receive(reset.pack(), "TCP"))
        self.assertEqual(gamepad.axes, (0, 0, 0, 0))
        self.assertEqual(gamepad.triggers, (0, 0))
        self.assertFalse(gamepad.buttons)

    def test_laptop_touchpad_moves_right_stick_then_returns_to_phone_state(self):
        now = [5.0]
        gamepad = FakeGamepad()
        pipeline = ControllerPipeline(gamepad, clock=lambda: now[0])
        phone_state = PadState(1, 10, 20, 100, 200, 0, 0, 0, 0)
        self.assertTrue(pipeline.receive(phone_state.pack(), "UDP"))

        pipeline.set_mouse_delta(4, -2)
        self.assertEqual(gamepad.axes, (10, 20, 9600, 4800))

        self.assertTrue(pipeline.check_watchdog(now=5.121))
        self.assertEqual(gamepad.axes, (10, 20, 100, 200))

    def test_phone_mouse_mode_moves_cursor_and_handles_both_clicks(self):
        gamepad = FakeGamepad()
        mouse = FakeMouseController()
        pipeline = ControllerPipeline(
            gamepad,
            mouse_controller=mouse,
            mouse_buttons=FakeMouseButtons,
        )
        mouse_state = PadState(
            1, 12, -7, 0, 0, 0, 0, MOUSE_LEFT_BUTTON | MOUSE_RIGHT_BUTTON, MOUSE_MODE_FLAG
        )
        self.assertTrue(pipeline.receive(mouse_state.pack(), "UDP"))
        self.assertEqual(mouse.moves, [(12, -7)])
        self.assertEqual(mouse.buttons, {"left", "right"})
        self.assertEqual(gamepad.axes, (0, 0, 0, 0))

        left_released = PadState(2, 0, 0, 0, 0, 0, 0, MOUSE_RIGHT_BUTTON, MOUSE_MODE_FLAG)
        self.assertTrue(pipeline.receive(left_released.pack(), "UDP"))
        self.assertEqual(mouse.buttons, {"right"})

        gamepad_state = PadState(3, 10, 20, 30, 40, 0, 0, 0, 0)
        self.assertTrue(pipeline.receive(gamepad_state.pack(), "UDP"))
        self.assertFalse(mouse.buttons)
        self.assertEqual(gamepad.axes, (10, 20, 30, 40))

    def test_phone_touchpad_click_events_generate_left_right_and_double_clicks(self):
        mouse = FakeMouseController()
        pipeline = ControllerPipeline(
            FakeGamepad(),
            mouse_controller=mouse,
            mouse_buttons=FakeMouseButtons,
        )
        for sequence, click, button, count in (
            (1, 1, "left", 1),
            (2, 2, "right", 1),
            (3, 3, "left", 2),
            (4, 4, "right", 2),
        ):
            flags = MOUSE_MODE_FLAG | MOUSE_CLICK_FLAG | (click << MOUSE_CLICK_SHIFT)
            self.assertTrue(
                pipeline.receive(
                    PadState(sequence, 0, 0, 0, 0, 0, 0, 0, flags).pack(),
                    "UDP",
                )
            )
        self.assertEqual(
            mouse.clicks,
            [("left", 1), ("right", 1), ("left", 2), ("right", 2)],
        )

    def test_phone_touchpad_scroll_pinch_and_three_finger_shortcuts(self):
        mouse = FakeMouseController()
        pipeline = ControllerPipeline(
            FakeGamepad(),
            mouse_controller=mouse,
            mouse_buttons=FakeMouseButtons,
            keyboard_controller=FakeKeyboardController(),
            keyboard_keys=FakeKeyboardKeys,
        )
        scroll = PadState(1, -2, 3, 0, 0, 0, 0, 0, MOUSE_MODE_FLAG | MOUSE_SCROLL_FLAG)
        zoom = PadState(2, 0, 4, 0, 0, 0, 0, 0, MOUSE_MODE_FLAG | MOUSE_ZOOM_FLAG)
        self.assertTrue(pipeline.receive(scroll.pack(), "UDP"))
        self.assertTrue(pipeline.receive(zoom.pack(), "UDP"))
        self.assertEqual(mouse.scrolls, [(-2, 3)])
        self.assertEqual(mouse.zooms, [4])

        for sequence, shortcut, expected in (
            (3, 1, ("alt", "shift", "tab")),
            (4, 2, ("alt", "tab")),
            (5, 3, ("cmd", "tab")),
            (6, 4, ("cmd", "d")),
            (7, 5, ("cmd", "s")),
        ):
            flags = MOUSE_MODE_FLAG | MOUSE_SHORTCUT_FLAG | (shortcut << MOUSE_SHORTCUT_SHIFT)
            self.assertTrue(
                pipeline.receive(
                    PadState(sequence, 0, 0, 0, 0, 0, 0, 0, flags).pack(),
                    "UDP",
                )
            )
            self.assertEqual(mouse.shortcuts[-1], expected)

    def test_phone_mouse_button_is_released_by_watchdog(self):
        now = [2.0]
        gamepad = FakeGamepad()
        mouse = FakeMouseController()
        pipeline = ControllerPipeline(
            gamepad,
            clock=lambda: now[0],
            mouse_controller=mouse,
            mouse_buttons=FakeMouseButtons,
        )
        pressed = PadState(1, 0, 0, 0, 0, 0, 0, MOUSE_LEFT_BUTTON, MOUSE_MODE_FLAG)
        self.assertTrue(pipeline.receive(pressed.pack(), "UDP"))
        self.assertEqual(mouse.buttons, {"left"})
        self.assertTrue(pipeline.check_watchdog(now=2.201))
        self.assertFalse(mouse.buttons)

    def test_blocking_mouse_injection_does_not_block_joystick_packets(self):
        class BlockingMouseController(FakeMouseController):
            def __init__(self):
                super().__init__()
                self.started = threading.Event()
                self.release = threading.Event()

            def move(self, dx, dy):
                self.started.set()
                self.release.wait()
                super().move(dx, dy)

        underlying_mouse = BlockingMouseController()
        mouse = AsyncMouseController(underlying_mouse)
        gamepad = FakeGamepad()
        receiver = MultiDeviceReceiver(
            gamepad_factory=lambda: gamepad,
            mouse_controller=mouse,
            mouse_buttons=FakeMouseButtons,
        )
        mouse_packet = PadState(
            1, 12, -7, 0, 0, 0, 0, 0, MOUSE_MODE_FLAG
        ).pack()
        joystick_packet = PadState(2, 123, -45, 0, 0, 0, 0, 0, 0).pack()

        try:
            receive_done = threading.Event()
            receive_thread = threading.Thread(
                target=lambda: (
                    receiver.receive(mouse_packet, "UDP", ("UDP", "phone"), "phone"),
                    receive_done.set(),
                ),
                daemon=True,
            )
            receive_thread.start()
            self.assertTrue(underlying_mouse.started.wait(1.0))
            self.assertTrue(
                receive_done.wait(1.0),
                "mouse injection blocked the receiver's packet path",
            )

            self.assertTrue(
                receiver.receive(joystick_packet, "UDP", ("UDP", "phone"), "phone")
            )
            self.assertEqual(gamepad.axes[:2], (123, -45))
        finally:
            underlying_mouse.release.set()
            receiver.close()

    def test_phone_keyboard_sends_typed_characters_and_special_keys(self):
        now = [3.0]
        gamepad = FakeGamepad()
        keyboard = FakeKeyboardController()
        pipeline = ControllerPipeline(
            gamepad,
            clock=lambda: now[0],
            keyboard_controller=keyboard,
            keyboard_keys=FakeKeyboardKeys,
        )

        def keyboard_packet(sequence, codepoint):
            low = codepoint & 0xFFFF
            high = (codepoint >> 16) & 0xFFFF
            low = low - 0x10000 if low >= 0x8000 else low
            high = high - 0x10000 if high >= 0x8000 else high
            return PadState(
                sequence,
                low,
                high,
                0,
                0,
                0,
                0,
                0,
                KEYBOARD_MODE_FLAG | KEYBOARD_EVENT_FLAG,
            )

        for sequence, codepoint in ((1, ord("a")), (2, ord("!")), (3, 8), (4, 13)):
            self.assertTrue(pipeline.receive(keyboard_packet(sequence, codepoint).pack(), "UDP"))

        self.assertEqual(keyboard.typed, ["a", "!"])
        self.assertEqual(
            keyboard.events,
            [
                ("press", "backspace"),
                ("release", "backspace"),
                ("press", "enter"),
                ("release", "enter"),
            ],
        )
        self.assertEqual(gamepad.axes, (0, 0, 0, 0))
        self.assertTrue(pipeline.keyboard_mode)

        self.assertTrue(pipeline.check_watchdog(now=3.201))
        self.assertFalse(pipeline.keyboard_mode)
        gamepad_state = PadState(5, 120, -40, 0, 0, 0, 0, 0, 0)
        self.assertTrue(pipeline.receive(gamepad_state.pack(), "UDP"))
        self.assertEqual(gamepad.axes[:2], (120, -40))

    def test_multiple_clients_get_independent_virtual_gamepad_state(self):
        gamepads = []

        def create_gamepad():
            gamepad = FakeGamepad()
            gamepads.append(gamepad)
            return gamepad

        receiver = MultiDeviceReceiver(
            gamepad_factory=create_gamepad,
            button_constants=FakeGamepad,
        )
        self.assertTrue(
            receiver.receive(
                PadState(500, 100, 0, 0, 0, 0, 0, 0, 0).pack(),
                "UDP",
                ("UDP", "192.168.1.10"),
                "phone one",
            )
        )
        self.assertTrue(
            receiver.receive(
                PadState(1, -200, 0, 0, 0, 0, 0, 0, 0).pack(),
                "UDP",
                ("UDP", "192.168.1.11"),
                "phone two",
            )
        )

        self.assertEqual(len(gamepads), 2)
        self.assertEqual(gamepads[0].axes[0], 100)
        self.assertEqual(gamepads[1].axes[0], -200)
        self.assertEqual(
            {session.player_slot for session in receiver.sessions.values()},
            {1, 2},
        )
        receiver.set_mouse_delta(1, 1)
        self.assertEqual(gamepads[0].axes[2:], (0, 0))
        self.assertEqual(gamepads[1].axes[2:], (0, 0))

    def test_four_phone_limit_and_disconnected_slot_reuse(self):
        now = [10.0]
        gamepads = []

        def create_gamepad():
            gamepad = FakeGamepad()
            gamepads.append(gamepad)
            return gamepad

        receiver = MultiDeviceReceiver(
            gamepad_factory=create_gamepad,
            button_constants=FakeGamepad,
            clock=lambda: now[0],
        )
        for index in range(MAX_DEVICES):
            self.assertTrue(
                receiver.receive(
                    PadState(1, index + 10, 0, 0, 0, 0, 0, 0, 0).pack(),
                    "UDP",
                    ("UDP", f"192.168.1.{index + 10}"),
                    f"phone {index + 1}",
                )
            )

        overflow_client = ("UDP", "192.168.1.99")
        self.assertFalse(
            receiver.receive(
                PadState(1, 99, 0, 0, 0, 0, 0, 0, 0).pack(),
                "UDP",
                overflow_client,
                "fifth phone",
            )
        )
        self.assertEqual(len(receiver.sessions), MAX_DEVICES)
        self.assertEqual(len(gamepads), MAX_DEVICES)

        receiver.check_watchdogs(now=12.01)
        self.assertEqual(len(receiver.sessions), 0)
        self.assertTrue(all(gamepad.axes == (0, 0, 0, 0) for gamepad in gamepads))
        self.assertTrue(
            receiver.receive(
                PadState(1, 99, 0, 0, 0, 0, 0, 0, 0).pack(),
                "UDP",
                overflow_client,
                "reconnected phone",
            )
        )
        self.assertEqual(len(receiver.sessions), 1)

    def test_udp_listener_assigns_sender_ip_as_device_identity(self):
        packet = PadState(1, 123, -45, 0, 0, 0, 0, 0, 0).pack()
        received = threading.Event()
        stop = threading.Event()
        captured = {}

        class CaptureReceiver:
            def receive(self, payload, transport, client_id, label):
                captured.update(
                    payload=payload,
                    transport=transport,
                    client_id=client_id,
                    label=label,
                )
                received.set()
                return True

        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as probe:
            probe.bind(("127.0.0.1", 0))
            port = probe.getsockname()[1]

        listener = threading.Thread(
            target=udp_listener,
            args=(CaptureReceiver(), "127.0.0.1", port, stop),
            daemon=True,
        )
        listener.start()
        try:
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sender:
                deadline = time.monotonic() + 1.0
                while not received.is_set() and time.monotonic() < deadline:
                    sender.sendto(packet, ("127.0.0.1", port))
                    received.wait(0.02)
            self.assertTrue(received.wait(1.0), "UDP listener did not deliver a packet")
        finally:
            stop.set()
            listener.join(timeout=1.0)

        self.assertEqual(captured["payload"], packet)
        self.assertEqual(captured["transport"], "UDP")
        self.assertEqual(captured["client_id"], ("UDP", "127.0.0.1"))
        self.assertEqual(captured["label"], "UDP 127.0.0.1")

    def test_udp_listener_continues_after_mouse_injection_os_error(self):
        class FailOnceMouseController(FakeMouseController):
            def __init__(self):
                super().__init__()
                self.failed = threading.Event()
                self.fail_next_move = True

            def move(self, dx, dy):
                if self.fail_next_move:
                    self.fail_next_move = False
                    self.failed.set()
                    raise OSError("simulated mouse injection failure")
                super().move(dx, dy)

        gamepads = []
        mouse = FailOnceMouseController()

        def create_gamepad():
            gamepad = FakeGamepad()
            gamepads.append(gamepad)
            return gamepad

        receiver = MultiDeviceReceiver(
            gamepad_factory=create_gamepad,
            mouse_controller=mouse,
            mouse_buttons=FakeMouseButtons,
        )
        stop = threading.Event()

        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as probe:
            probe.bind(("127.0.0.1", 0))
            port = probe.getsockname()[1]

        listener = threading.Thread(
            target=udp_listener,
            args=(receiver, "127.0.0.1", port, stop),
            daemon=True,
        )
        listener.start()
        try:
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sender:
                sender.sendto(
                    PadState(1, 4, 5, 0, 0, 0, 0, 0, MOUSE_MODE_FLAG).pack(),
                    ("127.0.0.1", port),
                )
                self.assertTrue(mouse.failed.wait(1.0), "mouse injection was not attempted")

                joystick_packet = PadState(2, 123, -45, 0, 0, 0, 0, 0, 0).pack()
                deadline = time.monotonic() + 1.0
                while receiver.valid_count == 0 and time.monotonic() < deadline:
                    sender.sendto(joystick_packet, ("127.0.0.1", port))
                    time.sleep(0.01)

            self.assertEqual(receiver.valid_count, 1)
            self.assertEqual(gamepads[0].axes[:2], (123, -45))
            self.assertTrue(listener.is_alive())
        finally:
            stop.set()
            listener.join(timeout=1.0)
            receiver.close()


if __name__ == "__main__":
    unittest.main()
