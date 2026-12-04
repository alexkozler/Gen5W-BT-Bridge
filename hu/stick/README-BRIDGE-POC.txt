Gen5W Bridge POC 0.2.0 (NEMESIS package "gen5w-bridge-poc") - a test, not a feature
====================================================================================

What it is
A Phase 1 test for a future phone-to-car bridge. It answers one question:
can an ordinary app on this head unit open its own Bluetooth RFCOMM
service, and can a phone app reach it while Android Auto keeps working?

It reads no car data and sends no commands. It opens no network port.
It does not start by itself unless you switch on "Automatic start":
then it listens while a paired phone is connected to the car (starting
30 s after the phone connects), accepts only that phone, and stops when
the phone disconnects. With it off, nothing runs until you press "Start
listening". It never turns Bluetooth on or off, scans, pairs, or changes
Bluetooth settings.
Do everything parked.

Install (NEMESIS 1.16.8 or later)
1. Unzip gen5w-bridge-poc-stick-<version>.zip onto the top level of a USB
   stick (NEMESIS.data, README-BRIDGE-POC.txt and packages/ at the root).
2. With the car on and Android running, plug the stick in and confirm the
   install. No restart is needed.
3. Open it: NEMESIS Manager > My Packages > Gen5W Bridge POC > Launch.

The test screen
- Left: Start listening, Stop, Connect to a phone..., Automatic start,
  Check crypto, Refresh probe, Save to USB, Close screen.
- Check crypto lists what this head unit's encryption can do (for the
  next version's pairing) into the report; it makes one test key in the
  app's own keystore and deletes it again.
- Right: SERVER / SESSION / AUTO / REVERSE status, the Bluetooth probe (what
  Android reports about the adapter and paired devices; read only) and the
  log.
- Close screen leaves a started listener running; Stop ends it.

Phone side
Install bridge-poc-phone-<version>.apk on the phone (allow installing
from this source when Android asks), open "Bridge POC", allow "Nearby
devices", tap Choose car and pick the car's entry among the paired
devices. Keep the phone app in front with the screen on during a test:
this test app does not run in the background.

The tests are in docs/test-plan.md in the source. In short:
1. Head unit: Start listening. SERVER should say LISTENING. If it says
   FAILED, that is the main result: Save to USB and stop there.
2. Phone: Connect, then Ping x20. Both screens count the requests.
3. Again with wired Android Auto running, then with wireless.
4. If listening failed on the head unit: phone Listen (car connects),
   then head unit Connect to a phone... and pick the phone.

Save to USB
Writes BRIDGE/<time>/ to the stick: report.txt (status and probe; device
names left out, Bluetooth addresses shortened to the last byte) and the
app's log. It is still about your car: share it only where you mean to.

Uninstall
NEMESIS Manager > My Packages > Gen5W Bridge POC > Uninstall. The app and
its log are removed; nothing else was changed.
