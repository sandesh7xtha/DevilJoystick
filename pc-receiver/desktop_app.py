import ipaddress
import os
import queue
import socket
import subprocess
import sys
import threading
import tkinter as tk
from pathlib import Path
from tkinter import messagebox
from urllib.parse import urlencode

import qrcode
from PIL import Image, ImageTk

RECEIVER_SCRIPT = Path(__file__).with_name("receiver.py")
RECEIVER_EXE = Path(sys.executable).parent / "service" / "DevilJoystickService.exe"
DEFAULT_HOST = "192.168.137.1"
GAMEPAD_PORT = 5005


def build_setup_uri(ssid: str, password: str, host: str) -> str:
    if not ssid.strip():
        raise ValueError("Hotspot name cannot be blank.")
    try:
        ipaddress.IPv4Address(host)
    except ipaddress.AddressValueError as error:
        raise ValueError("Enter a valid receiver IPv4 address.") from error
    query = urlencode(
        {"ssid": ssid.strip(), "password": password, "host": host, "port": GAMEPAD_PORT}
    )
    return f"devilgamepad://setup?{query}"


class ReceiverDesktopApp:
    def __init__(self, root: tk.Tk):
        self.root = root
        root.title("Devil Joystick Receiver")
        root.geometry("720x640")
        root.minsize(480, 440)
        root.configure(bg="#10151f")
        root.protocol("WM_DELETE_WINDOW", self.close)
        root.bind("<Configure>", self._on_root_configure)

        self.ssid = tk.StringVar()
        self.password = tk.StringVar()
        self.host = tk.StringVar(value=DEFAULT_HOST)
        self.status = tk.StringVar(value="Ready")
        self.events = queue.Queue()
        self.log_lines = []
        self.process = None
        self.qr_photo = None
        self.qr_source_image = None
        self.closed = False
        self.host_start_pending = False

        self._build_ui()
        root.after(100, self._poll_events)

    def _build_ui(self):
        bg = "#10151f"
        panel = "#1b2431"
        text = "#f0f5fb"
        muted = "#a6b6c9"
        blue = "#65b5ff"

        scroll_area = tk.Frame(self.root, bg=bg)
        scroll_area.pack(fill="both", expand=True)
        self.canvas = tk.Canvas(scroll_area, bg=bg, highlightthickness=0)
        scrollbar = tk.Scrollbar(scroll_area, orient="vertical", command=self.canvas.yview)
        self.canvas.configure(yscrollcommand=scrollbar.set)
        scrollbar.pack(side="right", fill="y")
        self.canvas.pack(side="left", fill="both", expand=True)
        body = tk.Frame(self.canvas, bg=bg, padx=22, pady=18)
        self.body_window = self.canvas.create_window((0, 0), window=body, anchor="nw")
        body.bind("<Configure>", self._update_scroll_region)
        self.canvas.bind("<Configure>", self._resize_body_to_canvas)
        tk.Label(
            body, text="DEVIL JOYSTICK", bg=bg, fg=blue,
            font=("Segoe UI", 10, "bold"),
        ).pack(anchor="w")
        tk.Label(
            body, text="PC Receiver", bg=bg, fg=text,
            font=("Segoe UI", 23, "bold"),
        ).pack(anchor="w")
        tk.Label(
            body, textvariable=self.status, bg=bg, fg="#67d9a0",
            font=("Segoe UI", 10, "bold"),
        ).pack(anchor="w", pady=(3, 12))

        fields = tk.Frame(body, bg=panel, padx=16, pady=13)
        fields.pack(fill="x")
        for label, variable, mask in (
            ("Hotspot name (SSID)", self.ssid, ""),
            ("Hotspot password", self.password, "*"),
            ("Laptop IPv4 address", self.host, ""),
        ):
            tk.Label(
                fields, text=label, bg=panel, fg=text,
                font=("Segoe UI", 10, "bold"),
            ).pack(anchor="w", pady=(4, 3))
            tk.Entry(
                fields, textvariable=variable, show=mask, bg="#263343", fg=text,
                insertbackground=text, relief="flat", font=("Segoe UI", 11),
            ).pack(fill="x", ipady=6)

        actions = tk.Frame(body, bg=bg)
        actions.pack(fill="x", pady=(12, 8))
        self._button(actions, "Start host", self.start_hotspot).pack(
            side="left", fill="x", expand=True, padx=(0, 4)
        )
        self._button(actions, "Stop hotspot", self.stop_hotspot).pack(
            side="left", fill="x", expand=True, padx=(4, 0)
        )

        self._button(body, "Generate QR code", self.generate_qr, primary=True).pack(
            fill="x", pady=(0, 8)
        )
        self.qr_label = tk.Label(body, bg="white")
        self.qr_label.pack(anchor="center", pady=(0, 8))
        self._button(body, "Start receiver", self.start_receiver, primary=True).pack(
            fill="x", pady=(0, 6)
        )
        self._button(body, "Stop receiver", self.stop_receiver).pack(fill="x")

        tk.Label(
            body, text="Receiver log", bg=bg, fg=muted,
            font=("Segoe UI", 10, "bold"),
        ).pack(anchor="w", pady=(12, 4))
        self.log = tk.Text(
            body, height=4, bg=panel, fg=text, insertbackground=text,
            relief="flat", font=("Consolas", 9), wrap="word",
        )
        self.log.pack(fill="both", expand=True)
        self.log.configure(state="disabled")
        self._append_log(
            "Start host to start the saved hotspot, generate its pairing QR, and start the receiver."
        )

    @staticmethod
    def _button(parent, label, command, primary=False):
        return tk.Button(
            parent,
            text=label,
            command=command,
            bg="#65b5ff" if primary else "#1b2431",
            fg="#10151f" if primary else "#f0f5fb",
            activebackground="#91caff",
            activeforeground="#10151f",
            relief="flat",
            bd=0,
            font=("Segoe UI", 10, "bold"),
            padx=10,
            pady=8,
            cursor="hand2",
        )

    def _append_log(self, line):
        self.log_lines.append(str(line).rstrip())
        self.log_lines = self.log_lines[-300:]
        self.log.configure(state="normal")
        self.log.insert("end", str(line).rstrip() + "\n")
        self.log.see("end")
        self.log.configure(state="disabled")

    @staticmethod
    def qr_size_for_window(width, height):
        return max(140, min(230, width - 48, height - 410))

    def _on_root_configure(self, event):
        if event.widget is self.root:
            self._refresh_qr_image()

    def _update_scroll_region(self, _event=None):
        bounds = self.canvas.bbox("all")
        if bounds is not None:
            self.canvas.configure(scrollregion=bounds)

    def _resize_body_to_canvas(self, event):
        self.canvas.itemconfigure(self.body_window, width=event.width)

    def _refresh_qr_image(self):
        if self.qr_source_image is None:
            return
        size = self.qr_size_for_window(
            self.root.winfo_width(),
            self.root.winfo_height(),
        )
        image = self.qr_source_image.resize((size, size), Image.Resampling.NEAREST)
        self.qr_photo = ImageTk.PhotoImage(image)
        self.qr_label.configure(image=self.qr_photo)

    def generate_qr(self):
        try:
            payload = build_setup_uri(
                self.ssid.get(), self.password.get(), self.host.get().strip()
            )
        except ValueError as error:
            messagebox.showerror("Pairing details", str(error), parent=self.root)
            return False

        qr = qrcode.QRCode(error_correction=qrcode.constants.ERROR_CORRECT_M, border=3)
        qr.add_data(payload)
        qr.make(fit=True)
        self.qr_source_image = qr.make_image(
            fill_color="black", back_color="white"
        ).convert("RGB")
        self._refresh_qr_image()
        self.status.set(f"QR ready · {self.host.get().strip()}:{GAMEPAD_PORT}")
        self._append_log("Pairing QR code generated.")
        return True

    def start_hotspot(self):
        if self.host_start_pending:
            return
        self.host_start_pending = True
        self.status.set("Starting saved Windows hotspot…")
        self._hotspot_action("start")

    def stop_hotspot(self):
        if self.host_start_pending:
            return
        self.status.set("Stopping Windows hotspot…")
        self._hotspot_action("stop")

    def _handle_hotspot_started(self, configuration):
        self.host_start_pending = False
        self.ssid.set(configuration.ssid)
        self.password.set(configuration.passphrase)
        self.status.set(
            "Windows hotspot is on"
            if configuration.already_running
            else "Windows hotspot started"
        )
        self._append_log(f"Hotspot ready: {configuration.ssid}")
        if self.generate_qr():
            self.start_receiver()

    def _hotspot_action(self, action):
        def worker():
            try:
                from hotspot_control import (
                    start_saved_hotspot_sync,
                    stop_saved_hotspot_sync,
                )

                if action == "start":
                    self.events.put(("hotspot_started", start_saved_hotspot_sync()))
                else:
                    self.events.put(("hotspot_stopped", stop_saved_hotspot_sync()))
            except Exception as error:
                self.events.put(("hotspot_error", str(error)))

        threading.Thread(target=worker, daemon=True).start()

    def start_receiver(self):
        if self.process is not None and self.process.poll() is None:
            self.status.set("Receiver already running")
            return
        if self._receiver_is_listening():
            self.status.set(f"Port {GAMEPAD_PORT} is already in use")
            self._append_log("Another receiver is already listening on port 5005.")
            return

        command = (
            [str(RECEIVER_EXE)]
            if getattr(sys, "frozen", False)
            else [sys.executable, "-u", str(RECEIVER_SCRIPT)]
        )
        directory = (
            RECEIVER_EXE.parent
            if getattr(sys, "frozen", False)
            else RECEIVER_SCRIPT.parent
        )
        env = os.environ.copy()
        env["PYTHONUNBUFFERED"] = "1"
        flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
        try:
            self.process = subprocess.Popen(
                command,
                cwd=str(directory),
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                text=True,
                bufsize=1,
                creationflags=flags,
                env=env,
            )
        except OSError as error:
            self.status.set("Receiver failed to start")
            self._append_log(f"Could not start receiver: {error}")
            return

        process = self.process
        threading.Thread(
            target=self._read_output, args=(process,), daemon=True
        ).start()
        self.status.set("Starting receiver…")
        self.root.after(200, self._check_receiver, process)

    def _check_receiver(self, process):
        if self.closed or self.process is not process:
            return
        if process.poll() is not None:
            self.process = None
            self.status.set("Receiver failed to start")
            return
        if self._receiver_is_listening():
            self.status.set(f"Receiver listening · TCP/UDP :{GAMEPAD_PORT}")
            self._append_log("Receiver is listening. Open joy.cpl to verify the virtual controller.")
            return
        self.root.after(200, self._check_receiver, process)

    def stop_receiver(self):
        process = self.process
        self.process = None
        if process is None or process.poll() is not None:
            self.status.set("Receiver is not running from this window")
            return
        process.terminate()
        threading.Thread(target=self._finish_process, args=(process,), daemon=True).start()
        self.status.set("Receiver stopped")
        self._append_log("Receiver stopped.")

    @staticmethod
    def _finish_process(process):
        try:
            process.wait(timeout=4)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()

    @staticmethod
    def _receiver_is_listening():
        try:
            with socket.create_connection(("127.0.0.1", GAMEPAD_PORT), timeout=0.25):
                return True
        except OSError:
            return False

    def _read_output(self, process):
        if process.stdout is not None:
            for line in process.stdout:
                self.events.put(("log", line))
        self.events.put(("finished", process))

    def _poll_events(self):
        if self.closed:
            return
        try:
            while True:
                kind, value = self.events.get_nowait()
                if kind == "log":
                    self._append_log(value)
                elif kind == "hotspot_started":
                    self._handle_hotspot_started(value)
                elif kind == "hotspot_stopped":
                    self.status.set(
                        "Windows hotspot stopped"
                        if value
                        else "Windows hotspot was already off"
                    )
                    self._append_log(self.status.get() + ".")
                elif kind == "hotspot_error":
                    self.host_start_pending = False
                    self.status.set("Hotspot action failed")
                    self._append_log(f"Hotspot error: {value}")
                    messagebox.showerror("Windows hotspot", value, parent=self.root)
                elif kind == "finished" and self.process is value:
                    self.process = None
                    if not self.closed:
                        self.status.set("Receiver stopped")
        except queue.Empty:
            pass
        self.root.after(100, self._poll_events)

    def close(self):
        self.closed = True
        process = self.process
        self.process = None
        if process is not None and process.poll() is None:
            process.terminate()
            self._finish_process(process)
        self.root.destroy()


def main():
    root = tk.Tk()
    ReceiverDesktopApp(root)
    root.mainloop()


if __name__ == "__main__":
    main()
