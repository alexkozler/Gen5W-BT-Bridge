Gen5W Bridge POC 0.4.3 (HMG-API mod "gen5w-bridge") - a test, not a feature
==========================================================================

What it is
A test for a future phone-to-car bridge: an ordinary app on the head unit
offers its own secure Bluetooth service, and a phone test app connects to
it while Android Auto keeps working.

It reads no car data and sends no commands. It opens no network port.
It does not start by itself unless you switch on "Automatic start":
then, when a paired phone's Bluetooth connects to the car, it listens
for that phone only, at once; the phone app calls it. If the phone has
not called, the head unit calls the phone itself once Android Auto is up
(or after a minute), 3 tries at most. It stops when the phone
disconnects. Switched on while a phone is connected already, it asks the
car's own hands-free unit which phone that is (read only). With it off,
nothing runs until you press "Start listening" (HMG-API's car on/off
events only wake the app for a moment to note them in its log). It never
turns Bluetooth on or off, scans, pairs, or changes Bluetooth settings.
Before the head unit shuts down, and when the car is parked (off, in P,
driver out), it tells the connected phone it is closing and stops; until
the car is back nothing starts again. When the car is back (unparked,
woken, Android Auto up) it calls that phone back, 3 tries at most; never
a phone whose owner pressed Disconnect, until it connects again.
Do everything parked.

Coming from 0.2.0 (the NEMESIS package)
0.2.0 was a NEMESIS package; 0.3.0 and later are an HMG-API mod only.
Uninstall the old one first: NEMESIS Manager > My Packages > Gen5W Bridge
POC > Uninstall. It is the same app: uninstalling the package after
installing the mod would remove the mod's app too.

Install with HMG-API (1.1.0 or later)
1. Unzip gen5w-bridge-hmgapi-stick-<version>.zip onto the top level of a
   USB stick (HMGAPI/updates/ and README-BRIDGE-POC.txt at the root).
2. Plug it in, open the HMG-API app > Check USB updates, and tap Gen5W
   Bridge POC. HMG-API warns about a mod whose author is not on its
   trusted list; install mods only from authors you trust.
3. Go back to the main screen and tap Apply changes. If HMG-API asks for
   a restart, turn the car off and on again.
4. Open it: the Bridge POC tile in the app menu.

The test screen
- Left: Start listening, Stop, Connect to a phone..., Automatic start,
  Check crypto, Refresh probe, Save to USB, Close screen.
- Stop tells a connected phone first, then ends the session.
- Check crypto lists what this head unit's encryption can do (for the
  next version's pairing) into the report; it makes one test key in the
  app's own keystore and deletes it again.
- Start after Stop also calls the phone back.
- Right: SERVER / SESSION / AUTO / REVERSE / CALLBACK / PROCESS status,
  the probe (what Android and HMG-API report; read only) and the log.
- Close screen (and Back) puts the screen behind; a started listener
  goes on, and Stop ends it. While anything runs, the app keeps a
  notification ("Bluetooth link for the phone app") to ask Android to keep
  it; this head unit does not honour that, but in the car tests the app
  lived on with its screen closed. (0.4.0 and 0.4.1 crashed when their
  screen was closed: this head unit does not let an app close its own
  screen the usual way.)
- Restart the head unit once after installing the mod, even if HMG-API
  does not ask: Android Auto's events may only arrive after a restart.

Phone side
Install bridge-poc-phone-<version>.apk on the phone (allow installing
from this source when Android asks), open "Bridge POC", allow "Nearby
devices", tap Choose car and pick the car's entry among the paired
devices. Keep the phone app in front with the screen on during a test:
this test app does not run in the background. When the car closes the
link, the phone says why ("the car is parked", "the head unit is shutting
down"). With "Stay connected" on, the phone reconnects by itself while the
app is in front: it calls the car when the car's Bluetooth connects or
the phone's own Bluetooth comes back on, waits for the car to call back
after the car's goodbye, calls again for a minute after the link drops,
and stops when the car's Bluetooth goes. With it off, it does not try
again by itself.

The tests are in docs/test-plan.md in the source ("Run 3").

Save to USB
Writes BRIDGE/<time>/ to the stick: report.txt (status and probe; device
names left out, Bluetooth addresses shortened to the last byte), the
app's log, and system.txt: the head unit's own log lines that name the
app (when Android started or ended it, and why), as the system wrote
them. Android does not let the app write to the stick itself, so the
mod's small save-usb script copies those files there as root, only when
you press Save to USB (its log: HMG-API app > Logs). It is still about
your car: share it only where you mean to.

Uninstall
In the HMG-API app, tap Remove under Gen5W Bridge POC, confirm, then Apply
changes. The app and its log are removed; nothing else was changed.

Source and issues: https://github.com/alexkozler/Gen5W-BT-Bridge
