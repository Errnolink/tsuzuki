"""Reads a chapter on the emulator, goes on with it on the PC, then the other way round. Real app, real hub.

    python3 emulator-proof.py --rig <folder with Tsuzuki.HubRig> [--apk <file>] [--package dev.errnolink.tsuzuki] [--out <folder>]

Runs on Windows and Linux. The emulator must allow `adb root` and hold nothing worth keeping: the app's storage folder
is moved to one with made-up pages, each a big number. The PC's library is a new temporary folder on ports 7461 and 7462.
Exits 0 when both directions hold, and stops what it started.
"""
import argparse
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import time
import urllib.parse
import zlib
from pathlib import Path

ADB = next(path for path in (shutil.which("adb"), os.path.expanduser("~/sdk/platform-tools/adb"), r"C:\Android\Sdk\platform-tools\adb.exe")
           if path and os.path.exists(path))
TITLE, CHAPTERS, PAGES = "Paper Lanterns", ["Chapter 1", "Chapter 2", "Chapter 3"], 24
HUB, RELAY = 7461, 7462

args = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
args.add_argument("--rig", required=True)
args.add_argument("--apk")
args.add_argument("--serial", default="emulator-5554")
args.add_argument("--package", default="dev.errnolink.tsuzuki")
args.add_argument("--out", default=tempfile.mkdtemp(prefix="hub-proof-"))
args = args.parse_args()
if not args.serial.startswith("emulator-"):
    sys.exit("emulators only")
program = next(p for p in (Path(args.rig) / "Tsuzuki.HubRig.exe", Path(args.rig) / "Tsuzuki.HubRig") if p.exists())
out = Path(args.out)
out.mkdir(parents=True, exist_ok=True)
started = []


def adb(*words, binary=False):
    done = subprocess.run([ADB, "-s", args.serial, *words], capture_output=True, timeout=300)
    return done.stdout if binary else done.stdout.decode("utf-8", "replace").strip()


def shell(command):
    return adb("shell", command)


def database():
    names = shell(f"ls /data/data/{args.package}/databases").split()
    return next(n for n in names if n.endswith(".db") and "tachiyomi" in n)


def sql(query):
    return shell(f"sqlite3 -readonly -separator '|' /data/data/{args.package}/databases/{db} \"{query}\"")


def shot(name):
    (out / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p", binary=True))


def until(what, check, seconds=90):
    end = time.time() + seconds
    while time.time() < end:
        value = check()
        if value:
            print(f"ok    {what}: {value}", flush=True)
            return value
        time.sleep(1)
    shot("failed")
    raise SystemExit(f"FAIL  {what}; see {out}")


def tap(label):
    shell("uiautomator dump /sdcard/window.xml >/dev/null")
    found = re.search(rf'text="{re.escape(label)}"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', shell("cat /sdcard/window.xml"))
    if not found:
        return False
    left, top, right, bottom = map(int, found.groups())
    shell(f"input tap {(left + right) // 2} {(top + bottom) // 2}")
    return True


def page(number):
    """A page with its number on it, as large as fits."""
    digits = {"0": "7 5 5 5 7", "1": "2 6 2 2 7", "2": "7 1 7 4 7", "3": "7 1 7 1 7", "4": "5 5 7 1 1",
              "5": "7 4 7 1 7", "6": "7 4 7 5 7", "7": "7 1 2 2 2", "8": "7 5 7 5 7", "9": "7 5 7 1 7"}
    shapes = [list(map(int, digits[d].split())) for d in str(number)]
    scale, width, height = 60, 600, 900
    left, top = (width - scale * (4 * len(shapes) - 1)) // 2, 250
    rows = bytearray()
    for y in range(height):
        rows.append(0)
        line = bytearray(b"\xf4" * width)
        row = (y - top) // scale
        if y >= top and row < 5:
            for i, shape in enumerate(shapes):
                for bit in range(3):
                    if shape[row] >> (2 - bit) & 1:
                        x = left + scale * (4 * i + bit)
                        line[x:x + scale] = b"\x20" * scale
        rows += line
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 0, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(bytes(rows))) + chunk(b"IEND", b"")


def prepare():
    """Made-up pages in the app's own folder, read by its local source."""
    if args.apk:
        print(adb("install", "-r", "-g", args.apk), flush=True)
    home = f"/data/data/{args.package}"
    shell(f"monkey -p {args.package} -c android.intent.category.LAUNCHER 1")
    until("the app starts", lambda: "databases" in shell(f"ls {home}"), 60)
    time.sleep(10)
    shell(f"am force-stop {args.package}")
    local = out / "local"
    for chapter in CHAPTERS:
        (local / TITLE / chapter).mkdir(parents=True, exist_ok=True)
        for number in range(1, PAGES + 1):
            (local / TITLE / chapter / f"{number:03}.png").write_bytes(page(number))
    shell(f"rm -rf {home}/files/proof; mkdir -p {home}/files/proof")
    adb("push", str(local), f"{home}/files/proof/")
    owner = shell(f"stat -c %U {home}")
    shell(f"chown -R {owner}:{owner} {home}/files/proof; chmod -R u+rwX {home}/files/proof; restorecon -R {home}/files")
    file = f"{home}/shared_prefs/{args.package}_preferences.xml"
    settings = shell(f"cat {file}")
    for name, entry in {
        "__APP_STATE_storage_dir": f'<string name="__APP_STATE_storage_dir">file://{home}/files/proof</string>',
        "__APP_STATE_onboarding_complete": '<boolean name="__APP_STATE_onboarding_complete" value="true" />',
    }.items():
        settings = re.sub(rf'\s*<\w+ name="{name}"(?:[^>]*/>|>.*?</\w+>)', "", settings, flags=re.S)
        settings = settings.replace("</map>", f"    {entry}\n</map>") if "</map>" in settings else f"<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n    {entry}\n</map>"
    changed = out / "preferences.xml"
    changed.write_text(settings, encoding="utf-8", newline="\n")
    adb("push", str(changed), file)
    shell(f"chown {owner}:{owner} {file}; chmod 660 {file}; restorecon {file}")


class Rig:
    def __init__(self, *words):
        self.process = subprocess.Popen([str(program), *map(str, words)],
                                        stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, encoding="utf-8")
        started.append(self.process)
        self.first = self.process.stdout.readline()

    def ask(self, *words):
        self.process.stdin.write("\t".join(map(str, words)) + "\n")
        self.process.stdin.flush()
        answer = json.loads(self.process.stdout.readline())
        if "error" in answer:
            raise SystemExit(f"FAIL  hub: {answer['error']}")
        return answer


def main():
    global db
    adb("root")
    adb("wait-for-device")
    prepare()
    db = database()
    manga, first, second = TITLE, *(f"{TITLE}/{chapter}" for chapter in CHAPTERS[:2])
    print(f"pictures in {out}", flush=True)

    hub = Rig(tempfile.mkdtemp(prefix="hub-library-"), HUB)
    key = json.loads(hub.first)["key"]
    now = int(time.time())
    backup = {"backupManga": [{
        "source": 0, "url": manga, "title": TITLE, "favorite": True, "version": 1, "dateAdded": now * 1000, "lastModifiedAt": now,
        "chapters": [{"url": f"{TITLE}/{chapter}", "name": chapter, "chapterNumber": i + 1.0, "sourceOrder": len(CHAPTERS) - i, "version": 1,
                      "dateUpload": now * 1000, "lastModifiedAt": now} for i, chapter in enumerate(CHAPTERS)],
    }]}
    file = out / "library.json"
    file.write_text(json.dumps(backup), encoding="utf-8")
    hub.ask("load", file)
    relay = Rig("--relay", RELAY, HUB, key)
    print(relay.first.strip(), flush=True)

    def pc(chapter):
        place = hub.ask("title", manga)["chapters"][chapter]
        return place["page"], place["read"]

    def phone(chapter):
        row = sql(f"SELECT c.last_page_read, c.read, c._id, c.manga_id FROM chapters c JOIN mangas m ON m._id = c.manga_id "
                  f"WHERE c.url = '{chapter}' AND m.url = '{manga}'").split("|")
        return tuple(map(int, row)) if len(row) == 4 else None

    def open_reader(chapter):
        _, _, chapter_id, manga_id = phone(chapter)
        shell(f"am start -W -n {args.package}/eu.kanade.tachiyomi.ui.reader.ReaderActivity --el manga {manga_id} --el chapter {chapter_id} -f 0x04000000")
        time.sleep(12)

    link = f"tsuzuki://pair?host={urllib.parse.quote(f'http://10.0.2.2:{RELAY}', safe='')}&key={key}&name=Study%20PC"
    shell(f"am start -W -a android.intent.action.VIEW -d '{link}' {args.package}")
    until("the phone asks before it pairs", lambda: tap("Pair"), 40)
    until("first sync, the PC's title is on the phone", lambda: phone(first), 180)
    shot("1-paired")

    open_reader(first)
    width, height = map(int, re.findall(r"(\d+)x(\d+)", shell("wm size"))[-1])
    for _ in range(5):
        shell(f"input swipe {width * 8 // 10} {height // 2} {width * 2 // 10} {height // 2} 180")
        time.sleep(1.5)
    if phone(first)[0] == 0:
        for _ in range(5):
            shell(f"input swipe {width * 2 // 10} {height // 2} {width * 8 // 10} {height // 2} 180")
            time.sleep(1.5)
    page = until("read on the phone up to page index", lambda: phone(first)[0], 20)
    shot("2-phone-reads")
    until("the PC goes on at the same page", lambda: pc(first) == (phone(first)[0], bool(phone(first)[1])) and pc(first))
    shell("input keyevent KEYCODE_HOME")

    further = page + 4
    hub.ask("read", manga, first, further, "false")
    hub.ask("read", manga, second, 7, "false")
    shell(f"am start -W -n {args.package}/eu.kanade.tachiyomi.ui.main.MainActivity")
    until(f"read on the PC up to {further}, the phone has it", lambda: phone(first)[0] == further and phone(second)[0] == 7)
    open_reader(first)
    shot("3-phone-goes-on")
    until("the phone's reader opened there and stays there", lambda: phone(first)[0] == further, 5)
    print(f"Look at 3-phone-goes-on.png: it must show page {further + 1}.")

    open_reader(second)
    shot("4-phone-second-chapter")
    until("the second chapter too", lambda: phone(second)[0] == 7, 5)
    hub.ask("read", manga, first, further + 2, "false")
    shell("input keyevent KEYCODE_BACK")
    until("a page turned on the PC while the app is open arrives by itself", lambda: phone(first)[0] == further + 2)
    print("PASS")


try:
    main()
finally:
    for process in started:
        process.kill()
