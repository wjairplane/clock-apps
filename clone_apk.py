#!/usr/bin/env python3
"""Rebuild an APK under a new package name so it installs *alongside* the original,
optionally declaring it as a handler for the standard clock/alarm intents.

    python3 clone_apk.py SamsungMusic.apk --package com.sec.android.app.musicclock \
        --label "Music Clock" --out SamsungMusic-clock.apk

Requires: Java, apktool (jar or command), Android SDK build-tools (aapt, zipalign,
apksigner). See README.md.
"""
import argparse, os, re, shlex, shutil, subprocess, sys, tempfile

ALARM_ACTIONS = ["SET_ALARM", "SHOW_ALARMS", "SET_TIMER", "SHOW_TIMERS",
                 "DISMISS_ALARM", "SNOOZE_ALARM", "DISMISS_TIMER"]


def run(cmd, **kw):
    r = subprocess.run(cmd, capture_output=True, text=True, **kw)
    if r.returncode:
        sys.exit(f"command failed: {' '.join(map(str, cmd))}\n{r.stdout[-1500:]}\n{r.stderr[-1500:]}")
    return r.stdout


def find_build_tools(sdk):
    bt = os.path.join(sdk, "build-tools")
    if not os.path.isdir(bt):
        sys.exit("ANDROID_HOME/build-tools not found (use --sdk)")
    return os.path.join(bt, sorted(os.listdir(bt), key=lambda v: [int(x) if x.isdigit() else 0 for x in re.split(r"[.-]", v)])[-1])


def manifest_names(apk, aapt):
    """Authorities and defined permission names as installed Android sees them."""
    t = run([aapt, "dump", "xmltree", apk, "AndroidManifest.xml"])
    auth = set()
    for m in re.finditer(r'android:authorities\(0x[0-9a-f]+\)="([^"]*)"', t):
        auth.update(m.group(1).split(";"))
    perms = set()
    for blk in re.split(r"\n\s*E: ", t):
        if blk.startswith("permission "):
            n = re.search(r'android:name\(0x01010003\)="([^"]*)"', blk)
            if n:
                perms.add(n.group(1))
    return auth, perms


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("apk")
    ap.add_argument("--package", required=True, help="new package name")
    ap.add_argument("--label", help="new app label (literal text)")
    ap.add_argument("--out", help="output APK (default: <name>-clone.apk)")
    ap.add_argument("--no-clock", action="store_true", help="do not add the clock/alarm intent filters")
    ap.add_argument("--hide", action="store_true", help="hide the app from the app drawer (LAUNCHER -> INFO)")
    ap.add_argument("--apktool", default=os.environ.get("APKTOOL", "apktool"),
                    help='apktool command, e.g. "java -jar apktool.jar" (or $APKTOOL)')
    ap.add_argument("--sdk", default=os.environ.get("ANDROID_HOME"), help="Android SDK dir (or $ANDROID_HOME)")
    ap.add_argument("--keystore", help="signing keystore (default: generated debug key)")
    ap.add_argument("--ks-pass", default="android")
    ap.add_argument("--ks-alias", default="debug")
    ap.add_argument("--keep", action="store_true", help="keep the working directory")
    a = ap.parse_args()
    if not a.sdk:
        sys.exit("set ANDROID_HOME or pass --sdk")
    bt = find_build_tools(a.sdk)
    aapt, zipalign, apksigner = (os.path.join(bt, x) for x in ("aapt", "zipalign", "apksigner"))
    apktool = shlex.split(a.apktool)
    out = a.out or re.sub(r"\.apk$", "", a.apk) + "-clone.apk"
    NEW = a.package

    work = tempfile.mkdtemp(prefix="clone_apk_")
    src = os.path.join(work, "src")
    try:
        print("[1/6] decoding")
        run(apktool + ["d", "-f", "-o", src, a.apk])
        mpath = os.path.join(src, "AndroidManifest.xml")
        m = open(mpath, encoding="utf-8").read()
        OLD = re.search(r'<manifest [^>]*?package="([^"]+)"', m).group(1)
        if OLD == NEW:
            sys.exit("new package equals the old package")
        if "android:sharedUserId" in m:
            print("  warning: sharedUserId is set; the clone cannot share a UID with the original")

        print(f"[2/6] renaming {OLD} -> {NEW}")
        # Map every name that must be unique per device: provider authorities and
        # permissions this app *defines* (the stock app would otherwise conflict).
        names = {}
        for au in re.findall(r'android:authorities="([^"]*)"', m):
            for x in au.split(";"):
                names[x] = NEW + x[len(OLD):] if x.startswith(OLD) else NEW + "." + x
        for p in re.findall(r"<permission [^>]*?android:name=\"([^\"]*)\"", m):
            names[p] = NEW + p[len(OLD):] if p.startswith(OLD) else NEW + "." + p
        names[OLD] = NEW  # bare package string: setPackage(), getIdentifier(), authority == package, ...
        order = sorted(names, key=len, reverse=True)
        alt = "|".join(re.escape(n) for n in order)
        q_re = re.compile(r'"(%s)"' % alt)
        c_re = re.compile(r"content://(%s)(?![A-Za-z0-9_])" % alt)

        def sub(s):
            s = q_re.sub(lambda x: '"' + names[x.group(1)] + '"', s)
            return c_re.sub(lambda x: "content://" + names[x.group(1)], s)

        changed = 0
        for d in os.listdir(src):
            if not (d.startswith("smali") or d == "res"):
                continue
            for r, _, fs in os.walk(os.path.join(src, d)):
                for f in fs:
                    if not f.endswith((".smali", ".xml")):
                        continue
                    p = os.path.join(r, f)
                    s = open(p, encoding="utf-8", errors="surrogateescape").read()
                    t = sub(s)
                    # process names such as "<package>:main"
                    t = re.sub(r'"%s:(\w+)"' % re.escape(OLD), lambda x: '"%s:%s"' % (NEW, x.group(1)), t)
                    if t != s:
                        open(p, "w", encoding="utf-8", errors="surrogateescape").write(t)
                        changed += 1
        print(f"  rewrote {changed} files, {len(names)} names")

        # manifest
        def msub_attr(attr_re, fn):
            nonlocal m
            m = re.sub(attr_re, fn, m)
        msub_attr(r'(android:authorities=")([^"]*)(")',
                  lambda x: x.group(1) + ";".join(names.get(v, v) for v in x.group(2).split(";")) + x.group(3))
        msub_attr(r'(<(?:uses-)?permission [^>]*?android:name=")([^"]*)(")',
                  lambda x: x.group(1) + names.get(x.group(2), x.group(2)) + x.group(3))
        m = m.replace('android:process="%s:' % OLD, 'android:process="%s:' % NEW)
        m = m.replace('android:process="%s"' % OLD, 'android:process="%s"' % NEW)
        m = re.sub(r'(<manifest [^>]*?package=")[^"]*(")', lambda x: x.group(1) + NEW + x.group(2), m)
        if a.label:
            m = re.sub(r'(<application [^>]*?android:label=")[^"]*(")', lambda x: x.group(1) + a.label + x.group(2), m, count=1)

        if not a.no_clock:
            print("[3/6] adding clock/alarm intent filters")
            act = None
            for mm in re.finditer(r"<activity [^>]*android:name=\"([^\"]+)\"[^>]*>(.*?)</activity>", m, re.S):
                if "android.intent.category.LAUNCHER" in mm.group(2):
                    act = mm.group(1)
                    break
            if not act:
                sys.exit("no launcher activity found to alias")
            acts = "".join(f'\n                <action android:name="android.intent.action.{x}"/>' for x in ALARM_ACTIONS)
            alias = (f'<activity-alias android:enabled="true" android:exported="true" '
                     f'android:name="{NEW}.ClockAlias" android:targetActivity="{act}">\n'
                     f'            <intent-filter>{acts}\n'
                     f'                <category android:name="android.intent.category.DEFAULT"/>\n'
                     f'            </intent-filter>\n        </activity-alias>\n    ')
            m = m.replace("</application>", alias + "</application>", 1)
        else:
            print("[3/6] skipped clock/alarm filters")
        if a.hide:
            print("      hiding from the app drawer")
            m = m.replace("android.intent.category.LAUNCHER", "android.intent.category.INFO")
        open(mpath, "w", encoding="utf-8").write(m)

        print("[4/6] building")
        built = os.path.join(work, "built.apk")
        run(apktool + ["b", "-f", "-o", built, "--use-aapt2", src])
        print("[5/6] aligning and signing")
        aligned = os.path.join(work, "aligned.apk")
        run([zipalign, "-f", "-p", "4", built, aligned])
        ks = a.keystore
        if not ks:
            ks = os.path.join(work, "debug.jks")
            run(["keytool", "-genkeypair", "-keystore", ks, "-storepass", "android", "-keypass", "android",
                 "-alias", "debug", "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000", "-dname", "CN=Debug"])
        run([apksigner, "sign", "--ks", ks, "--ks-pass", "pass:" + a.ks_pass, "--key-pass",
             "pass:" + a.ks_pass, "--out", out, aligned])
        run([apksigner, "verify", out])

        print("[6/6] checking for conflicts with the original")
        a1, p1 = manifest_names(a.apk, aapt)
        a2, p2 = manifest_names(out, aapt)
        bad = (a1 & a2) | (p1 & p2)
        pk = re.search(r"package: name='([^']+)'", run([aapt, "dump", "badging", out])).group(1)
        print(f"  package {pk}; authorities {len(a2)}, permissions {len(p2)}")
        if bad:
            print("  CONFLICT, these would block installing next to the original:", sorted(bad))
            sys.exit(1)
        print(f"done: {out}")
    finally:
        if a.keep:
            print("work dir kept:", work)
        else:
            shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    main()
