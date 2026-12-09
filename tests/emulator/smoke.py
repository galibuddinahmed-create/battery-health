"""End-to-end check on an Android emulator: a simulated charge, the kill and stop paths, and the screen.

Run by .github/workflows/smoke.yml against the debug build (run-as needs a debuggable app).
The emulator's battery gives made-up counter and current values, so this checks the plumbing.
The sums are covered by CapacityEstimatorTest.
"""

import re
import struct
import subprocess
import time
import xml.etree.ElementTree as ET

PKG = "com.gahmed.batteryhealth"
DAY = 86_400_000


def adb(*args, stdin=None, check=True):
    done = subprocess.run(["adb", *args], input=stdin, capture_output=True, timeout=120)
    if check and done.returncode:
        raise RuntimeError(f"adb {args}: {done.stdout!r} {done.stderr!r}")
    return done.stdout


def shell(command, check=True):
    return adb("shell", command, check=check).decode("utf-8", "replace")


def power(*args):
    adb("emu", "power", *args)


def expect(condition, message, detail=""):
    print(("PASS " if condition else "FAIL ") + message, flush=True)
    if not condition:
        print(detail)
        raise SystemExit(1)


def nodes():
    for _ in range(10):
        shell("uiautomator dump /sdcard/ui.xml", check=False)
        raw = adb("exec-out", "cat", "/sdcard/ui.xml", check=False)
        try:
            return list(ET.fromstring(raw).iter("node"))
        except ET.ParseError:
            time.sleep(1)
    raise RuntimeError("couldn't read the screen")


def box(node):
    return list(map(int, re.findall(r"\d+", node.get("bounds"))))


def label(node):
    return (node.get("text") or "") + (node.get("content-desc") or "")


def screen_size():
    return list(map(int, re.findall(r"(\d+)x(\d+)", shell("wm size"))[-1]))


def scroll(down=True):
    w, h = screen_size()
    start, end = (0.70, 0.45) if down else (0.25, 0.85)
    shell(f"input swipe {w // 2} {int(h * start)} {w // 2} {int(h * end)} 500")
    time.sleep(1)


def find(match, scrolls=14, whole=False):
    height = screen_size()[1]
    for _ in range(scrolls + 1):
        for node in nodes():
            if match(node):
                top, bottom = box(node)[1], box(node)[3]
                if not whole or (bottom < height * 0.93 and top > height * 0.04):
                    return node
        if scrolls:
            scroll()
    return None


def tap(node):
    left, top, right, bottom = box(node)
    shell(f"input tap {(left + right) // 2} {(top + bottom) // 2}")
    time.sleep(1.5)


def with_text(*texts):
    lowered = [text.lower() for text in texts]
    return lambda node: node.get("text", "").lower() in lowered


def with_id(name):
    return lambda node: node.get("resource-id", "").endswith(f"/{name}")


def launch():
    shell(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(2)


def to_top():
    for _ in range(6):
        scroll(down=False)


def history():
    return shell(f"run-as {PKG} cat files/history.csv", check=False)


def runs():
    return [line.split(",") for line in history().splitlines() if line.startswith("M,")]


def measuring():
    return "MeasureService" in shell(f"dumpsys activity services {PKG}")


def notified():
    return f"|{PKG}|" in shell("cmd notification list")


def awake_lock():
    out = shell("dumpsys power")
    held = out.split("Wake Locks: size=", 1)[-1].split("\n\n", 1)[0]
    return "BatteryHealth:measure" in held


def no_crash():
    log = shell("logcat -d -b crash")
    frozen = shell(f"logcat -d | grep -F 'ANR in {PKG}'", check=False).strip()
    expect(PKG not in log and not frozen, "no crash or freeze", log + frozen)


def screen_map(node):
    """The chart as text. B = series, R = reset mark, # = strong ink, . = faint ink."""
    raw = adb("exec-out", "screencap")
    w, h = struct.unpack_from("<II", raw)
    pixels = raw[len(raw) - w * h * 4:]
    left, top, right, bottom = box(node)
    columns, rows = 100, 26

    def kind(r, g, b, paper):
        if b - r > 70 and b > 150:
            return "B"
        if r - g > 70 and r > 140:
            return "R"
        difference = abs(r - paper[0]) + abs(g - paper[1]) + abs(b - paper[2])
        return "#" if difference > 240 else "." if difference > 45 else " "

    corner = ((top + bottom) // 2 * w + max(left - 8, 0)) * 4
    paper = pixels[corner:corner + 3]
    counts = {"B": 0, "R": 0}
    lines = []
    for row in range(rows):
        y0 = top + (bottom - top) * row // rows
        y1 = max(y0 + 1, top + (bottom - top) * (row + 1) // rows)
        line = ""
        for column in range(columns):
            x0 = left + (right - left) * column // columns
            x1 = max(x0 + 1, left + (right - left) * (column + 1) // columns)
            seen = set()
            for y in range(y0, min(y1, h)):
                for x in range(x0, min(x1, w)):
                    i = (y * w + x) * 4
                    found = kind(*pixels[i:i + 3], paper)
                    seen.add(found)
                    if found in counts:
                        counts[found] += 1
            line += next((mark for mark in "BR#." if mark in seen), " ")
        lines.append(line)
    print("+" + "-" * columns + "+")
    for line in lines:
        print(f"|{line}|")
    print("+" + "-" * columns + "+", flush=True)
    return counts


def test_simulated_charge():
    # At 20% or below this emulator image crashes its own low-battery warning, which eats taps.
    power("capacity", "24")
    power("ac", "off")
    power("status", "discharging")
    time.sleep(3)
    launch()
    no_crash()
    for name in ("tvHealth", "tvHealthNote", "tvCycles", "tvCyclesNote"):
        node = find(with_id(name))
        print(f"  {name}: {label(node) if node is not None else None}")

    tap(find(with_id("btnCapacity"), whole=True))
    tap(find(lambda node: node.get("class") == "android.widget.EditText", scrolls=0))
    shell("input keyevent KEYCODE_MOVE_END")
    shell("input text 5000")
    tap(find(with_text("Save"), scrolls=0))
    button = find(with_id("btnCapacity"))
    expect("5,000" in label(button), "capacity when new saved", label(button))

    tap(find(with_id("btnMeasure"), whole=True))
    allow = find(with_text("Allow"), scrolls=0)
    expect(allow is not None, "asked for the notification permission")
    tap(allow)
    time.sleep(3)
    expect(measuring(), "measuring started")
    expect(notified(), "notification shown")
    expect(not awake_lock(), "no wake lock while waiting for the charger")

    power("ac", "on")
    power("status", "charging")
    time.sleep(3)
    expect(awake_lock(), "wake lock held once plugged in")

    shell("input keyevent KEYCODE_SLEEP")
    for level in range(25, 71):
        power("capacity", str(level))
        time.sleep(2.5)
    time.sleep(14)
    expect(measuring(), "still measuring with the screen off")

    power("ac", "off")
    power("status", "discharging")
    time.sleep(8)
    expect(measuring(), "a short break doesn't end it")
    time.sleep(27)
    expect(not measuring(), "stopped after unplugging")
    expect(not notified(), "notification cleared")
    expect(not awake_lock(), "wake lock released")

    saved = runs()
    print("  saved:", saved)
    expect(len(saved) == 1, "one charge saved", history())
    run = saved[0]
    expect(run[3] == "UNPLUGGED", "ended by unplugging")
    expect(int(run[4]) in (25, 26) and int(run[5]) == 70, "levels 25 to 70 measured", run)
    expect(int(run[8]) <= 12, f"longest gap {run[8]} s with the screen off")

    shell("input keyevent KEYCODE_WAKEUP")
    shell("wm dismiss-keyguard")
    launch()
    charges = find(with_id("tvCharges"))
    print("  shown:", label(charges).replace("\n", " | "))
    no_crash()


def test_killed_while_measuring():
    power("capacity", "30")
    time.sleep(3)
    to_top()
    tap(find(with_id("btnMeasure"), whole=True))
    time.sleep(3)
    expect(measuring(), "second measurement started")
    shell(f"run-as {PKG} kill -9 $(pidof {PKG})")
    time.sleep(3)
    launch()
    saved = runs()
    expect(len(saved) == 2 and saved[-1][3] == "INTERRUPTED", "a killed measurement is reported", saved)


def test_stop_from_notification():
    to_top()
    tap(find(with_id("btnMeasure"), whole=True))
    time.sleep(2)
    shell("cmd statusbar expand-notifications")
    time.sleep(3)
    stop = find(with_text("Stop"), scrolls=0)
    if stop is None:
        expand = find(lambda node: "expand" in node.get("content-desc", "").lower(), scrolls=0)
        if expand is not None:
            tap(expand)
        stop = find(with_text("Stop"), scrolls=0)
    expect(stop is not None, "Stop is on the notification", [label(node) for node in nodes() if label(node)])
    tap(stop)
    time.sleep(3)
    expect(not measuring(), "Stop ends it")
    expect(len(runs()) == 2, "stopping before plugging in saves nothing")
    shell("cmd statusbar collapse")


def test_auto_measure():
    power("capacity", "30")
    power("ac", "off")
    power("status", "discharging")
    time.sleep(2)
    to_top()
    sw = find(with_id("swAutoMeasure"), whole=True)
    expect(sw is not None, "Auto-measure switch on screen")
    tap(sw)
    time.sleep(3)
    expect(measuring(), "auto-measure standby service started")
    expect(not awake_lock(), "no wake lock while in auto-measure standby")

    power("ac", "on")
    power("status", "charging")
    time.sleep(3)
    expect(awake_lock(), "auto-measure automatically started measuring on plug-in")

    power("ac", "off")
    power("status", "discharging")
    time.sleep(2)
    sw = find(with_id("swAutoMeasure"), whole=True)
    tap(sw)
    time.sleep(3)
    expect(not measuring(), "turning off auto-measure stops service")
    expect(not awake_lock(), "wake lock released after turning off auto-measure")
    # Brief top-up (< 40 pts) must not clutter history.
    expect(len(runs()) == 2, "auto-measure brief plug-in did not clutter history", runs())


def test_filled_screen():
    """The screen as it will look with data like the owner's phone gives."""
    shell(f"am force-stop {PKG}")
    now = int(time.time() * 1000)
    lines = []
    for days_ago in range(20, 0, -1):
        cycles = 1058 + (20 - days_ago) if days_ago > 6 else 2 + (6 - days_ago)
        lines.append(f"D,{now - days_ago * DAY},58,{cycles},2087,,369")
    for days_ago, counter, current in ((15, 3640.2, 3610.5), (10, 3590.0, 3555.1), (4, 3615.7, 3580.0), (1, 3570.3, 3540.9)):
        start = now - days_ago * DAY
        lines.append(f"M,{start},{start + 2_400_000},FULL,26,95,{counter},{current},10,,3590.0,301,389")
    data = "\n".join(lines).encode()
    # shell, not exec-in: exec-in returns before the file has been written.
    adb("shell", "-T", f"run-as {PKG} sh -c 'cat > files/history.csv'", stdin=data)
    expect(len(runs()) == 4, "sample history in place")

    for theme, font in (("no", "1.0"), ("yes", "1.0"), ("no", "1.3")):
        print(f"\n### dark={theme} font={font}")
        shell(f"cmd uimode night {theme}")
        shell(f"settings put system font_scale {font}")
        shell(f"am force-stop {PKG}")
        launch()
        health = find(with_id("tvHealth"))
        print("  health:", label(health), "|", label(find(with_id("tvHealthNote"))))
        expect("72%" in label(health), "health is the median, 72%", label(health))
        for chart, needs_reset in (("chartHealth", False), ("chartCycles", True)):
            node = find(with_id(chart), whole=True)
            expect(node is not None, f"{chart} on screen")
            print("  description:", label(node))
            counts = screen_map(node)
            expect(counts["B"] > 50, f"{chart} draws its series", counts)
            if needs_reset:
                expect(counts["R"] > 20, "reset marked", counts)
        node = find(with_id("chartCycles"), scrolls=0, whole=True)
        tap(node)
        print("  after tapping the middle:")
        screen_map(node)
        no_crash()

    print("\n### oled black mode")
    shell("settings put system font_scale 1.0")
    shell("cmd uimode night no")
    shell(f"am force-stop {PKG}")
    launch()
    tap(find(with_id("btnTheme"), whole=True))
    oled = find(with_text("OLED black"), scrolls=0)
    expect(oled is not None, "OLED black option shown in appearance picker")
    tap(oled)
    time.sleep(2)
    theme_btn = find(with_id("btnTheme"), scrolls=0)
    expect(theme_btn is not None and "OLED" in label(theme_btn), "OLED theme active", label(theme_btn) if theme_btn is not None else "")
    for chart, needs_reset in (("chartHealth", False), ("chartCycles", True)):
        node = find(with_id(chart), whole=True)
        expect(node is not None, f"{chart} on screen in OLED mode")
        counts = screen_map(node)
        expect(counts["B"] > 50, f"{chart} draws series in OLED mode", counts)
        if needs_reset:
            expect(counts["R"] > 20, "reset marked in OLED mode", counts)
    no_crash()


def explain_failure():
    """What was on the screen, so a failure can be told apart from an emulator hiccup."""
    print("### WHAT WENT WRONG")
    commands = (
        "dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'",
        "logcat -d -b crash | tail -60",
        "logcat -d | grep -E 'ANR in|isn.t responding|Displayed |AndroidRuntime' | tail -30",
        f"pidof {PKG}",
    )
    for command in commands:
        print(f"$ {command}\n{shell(command, check=False)}")
    for node in nodes():
        if label(node) or node.get("resource-id"):
            print("  screen:", node.get("bounds"), node.get("resource-id"), repr(label(node)))


if __name__ == "__main__":
    try:
        shell("logcat -c -b crash", check=False)
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        test_simulated_charge()
        test_killed_while_measuring()
        test_stop_from_notification()
        test_auto_measure()
        test_filled_screen()
        no_crash()
    except BaseException:
        explain_failure()
        raise
    print("SMOKE TEST PASSED")
