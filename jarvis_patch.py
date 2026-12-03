from pathlib import Path
from datetime import datetime
import shutil
import sys

root = Path.cwd()
backup = Path.home() / ("jarvis-backup-" + datetime.now().strftime("%Y%m%d-%H%M%S"))

targets = [
    "android/app/src/main/AndroidManifest.xml",
    "android/app/src/main/java/com/amrish/jarvis/MainActivity.kt",
    "android/app/src/main/java/com/amrish/jarvis/JarvisAction.kt",
    "backend/app.py",
]

for name in targets:
    p = root / name
    if not p.is_file():
        sys.exit("STOP: Missing file: " + name)
    dest = backup / name
    dest.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(p, dest)

def patch(name, old, new, label):
    p = root / name
    content = p.read_text()
    count = content.count(old)
    if count != 1:
        sys.exit(f"STOP: {label}: expected 1 match, found {count}.")
    p.write_text(content.replace(old, new, 1))
    print("OK:", label)

manifest = "android/app/src/main/AndroidManifest.xml"
patch(
    manifest,
    '    <uses-permission android:name="android.permission.RECORD_AUDIO" />',
    '    <uses-permission android:name="android.permission.RECORD_AUDIO" />\n'
    '    <uses-permission android:name="android.permission.READ_CONTACTS" />',
    "Contacts permission"
)

action = "android/app/src/main/java/com/amrish/jarvis/JarvisAction.kt"
patch(
    action,
    '"launch_app", "open_dialer", "click_text", "type_text", "tap_xy", "global_action", "none"',
    '"launch_app", "open_dialer", "call_contact", "click_text", "type_text", "tap_xy", "global_action", "none"',
    "Allow call_contact action"
)

main = "android/app/src/main/java/com/amrish/jarvis/MainActivity.kt"
patch(
    main,
    "import android.provider.Settings",
    "import android.provider.Settings\nimport android.provider.ContactsContract\nimport android.net.Uri",
    "Contacts imports"
)

patch(
    main,
    '''    private val micPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startListening()
        else setStatus("Microphone permission is required for voice input.")
    }
''',
    '''    private val micPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startListening()
        else setStatus("Microphone permission is required for voice input.")
    }

    private var pendingContactName = ""

    private val contactsPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) dialContact(pendingContactName)
        else setStatus("Contacts permission denied.")
    }
''',
    "Contacts permission request"
)

patch(
    main,
    '''            "open_dialer" -> AppCatalog.openDialer(this, params.optString("phone_number").takeIf { it.isNotBlank() })
            "click_text"''',
    '''            "open_dialer" -> AppCatalog.openDialer(this, params.optString("phone_number").takeIf { it.isNotBlank() })
            "call_contact" -> requestContactDial(params.optString("contact_name"))
            "click_text"''',
    "Contact action dispatch"
)

patch(
    main,
    '''    private fun setStatus(value: String) {
''',
    '''    private fun requestContactDial(name: String): Boolean {
        val clean = name.trim().take(100)
        if (clean.isBlank()) {
            setStatus("Contact name missing.")
            return false
        }
        pendingContactName = clean
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS)
            == PackageManager.PERMISSION_GRANTED) {
            return dialContact(clean)
        }
        contactsPermission.launch(Manifest.permission.READ_CONTACTS)
        return true
    }

    private fun dialContact(query: String): Boolean {
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val matches = mutableListOf<Pair<String, String>>()

        try {
            contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE NOCASE ASC"
            )?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
                )
                val numberIndex = cursor.getColumnIndex(
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                )
                while (cursor.moveToNext()) {
                    if (nameIndex < 0 || numberIndex < 0) continue
                    val contactName = cursor.getString(nameIndex).orEmpty()
                    val number = cursor.getString(numberIndex).orEmpty()
                    if (contactName.isNotBlank() && number.isNotBlank()) {
                        matches.add(contactName to number)
                    }
                }
            }
        } catch (e: Exception) {
            setStatus("Could not read contacts: ${e.message ?: "unknown error"}")
            return false
        }

        val exact = matches.filter { it.first.equals(query, ignoreCase = true) }
        val candidates = if (exact.isNotEmpty()) exact else
            matches.filter { it.first.contains(query, ignoreCase = true) }

        if (candidates.isEmpty()) {
            setStatus("Contact not found: $query")
            speak("Contact nahi mila.")
            return false
        }

        val numbers = candidates.map { it.second }.distinct()
        if (numbers.size != 1) {
            setStatus("Multiple matching numbers. Use the full contact name.")
            speak("Ek se zyada number mile. Kripya poora naam batayein.")
            return false
        }

        return try {
            val intent = Intent(
                Intent.ACTION_DIAL,
                Uri.fromParts("tel", numbers.first(), null)
            )
            startActivity(intent)
            setStatus("Dialer opened. Review and confirm the call.")
            true
        } catch (e: Exception) {
            setStatus("Could not open dialer: ${e.message ?: "unknown error"}")
            false
        }
    }

    private fun setStatus(value: String) {
''',
    "Contact lookup and dialer"
)

backend = "backend/app.py"
patch(
    backend,
    "Allowed actions: launch_app, open_dialer, click_text, type_text, tap_xy, global_action, none.",
    "Allowed actions: launch_app, open_dialer, call_contact, click_text, type_text, tap_xy, global_action, none.",
    "Backend action prompt"
)
patch(
    backend,
    "- For a request to open the phone dial pad or prepare a number, use open_dialer with phone_number optional. This opens ACTION_DIAL only; never place calls.",
    "- For a request to call a person by contact name, use call_contact with params.contact_name containing the spoken contact name. Android searches contacts and opens the dialer; never place a call automatically.\n- For a request to open the phone dial pad or prepare a number, use open_dialer with phone_number optional. This opens ACTION_DIAL only; never place calls.",
    "Backend contact instruction"
)
patch(
    backend,
    'ALLOWED_ACTIONS = {"launch_app", "open_dialer", "click_text", "type_text", "tap_xy", "global_action", "none"}',
    'ALLOWED_ACTIONS = {"launch_app", "open_dialer", "call_contact", "click_text", "type_text", "tap_xy", "global_action", "none"}',
    "Backend action validator"
)
patch(
    backend,
    '("package", "app_name", "phone_number", "target_text", "input_text", "global_type")',
    '("package", "app_name", "phone_number", "contact_name", "target_text", "input_text", "global_type")',
    "Backend contact parameter validation"
)

print("\nPATCH SUCCESSFUL")
print("Backup saved at:", backup)
