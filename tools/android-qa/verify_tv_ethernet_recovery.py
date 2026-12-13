"""Verify a five-minute Ethernet carrier outage on an isolated Android TV AVD."""

import argparse
import json
import re
import socket
import subprocess
import time


def wait_for(predicate, seconds, description):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if predicate():
            return
        time.sleep(0.5)
    raise RuntimeError(description)


def qmp_command(port, command, arguments=None):
    def execute(stream, name, args):
        request = {"execute": name, "id": name}
        if args is not None:
            request["arguments"] = args
        stream.write(json.dumps(request).encode() + b"\n")
        stream.flush()
        for line in stream:
            reply = json.loads(line)
            if reply.get("id") != name:
                continue
            if "error" in reply:
                raise RuntimeError(f"QMP {name}: {reply['error']}")
            return reply["return"]
        raise RuntimeError(f"QMP closed while executing {name}")

    with socket.create_connection(("127.0.0.1", port), timeout=5) as connection:
        with connection.makefile("rwb") as stream:
            if "QMP" not in json.loads(stream.readline()):
                raise RuntimeError("Unexpected QMP greeting")
            execute(stream, "qmp_capabilities", None)
            return execute(stream, command, arguments)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--qmp-port", required=True, type=int)
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("Use a disposable local Android TV emulator")

    adb_prefix = ["adb", "-s", args.serial]

    def adb(*command):
        return subprocess.check_output(adb_prefix + list(command), text=True, timeout=15).strip()

    if adb("shell", "getprop", "ro.hardware") != "ranchu":
        raise RuntimeError("The Android target is not an emulator")
    if adb("shell", "pm", "has-feature", "android.software.leanback") != "true":
        raise RuntimeError("The Android emulator does not have Leanback")

    adapters = qmp_command(args.qmp_port, "human-monitor-command", {"command-line": "info network"})
    nic = re.search(r"^([^:\r\n]+):[^\r\n]*type=nic[^\r\n]*model=virtio-net-pci", adapters, re.MULTILINE)
    if nic is None:
        raise RuntimeError("Could not identify the emulator's virtio Ethernet device")

    def carrier(up):
        qmp_command(args.qmp_port, "set_link", {"name": nic[1], "up": up})
        expected = "true" if up else "false"
        pattern = rf"eth0:NetworkInterfaceState[^\r\n]*up: {expected}\b"
        wait_for(
            lambda: re.search(pattern, adb("shell", "dumpsys", "ethernet")),
            20,
            f"Android did not report Ethernet carrier {expected}",
        )

    def test_log():
        return adb("logcat", "-d", "-s", "SkryonTvTest:I")

    wifi_was_on = adb("shell", "settings", "get", "global", "wifi_on") == "1"
    test = None
    carrier_disabled = False
    try:
        adb("shell", "cmd", "wifi", "set-wifi-enabled", "disabled")
        adb("shell", "appops", "set", "com.skryon.shield", "ACTIVATE_VPN", "allow")
        adb("logcat", "-c")
        carrier(True)
        test = subprocess.Popen(
            adb_prefix + [
                "shell", "am", "instrument", "-w",
                "-e", "class", "com.v2ray.ang.ui.premium.vpn.TvTunnelStabilityTest",
                "-e", "tvStreamFixture", "1",
                "-e", "outageMode", "physical",
                "-e", "outageSeconds", "300",
                "com.skryon.shield.test/androidx.test.runner.AndroidJUnitRunner",
            ],
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
        )

        def outage_started():
            if test.poll() is not None:
                raise RuntimeError(test.communicate()[0])
            return "Outage started: mode=physical seconds=300" in test_log()

        wait_for(outage_started, 120, "Missing 300-second outage marker")
        carrier_disabled = True
        carrier(False)
        print("Android confirmed Ethernet carrier down", flush=True)
        try:
            test.wait(timeout=302)
        except subprocess.TimeoutExpired:
            pass
        else:
            raise RuntimeError(test.communicate()[0])
        carrier(True)
        carrier_disabled = False
        print("Android confirmed Ethernet carrier restored after 300 seconds", flush=True)

        output, _ = test.communicate(timeout=90)
        print(output, end="")
        log = test_log()
        print(log)
        if test.returncode != 0 or "OK (1 test)" not in output:
            raise RuntimeError("TV Ethernet instrumentation did not pass")
        if not re.search(r"TUN_RECOVERED mode=physical seconds=300 handle=\d+ bytes=2097152", log):
            raise RuntimeError("No matching TUN recovery sample in logcat")
    finally:
        if test is not None and test.poll() is None:
            test.kill()
            test.wait(timeout=10)
        try:
            if carrier_disabled:
                carrier(True)
        finally:
            if wifi_was_on:
                adb("shell", "cmd", "wifi", "set-wifi-enabled", "enabled")


if __name__ == "__main__":
    main()
