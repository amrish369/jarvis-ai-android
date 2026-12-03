from pathlib import Path
from datetime import datetime
import shutil

root = Path("android/app/src/main")
manifest = root / "AndroidManifest.xml"
strings = root / "res/values/strings.xml"
main = root / "java/com/amrish/jarvis/MainActivity.kt"

for f in (manifest, strings, main):
    if not f.exists():
        raise SystemExit(f"STOP: Missing file: {f}")

m = manifest.read_text()
s = strings.read_text()
a = main.read_text()

old_manifest = '''<application
        android:allowBackup="false"
        android:label="Jarvis AI"'''

new_manifest = '''<application
        android:allowBackup="false"
        android:icon="@mipmap/ic_launcher"
        android:roundIcon="@mipmap/ic_launcher_round"
        android:label="@string/app_name"'''

if old_manifest not in m and '@mipmap/ic_launcher' not in m:
    raise SystemExit("STOP: Manifest anchor mismatch.")

if '<string name="app_name">Jarvis AI</string>' not in s:
    if '<string name="app_name">Control X</string>' not in s:
        raise SystemExit("STOP: App name anchor mismatch.")

if 'text = "J.A.R.V.I.S"' not in a and 'text = "CONTROL X"' not in a:
    raise SystemExit("STOP: Main screen title anchor mismatch.")

backup = Path.home() / (
    "control-x-backup-" + datetime.now().strftime("%Y%m%d-%H%M%S")
)
backup.mkdir(parents=True)

for f in (manifest, strings, main):
    shutil.copy2(f, backup / f.name)

if old_manifest in m:
    m = m.replace(old_manifest, new_manifest, 1)

m = m.replace(
    'android:label="Jarvis AI Control Service"',
    'android:label="Control X Control Service"',
    1
)
manifest.write_text(m)

s = s.replace(
    '<string name="app_name">Jarvis AI</string>',
    '<string name="app_name">Control X</string>',
    1
)
s = s.replace(
    'Allows Jarvis AI to perform',
    'Allows Control X to perform',
    1
)
strings.write_text(s)

a = a.replace('text = "J.A.R.V.I.S"', 'text = "CONTROL X"', 1)
a = a.replace('Tap to speak to Jarvis', 'Tap to speak to Control X', 1)
a = a.replace('Jarvis Permission Centre', 'Control X Permission Centre', 1)
main.write_text(a)

res = root / "res"
(res / "values").mkdir(parents=True, exist_ok=True)
(res / "drawable").mkdir(parents=True, exist_ok=True)
(res / "mipmap-anydpi-v26").mkdir(parents=True, exist_ok=True)

(res / "values/control_x_colors.xml").write_text('''<resources>
    <color name="control_x_bg">#050B14</color>
</resources>
''')

# Titanium X: layered silver and electric-cyan vector.
(res / "drawable/control_x_foreground.xml").write_text('''<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">

    <!-- Outer cyan HUD rings -->
    <path
        android:fillColor="#00000000"
        android:strokeColor="#12618A"
        android:strokeWidth="1.6"
        android:pathData="M54,12 A42,42 0,1 1,53.9 12" />
    <path
        android:fillColor="#00000000"
        android:strokeColor="#168DBB"
        android:strokeWidth="2.4"
        android:pathData="M22,38 A38,38 0,0 1,86,38 M22,70 A38,38 0,0 0,86,70" />

    <!-- HUD ticks -->
    <path
        android:fillColor="#42C7FF"
        android:pathData="M52,9h4v7h-4z M52,92h4v7h-4z M9,52h7v4h-7z M92,52h7v4h-7z" />

    <!-- Dark titanium shadow -->
    <path
        android:fillColor="#071827"
        android:pathData="M20,27 L35,27 L54,47 L73,27 L88,27 L64,54 L88,81 L73,81 L54,61 L35,81 L20,81 L44,54 Z" />

    <!-- Silver upper-left titanium arm -->
    <path
        android:fillColor="#DCEAF4"
        android:pathData="M20,27 L35,27 L54,47 L46,56 Z" />
    <path
        android:fillColor="#829FB3"
        android:pathData="M20,27 L35,27 L46,39 L31,39 Z" />

    <!-- Cyan upper-right arm -->
    <path
        android:fillColor="#42E5FF"
        android:pathData="M73,27 L88,27 L62,56 L54,47 Z" />
    <path
        android:fillColor="#159BD4"
        android:pathData="M73,27 L88,27 L77,39 L62,39 Z" />

    <!-- Cyan lower-left arm -->
    <path
        android:fillColor="#159BD4"
        android:pathData="M46,52 L54,61 L35,81 L20,81 Z" />
    <path
        android:fillColor="#42C7FF"
        android:pathData="M46,65 L35,81 L20,81 L31,69 Z" />

    <!-- Silver lower-right arm -->
    <path
        android:fillColor="#DCEAF4"
        android:pathData="M54,61 L62,52 L88,81 L73,81 Z" />
    <path
        android:fillColor="#829FB3"
        android:pathData="M62,69 L77,69 L88,81 L73,81 Z" />

    <!-- Central luminous core -->
    <path
        android:fillColor="#0B6F9C"
        android:pathData="M46,54 L54,47 L62,54 L54,61 Z" />
    <path
        android:fillColor="#70E9FF"
        android:pathData="M51,54 L54,51 L57,54 L54,57 Z" />
</vector>
''')

adaptive = '''<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/control_x_bg" />
    <foreground android:drawable="@drawable/control_x_foreground" />
</adaptive-icon>
'''

(res / "mipmap-anydpi-v26/ic_launcher.xml").write_text(adaptive)
(res / "mipmap-anydpi-v26/ic_launcher_round.xml").write_text(adaptive)

print("CONTROL X BRANDING PATCH APPLIED")
print("Backup:", backup)
