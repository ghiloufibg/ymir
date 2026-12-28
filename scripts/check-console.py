#!/usr/bin/env python3
"""Uses Ymir through a real terminal: raw mode, Ctrl-C, vi, quitting, saving, and restoring the terminal."""
import os
import pty
import re
import select
import signal
import subprocess
import sys
import tempfile
import termios
import time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


class Session:
    def __init__(self, *options):
        self.master, self.slave = pty.openpty()
        self.before = termios.tcgetattr(self.slave)
        self.process = subprocess.Popen(
            [os.path.join(ROOT, "ymir"), *options], stdin=self.slave, stdout=self.slave, stderr=self.slave,
            start_new_session=True)
        self.output = ""

    def expect(self, text, seconds=60):
        deadline = time.time() + seconds
        while text not in self.output:
            ready, _, _ = select.select([self.master], [], [], 0.2)
            if ready:
                self.output += os.read(self.master, 4096).decode("utf-8", "replace")
            if time.time() > deadline:
                sys.exit(f"FAILED: no {text!r} within {seconds} s. Console:\n{self.output}")
        before, self.output = self.output.split(text, 1)
        return before

    def type(self, text):
        os.write(self.master, text.encode())

    def command(self, line):
        self.type(line + "\r")
        self.expect("\n")
        return self.expect("# ")

    def check_terminal_restored(self, how):
        self.process.wait(20)
        check(termios.tcgetattr(self.slave) == self.before, f"the terminal is restored after {how}")


def check(condition, what):
    if not condition:
        sys.exit("FAILED: " + what)
    print("ok: " + what)


def cpu_seconds(pid):
    fields = open(f"/proc/{pid}/stat").read().rsplit(")", 1)[1].split()
    return (int(fields[11]) + int(fields[12])) / os.sysconf("SC_CLK_TCK")


session = Session()
session.expect("# ")
check(termios.tcgetattr(session.slave) != session.before, "the terminal is in raw mode")

start = time.time()
session.command("sleep 5")
check(4.8 < time.time() - start < 6, "sleep 5 takes five seconds")

session.type("sleep 1000\r")
session.expect("\n")
time.sleep(1)
session.type("\x03")
session.expect("# ", 5)
check(session.process.poll() is None, "Ctrl-C stops the guest's command, not Ymir")

session.type("vi /tmp/note\r")
session.expect("\x1b[6n")  # vi asks a terminal for its size, by the position of the cursor.
session.type("\x1b[24;80R")
session.expect("/tmp/note")
session.type("ihello from vi\x1b")
time.sleep(1)  # Otherwise vi takes Escape and the next key for a function key.
session.type(":wq\r")
session.expect("# ")
check("hello from vi" in session.command("cat /tmp/note"), "vi edits a file")

time.sleep(3)  # Let the JIT compilers finish.
used = cpu_seconds(session.process.pid)
time.sleep(5)
used = cpu_seconds(session.process.pid) - used
check(used < 0.5, f"an idle guest uses little CPU ({used / 5:.1%})")

session.type("\x01x")
session.check_terminal_restored("Ctrl-A x")

session = Session()
session.expect("# ")
session.type("exit\r")
session.check_terminal_restored("the guest powers off")

with tempfile.TemporaryDirectory() as directory:
    saved, disk = os.path.join(directory, "saved"), os.path.join(directory, "disk")
    session = Session("--snapshot", saved)
    session.expect("# ")
    session.command("cd /tmp; secret=mellon; echo before > /root/note")
    session.type("\x01s")
    session.expect("[ymir: saved to")
    session.type("\r")
    session.expect("# ")
    session.command("echo after > /root/note; sync")
    session.type("\x01x")
    session.check_terminal_restored("saving a snapshot")

    session = Session("--restore", saved)
    session.expect("has changed since the snapshot")
    session.check_terminal_restored("refusing a changed disk")

    session = Session("--restore", saved, "--disk", disk)
    session.expect("[ymir: restored from")
    session.type("\r")
    session.expect("# ")
    answer = session.command("echo $secret $PWD $(cat /root/note)")
    check("mellon /tmp before" in answer, "a restored guest goes on where it was saved")
    start = time.time()
    session.command("sleep 2")
    check(1.8 < time.time() - start < 3, "its clock goes on too")
    session.type("reboot -f\r")
    session.expect("Linux version")
    session.type("\x01x")
    session.check_terminal_restored("rebooting a restored guest")

for sent in (signal.SIGTERM, signal.SIGHUP):
    session = Session()
    session.expect("Linux version")
    session.process.send_signal(sent)
    session.check_terminal_restored(sent.name)

session = Session("--kernel", "/missing")  # Fails after the switch to raw mode.
session.expect("Kernel not found")
session.check_terminal_restored("an exception")
