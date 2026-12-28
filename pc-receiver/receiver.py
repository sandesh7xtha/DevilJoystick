import argparse
import itertools
import queue
import socket
import struct
import threading
import time
from dataclasses import dataclass
from typing import Hashable, Optional

PACKET_FORMAT = "<HhhhhBBHH"
PACKET_SIZE = struct.calcsize(PACKET_FORMAT)
WATCHDOG_SECONDS = 0.2
DEVICE_SESSION_TIMEOUT_SECONDS = 2.0
MAX_DEVICES = 4
MOUSE_OVERRIDE_SECONDS = 0.12
MOUSE_AXIS_PER_PIXEL = 2400
MOUSE_MODE_FLAG = 1 << 1
MOUSE_SCROLL_FLAG = 1 << 2
MOUSE_ZOOM_FLAG = 1 << 3
MOUSE_SHORTCUT_FLAG = 1 << 4
MOUSE_CLICK_FLAG = 1 << 5
KEYBOARD_EVENT_FLAG = 1 << 6
KEYBOARD_MODE_FLAG = 1 << 7
MOUSE_SHORTCUT_SHIFT = 8
MOUSE_CLICK_SHIFT = 12
MOUSE_LEFT_BUTTON = 1 << 14
MOUSE_RIGHT_BUTTON = 1 << 15

if PACKET_SIZE != 16:
    raise RuntimeError(f"Unexpected protocol size: {PACKET_SIZE}")

BUTTONS = (
    (0, "XUSB_GAMEPAD_A"),
    (1, "XUSB_GAMEPAD_B"),
    (2, "XUSB_GAMEPAD_X"),
    (3, "XUSB_GAMEPAD_Y"),
    (4, "XUSB_GAMEPAD_LEFT_SHOULDER"),
    (5, "XUSB_GAMEPAD_RIGHT_SHOULDER"),
    (6, "XUSB_GAMEPAD_BACK"),
    (7, "XUSB_GAMEPAD_START"),
    (8, "XUSB_GAMEPAD_LEFT_THUMB"),
    (9, "XUSB_GAMEPAD_RIGHT_THUMB"),
    (10, "XUSB_GAMEPAD_DPAD_UP"),
    (11, "XUSB_GAMEPAD_DPAD_DOWN"),
    (12, "XUSB_GAMEPAD_DPAD_LEFT"),
    (13, "XUSB_GAMEPAD_DPAD_RIGHT"),
)
TCP_CONNECTION_IDS = itertools.count(1)


@dataclass(frozen=True)
class PadState:
    seq: int
    lx: int
    ly: int
    rx: int
    ry: int
    lt: int
    rt: int
    buttons: int
    flags: int

    @classmethod
    def unpack(cls, packet: bytes) -> "PadState":
        if len(packet) != PACKET_SIZE:
            raise ValueError(f"Expected {PACKET_SIZE} bytes, got {len(packet)}")
        return cls(*struct.unpack(PACKET_FORMAT, packet))

    def pack(self) -> bytes:
        return struct.pack(
            PACKET_FORMAT,
            self.seq,
            self.lx,
            self.ly,
            self.rx,
            self.ry,
            self.lt,
            self.rt,
            self.buttons,
            self.flags,
        )


def is_newer_sequence(candidate: int, previous: int) -> bool:
    delta = (candidate - previous) & 0xFFFF
    return 0 < delta < 0x8000


class AsyncMouseController:
    def __init__(self, controller, keyboard_controller=None, keyboard_keys=None):
        self.controller = controller
        self.keyboard_controller = keyboard_controller
        self.keyboard_keys = keyboard_keys
        self.commands = queue.SimpleQueue()
        self.worker = threading.Thread(target=self._run, daemon=True)
        self.worker.start()

    def move(self, dx: int, dy: int) -> None:
        self.commands.put(("move", (dx, dy)))

    def press(self, button) -> None:
        self.commands.put(("press", (button,)))

    def release(self, button) -> None:
        self.commands.put(("release", (button,)))

    def click(self, button, count: int) -> None:
        self.commands.put(("click", (button, count)))

    def scroll(self, dx: int, dy: int) -> None:
        self.commands.put(("scroll", (dx, dy)))

    def zoom(self, amount: int) -> None:
        self.commands.put(("zoom", (amount,)))

    def shortcut(self, keys) -> None:
        self.commands.put(("shortcut", (keys,)))

    def _run(self) -> None:
        while True:
            action, arguments = self.commands.get()
            try:
                if action == "move":
                    self.controller.move(*arguments)
                elif action == "press":
                    self.controller.press(*arguments)
                elif action == "release":
                    self.controller.release(*arguments)
                elif action == "click":
                    button, count = arguments
                    for _ in range(count):
                        self.controller.press(button)
                        self.controller.release(button)
                elif action == "scroll":
                    self.controller.scroll(*arguments)
                elif action == "zoom":
                    if self.keyboard_controller is None or self.keyboard_keys is None:
                        raise RuntimeError("Pinch zoom requires a keyboard controller")
                    self.keyboard_controller.press(self.keyboard_keys.ctrl)
                    try:
                        self.controller.scroll(0, arguments[0])
                    finally:
                        self.keyboard_controller.release(self.keyboard_keys.ctrl)
                elif action == "shortcut":
                    if self.keyboard_controller is None:
                        raise RuntimeError("Mouse shortcuts require a keyboard controller")
                    keys = arguments[0]
                    pressed = []
                    try:
                        for key in keys:
                            self.keyboard_controller.press(key)
                            pressed.append(key)
                    finally:
                        for key in reversed(pressed):
                            self.keyboard_controller.release(key)
            except (OSError, RuntimeError) as error:
                print(f"Mouse injection failed: {error}")


class ControllerPipeline:
    def __init__(
        self,
        gamepad,
        clock=time.monotonic,
        button_constants=None,
        mouse_controller=None,
        mouse_buttons=None,
        keyboard_controller=None,
        keyboard_keys=None,
    ):
        self.gamepad = gamepad
        self.clock = clock
        self.button_constants = button_constants or gamepad
        self.mouse_controller = mouse_controller
        self.mouse_buttons = mouse_buttons
        self.keyboard_controller = keyboard_controller
        self.keyboard_keys = keyboard_keys
        self.lock = threading.Lock()
        self.last_seq: Optional[int] = None
        self.last_valid_at: Optional[float] = None
        self.active_transport = "none"
        self.stale_count = 0
        self.valid_count = 0
        self.watchdog_expired = False
        self.current_state = PadState(0, 0, 0, 0, 0, 0, 0, 0, 0)
        self.mouse_axes: Optional[tuple[int, int]] = None
        self.mouse_active_until = 0.0
        self.mouse_mode = False
        self.keyboard_mode = False
        self.mouse_left_down = False
        self.mouse_right_down = False

    def receive(self, packet: bytes, transport: str) -> bool:
        state = PadState.unpack(packet)
        received_at = self.clock()
        with self.lock:
            if self.last_seq is not None and not is_newer_sequence(state.seq, self.last_seq):
                session_expired = (
                    self.last_valid_at is not None
                    and received_at - self.last_valid_at >= WATCHDOG_SECONDS
                )
                if not session_expired:
                    self.stale_count += 1
                    return False
            self.last_seq = state.seq
            self.last_valid_at = received_at
            self.active_transport = transport
            self.valid_count += 1
            self.watchdog_expired = False
            if state.flags & 1:
                state = PadState(state.seq, 0, 0, 0, 0, 0, 0, 0, 0)
                self.mouse_axes = None
                self.mouse_active_until = 0.0
            if state.flags & KEYBOARD_MODE_FLAG:
                if self.mouse_mode:
                    self._leave_mouse_mode()
                if not self.keyboard_mode:
                    self.keyboard_mode = True
                    self.current_state = PadState(
                        state.seq, 0, 0, 0, 0, 0, 0, 0, 0
                    )
                    self._apply(self.current_state)
                if state.flags & KEYBOARD_EVENT_FLAG:
                    codepoint = (state.lx & 0xFFFF) | ((state.ly & 0xFFFF) << 16)
                    self._send_keyboard_event(codepoint)
                return True
            self.keyboard_mode = False
            if state.flags & MOUSE_MODE_FLAG:
                self._enter_mouse_mode(state.seq)
                self._apply_mouse_state(state)
                return True
            if self.mouse_mode:
                self._leave_mouse_mode()
            self.current_state = state
            self._apply_effective(received_at)
            return True

    def check_watchdog(self, now: Optional[float] = None) -> bool:
        timestamp = self.clock() if now is None else now
        with self.lock:
            mouse_expired = self.mouse_axes is not None and timestamp >= self.mouse_active_until
            if mouse_expired:
                self.mouse_axes = None
                self.mouse_active_until = 0.0
                self._apply_effective(timestamp)
            if (
                self.last_valid_at is None
                or timestamp - self.last_valid_at < WATCHDOG_SECONDS
                or self.watchdog_expired
            ):
                return mouse_expired
            self.watchdog_expired = True
            if self.keyboard_mode:
                self.keyboard_mode = False
                self.current_state = PadState(
                    self.current_state.seq, 0, 0, 0, 0, 0, 0, 0, 0
                )
                self._apply_effective(timestamp)
                return True
            if self.mouse_mode:
                self._leave_mouse_mode()
                self.current_state = PadState(
                    self.current_state.seq, 0, 0, 0, 0, 0, 0, 0, 0
                )
                self._apply_effective(timestamp)
                return True
            if self.current_state == PadState(0, 0, 0, 0, 0, 0, 0, 0, 0):
                return mouse_expired
            self.current_state = PadState(
                self.current_state.seq, 0, 0, 0, 0, 0, 0, 0, 0
            )
            self._apply_effective(timestamp)
            return True

    def set_mouse_delta(self, dx: int, dy: int) -> None:
        if self.mouse_mode or (dx == 0 and dy == 0):
            return
        with self.lock:
            self.mouse_axes = (
                self._scale_mouse_delta(dx),
                self._scale_mouse_delta(-dy),
            )
            self.mouse_active_until = self.clock() + MOUSE_OVERRIDE_SECONDS
            self._apply_effective(self.clock())

    @staticmethod
    def _scale_mouse_delta(delta: int) -> int:
        return max(-32768, min(32767, delta * MOUSE_AXIS_PER_PIXEL))

    def _apply_effective(self, now: float) -> None:
        state = self.current_state
        if self.mouse_axes is not None and now < self.mouse_active_until:
            state = PadState(
                state.seq,
                state.lx,
                state.ly,
                self.mouse_axes[0],
                self.mouse_axes[1],
                state.lt,
                state.rt,
                state.buttons,
                state.flags,
            )
        self._apply(state)

    def _enter_mouse_mode(self, sequence: int) -> None:
        if not self.mouse_mode:
            self.mouse_mode = True
            self.mouse_axes = None
            self.mouse_active_until = 0.0
            self.current_state = PadState(sequence, 0, 0, 0, 0, 0, 0, 0, 0)
            self._apply(self.current_state)

    def _leave_mouse_mode(self) -> None:
        self.mouse_mode = False
        if self.mouse_controller is not None and self.mouse_buttons is not None:
            self._set_mouse_button(left=True, pressed=False)
            self._set_mouse_button(left=False, pressed=False)

    def _apply_mouse_state(self, state: PadState) -> None:
        if self.mouse_controller is None or self.mouse_buttons is None:
            raise RuntimeError("Mouse mode requires a mouse controller")
        if state.flags & MOUSE_SCROLL_FLAG:
            self.mouse_controller.scroll(state.lx, state.ly)
        elif state.flags & MOUSE_ZOOM_FLAG:
            self.mouse_controller.zoom(state.ly)
        elif state.lx != 0 or state.ly != 0:
            self.mouse_controller.move(state.lx, state.ly)
        self._set_mouse_button(
            left=True,
            pressed=bool(state.buttons & MOUSE_LEFT_BUTTON),
        )
        self._set_mouse_button(
            left=False,
            pressed=bool(state.buttons & MOUSE_RIGHT_BUTTON),
        )
        if state.flags & MOUSE_CLICK_FLAG:
            click = (state.flags >> MOUSE_CLICK_SHIFT) & 0xF
            if click in (1, 2, 3, 4):
                button = self.mouse_buttons.left if click in (1, 3) else self.mouse_buttons.right
                self.mouse_controller.click(button, 2 if click in (3, 4) else 1)
        if state.flags & MOUSE_SHORTCUT_FLAG:
            self._send_mouse_shortcut((state.flags >> MOUSE_SHORTCUT_SHIFT) & 0xF)

    def _send_mouse_shortcut(self, shortcut: int) -> None:
        if self.keyboard_controller is None or self.keyboard_keys is None:
            raise RuntimeError("Mouse shortcuts require a keyboard controller")
        key = self.keyboard_keys
        shortcuts = {
            1: (key.alt, key.shift, key.tab),
            2: (key.alt, key.tab),
            3: (key.cmd, key.tab),
            4: (key.cmd, "d"),
            5: (key.cmd, "s"),
        }
        keys = shortcuts.get(shortcut)
        if keys is not None:
            self.mouse_controller.shortcut(keys)

    def _send_keyboard_event(self, codepoint: int) -> None:
        if self.keyboard_controller is None or self.keyboard_keys is None:
            raise RuntimeError("Keyboard mode requires a keyboard controller")
        key = {
            8: self.keyboard_keys.backspace,
            9: self.keyboard_keys.tab,
            13: self.keyboard_keys.enter,
            27: self.keyboard_keys.esc,
            127: self.keyboard_keys.delete,
        }.get(codepoint)
        if key is not None:
            self.keyboard_controller.press(key)
            self.keyboard_controller.release(key)
        elif 32 <= codepoint <= 0x10FFFF and not 0xD800 <= codepoint <= 0xDFFF:
            self.keyboard_controller.type(chr(codepoint))

    def _set_mouse_button(self, left: bool, pressed: bool) -> None:
        previous = self.mouse_left_down if left else self.mouse_right_down
        if previous == pressed:
            return
        if self.mouse_controller is None or self.mouse_buttons is None:
            raise RuntimeError("Mouse mode requires a mouse controller")
        button = self.mouse_buttons.left if left else self.mouse_buttons.right
        if pressed:
            self.mouse_controller.press(button)
        else:
            self.mouse_controller.release(button)
        if left:
            self.mouse_left_down = pressed
        else:
            self.mouse_right_down = pressed

    def _apply(self, state: PadState) -> None:
        gamepad = self.gamepad
        gamepad.left_joystick(x_value=state.lx, y_value=state.ly)
        gamepad.right_joystick(x_value=state.rx, y_value=state.ry)
        gamepad.left_trigger(value=state.lt)
        gamepad.right_trigger(value=state.rt)
        for bit, button_name in BUTTONS:
            button = getattr(self.button_constants, button_name)
            if state.buttons & (1 << bit):
                gamepad.press_button(button=button)
            else:
                gamepad.release_button(button=button)
        gamepad.update()


@dataclass
class DeviceSession:
    client_id: Hashable
    label: str
    player_slot: int
    pipeline: ControllerPipeline
    last_packet_at: float


class MultiDeviceReceiver:
    def __init__(
        self,
        gamepad_factory,
        button_constants=None,
        clock=time.monotonic,
        max_devices: int = MAX_DEVICES,
        session_timeout: float = DEVICE_SESSION_TIMEOUT_SECONDS,
        mouse_controller=None,
        mouse_buttons=None,
        keyboard_controller=None,
        keyboard_keys=None,
    ):
        if not 1 <= max_devices <= MAX_DEVICES:
            raise ValueError(f"max_devices must be between 1 and {MAX_DEVICES}")
        if session_timeout <= WATCHDOG_SECONDS:
            raise ValueError("session_timeout must be longer than the watchdog timeout")
        self.gamepad_factory = gamepad_factory
        self.button_constants = button_constants
        self.clock = clock
        self.max_devices = max_devices
        self.session_timeout = session_timeout
        self.mouse_controller = mouse_controller
        self.mouse_buttons = mouse_buttons
        self.keyboard_controller = keyboard_controller
        self.keyboard_keys = keyboard_keys
        self.lock = threading.Lock()
        self.sessions: dict[Hashable, DeviceSession] = {}
        self.valid_count = 0
        self.stale_count = 0
        self.full_rejections = 0
        self.active_transport = "none"

    def receive(
        self,
        packet: bytes,
        transport: str,
        client_id: Hashable,
        label: str,
    ) -> bool:
        PadState.unpack(packet)
        received_at = self.clock()
        with self.lock:
            self._expire_sessions(received_at)
            session = self.sessions.get(client_id)
            if session is None:
                used_slots = {active.player_slot for active in self.sessions.values()}
                player_slot = next(
                    (slot for slot in range(1, self.max_devices + 1) if slot not in used_slots),
                    None,
                )
                if player_slot is None:
                    self.full_rejections += 1
                    return False
                try:
                    gamepad = self.gamepad_factory()
                except (OSError, RuntimeError) as error:
                    print(f"Could not create controller for {label}: {error}")
                    return False
                pipeline = ControllerPipeline(
                    gamepad,
                    clock=self.clock,
                    button_constants=self.button_constants or gamepad,
                    mouse_controller=self.mouse_controller,
                    mouse_buttons=self.mouse_buttons,
                    keyboard_controller=self.keyboard_controller,
                    keyboard_keys=self.keyboard_keys,
                )
                session = DeviceSession(
                    client_id, label, player_slot, pipeline, received_at
                )
                self.sessions[client_id] = session
                print(f"Player {player_slot}/{self.max_devices} connected: {label}")

            if not session.pipeline.receive(packet, transport):
                self.stale_count += 1
                return False
            session.last_packet_at = received_at
            self.active_transport = transport
            self.valid_count += 1
            return True

    def check_watchdogs(self, now: Optional[float] = None) -> None:
        timestamp = self.clock() if now is None else now
        with self.lock:
            self._expire_sessions(timestamp)

    def _expire_sessions(self, timestamp: float) -> None:
        expired = []
        for client_id, session in self.sessions.items():
            session.pipeline.check_watchdog(timestamp)
            if timestamp - session.last_packet_at >= self.session_timeout:
                expired.append(client_id)
        for client_id in expired:
            self._remove_session(client_id)

    def disconnect(self, client_id: Hashable) -> None:
        with self.lock:
            self._remove_session(client_id)

    def _remove_session(self, client_id: Hashable) -> None:
        session = self.sessions.pop(client_id, None)
        if session is None:
            return
        last_valid_at = session.pipeline.last_valid_at
        if last_valid_at is not None:
            session.pipeline.check_watchdog(
                max(self.clock(), last_valid_at + WATCHDOG_SECONDS)
            )
        print(f"Player {session.player_slot} disconnected: {session.label}")

    def set_mouse_delta(self, dx: int, dy: int) -> None:
        if dx == 0 and dy == 0:
            return
        with self.lock:
            if len(self.sessions) == 1:
                session = next(iter(self.sessions.values()))
                session.pipeline.set_mouse_delta(dx, dy)

    def telemetry_snapshot(self):
        with self.lock:
            return (
                len(self.sessions),
                self.valid_count,
                self.stale_count,
                self.full_rejections,
                self.active_transport,
            )

    def close(self) -> None:
        with self.lock:
            for client_id in tuple(self.sessions):
                self._remove_session(client_id)


class LaptopTouchpadInput:
    def __init__(self, receiver: MultiDeviceReceiver):
        self.receiver = receiver
        self.previous_position: Optional[tuple[int, int]] = None

    def on_move(self, x: int, y: int) -> None:
        position = (int(x), int(y))
        previous = self.previous_position
        self.previous_position = position
        if previous is not None:
            self.receiver.set_mouse_delta(position[0] - previous[0], position[1] - previous[1])


def receive_exact(connection: socket.socket, size: int) -> Optional[bytes]:
    buffer = bytearray(size)
    view = memoryview(buffer)
    offset = 0
    while offset < size:
        received = connection.recv_into(view[offset:], size - offset)
        if received == 0:
            return None
        offset += received
    return bytes(buffer)


def handle_tcp_connection(
    connection: socket.socket,
    receiver: MultiDeviceReceiver,
    stop: threading.Event,
    client_id: Hashable,
    label: str,
) -> None:
    try:
        with connection:
            connection.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            while not stop.is_set():
                packet = receive_exact(connection, PACKET_SIZE)
                if packet is None:
                    break
                try:
                    receiver.receive(packet, "TCP", client_id, label)
                except (ValueError, struct.error) as error:
                    print(f"Rejected TCP packet from {label}: {error}")
                except (OSError, RuntimeError) as error:
                    print(f"Failed to process TCP packet from {label}: {error}")
    finally:
        receiver.disconnect(client_id)


def tcp_listener(receiver: MultiDeviceReceiver, host: str, port: int, stop: threading.Event) -> None:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as server:
        server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        server.bind((host, port))
        server.listen()
        server.settimeout(0.5)
        print(f"TCP listening on {host}:{port}")
        while not stop.is_set():
            try:
                connection, address = server.accept()
            except socket.timeout:
                continue
            connection_id = next(TCP_CONNECTION_IDS)
            client_id = ("TCP", connection_id)
            label = f"TCP {address[0]} connection {connection_id}"
            threading.Thread(
                target=handle_tcp_connection,
                args=(connection, receiver, stop, client_id, label),
                daemon=True,
            ).start()


def udp_listener(receiver: MultiDeviceReceiver, host: str, port: int, stop: threading.Event) -> None:
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as server:
        server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        server.bind((host, port))
        server.settimeout(0.5)
        print(f"UDP listening on {host}:{port}")
        while not stop.is_set():
            try:
                packet, address = server.recvfrom(2048)
            except socket.timeout:
                continue
            try:
                client_id = ("UDP", address[0])
                receiver.receive(packet, "UDP", client_id, f"UDP {address[0]}")
            except (ValueError, struct.error) as error:
                print(f"Rejected UDP packet from {address[0]}: {error}")
            except (OSError, RuntimeError) as error:
                print(f"Failed to process UDP packet from {address[0]}: {error}")


def discovery_listener(host: str, port: int, game_port: int, stop: threading.Event) -> None:
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as server:
        server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        server.bind((host, port))
        server.settimeout(0.5)
        print(f"Discovery listening on {host}:{port}")
        while not stop.is_set():
            try:
                payload, address = server.recvfrom(256)
            except socket.timeout:
                continue
            if payload == b"VGPD?":
                response = f"VGPD:{socket.gethostname()}:{game_port}".encode("utf-8")
                server.sendto(response, address)


def watchdog_loop(receiver: MultiDeviceReceiver, stop: threading.Event) -> None:
    while not stop.wait(0.025):
        receiver.check_watchdogs()


def telemetry_loop(receiver: MultiDeviceReceiver, stop: threading.Event) -> None:
    previous_count = 0
    while not stop.wait(1.0):
        devices, current_count, stale, full, transport = receiver.telemetry_snapshot()
        print(
            f"\rPlayers {devices}/{receiver.max_devices} | "
            f"{transport} {current_count - previous_count} PPS | "
            f"stale {stale} | full rejects {full}",
            end="",
            flush=True,
        )
        previous_count = current_count


def run(args) -> None:
    try:
        import vgamepad
    except ImportError as error:
        raise SystemExit("Install vgamepad and ViGEmBus; see README.md") from error
    try:
        from pynput import mouse
    except ImportError as error:
        raise SystemExit("Install pynput from requirements.txt to enable laptop touchpad input") from error
    try:
        from pynput import keyboard
    except ImportError as error:
        raise SystemExit("Install pynput from requirements.txt to enable phone keyboard input") from error
    keyboard_controller = keyboard.Controller()
    receiver = MultiDeviceReceiver(
        gamepad_factory=vgamepad.VX360Gamepad,
        button_constants=vgamepad.XUSB_BUTTON,
        mouse_controller=AsyncMouseController(
            mouse.Controller(),
            keyboard_controller=keyboard_controller,
            keyboard_keys=keyboard.Key,
        ),
        mouse_buttons=mouse.Button,
        keyboard_controller=keyboard_controller,
        keyboard_keys=keyboard.Key,
    )
    touchpad = LaptopTouchpadInput(receiver)
    mouse_listener = mouse.Listener(on_move=touchpad.on_move)
    mouse_listener.start()
    stop = threading.Event()
    threads = [
        threading.Thread(target=tcp_listener, args=(receiver, args.host, args.port, stop), daemon=True),
        threading.Thread(target=udp_listener, args=(receiver, args.udp_host, args.port, stop), daemon=True),
        threading.Thread(
            target=discovery_listener,
            args=(args.udp_host, args.discovery_port, args.port, stop),
            daemon=True,
        ),
        threading.Thread(target=watchdog_loop, args=(receiver, stop), daemon=True),
        threading.Thread(target=telemetry_loop, args=(receiver, stop), daemon=True),
    ]
    for thread in threads:
        thread.start()
    print("Press Ctrl+C to stop.")
    try:
        while True:
            time.sleep(1)
    except KeyboardInterrupt:
        stop.set()
        mouse_listener.stop()
        mouse_listener.join(timeout=1)
        for thread in threads:
            thread.join(timeout=1)
        receiver.close()


def main() -> None:
    parser = argparse.ArgumentParser(description="Android virtual gamepad receiver")
    parser.add_argument("--host", default="127.0.0.1", help="TCP bind address (default: loopback)")
    parser.add_argument("--udp-host", default="0.0.0.0", help="UDP bind address")
    parser.add_argument("--port", type=int, default=5005)
    parser.add_argument("--discovery-port", type=int, default=5006)
    run(parser.parse_args())


if __name__ == "__main__":
    main()
