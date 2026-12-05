#!/bin/sh
# Keeps the head unit app inside its scope (docs/design.md sections 2, 12 and 14): Bluetooth echo
# and read-only diagnostics, nothing else. Fails the build when the manifest or the code reaches
# for more. Any change here is a scope decision for the project owner, not a build fix.
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
M=$ROOT/hu/AndroidManifest.xml
SRC="$ROOT/hu/src $ROOT/core/src"
fail=0
perms=$(grep -o 'uses-permission android:name="[^"]*"' "$M" | sed 's/.*name="//; s/"$//')
for p in $perms; do
    case "$p" in
        android.permission.BLUETOOTH) ;;
        *) echo "scope: the head unit app may only ask for BLUETOOTH, not $p"; fail=1 ;;
    esac
done
grep -q 'BOOT_COMPLETED' "$M" && { echo "scope: no start at boot (it starts with the phone's connection)"; fail=1; }
# Exported: the test screen; the automatic-start receiver (the owner's decision, 2026-12-04: start
# with the connected phone), which ships disabled and reacts to Bluetooth's ACL broadcasts only;
# HMG-API's Android Auto events, disabled with it; and HMG-API's car events, which only a sender
# holding DEVICE_POWER can reach (ADR 0007).
[ "$(grep -c 'android:exported="true"' "$M")" -le 4 ] || { echo "scope: only the test screen, AutoStart, AndroidAutoEvents and CarEvents are exported"; fail=1; }
grep -A3 'android:name=".AutoStart"' "$M" | grep -q 'android:enabled="false"' || { echo "scope: AutoStart must ship disabled"; fail=1; }
grep -A3 'android:name=".AndroidAutoEvents"' "$M" | grep -q 'android:enabled="false"' || { echo "scope: AndroidAutoEvents must ship disabled"; fail=1; }
grep -A3 'android:name=".CarEvents"' "$M" | grep -q 'android:permission="android.permission.DEVICE_POWER"' || { echo "scope: CarEvents must need DEVICE_POWER"; fail=1; }
actions=$(grep -o '<action android:name="[^"]*"' "$M" | sed 's/.*name="//; s/"$//' | LC_ALL=C sort -u | tr '\n' ' ')
[ "$actions" = "android.bluetooth.device.action.ACL_CONNECTED android.bluetooth.device.action.ACL_DISCONNECTED android.intent.action.MAIN hmgapi.intent.action.CAR_EVENT hmgapi.intent.action.PROJECTION " ] \
    || { echo "scope: unexpected intent actions in the manifest: $actions"; fail=1; }
# HMG-API's daemon: our own small client, used for two operations only (whoami for the report, and
# starting the mod's save-usb service); vehicle readings and commands are not used yet
calls=$(grep -rhoF --include='*.java' 'Hmgapid.call(' "$ROOT/hu/src" | wc -l)
allowed=$(grep -rhoE --include='*.java' 'Hmgapid\.call\(Hmgapid\.(WHOAMI|SERVICE_START, Hmgapid\.SAVE_USB_SERVICE)\)' "$ROOT/hu/src" | wc -l)
[ "$calls" = "$allowed" ] || { echo "scope: Hmgapid.call is only for WHOAMI and SERVICE_START SAVE_USB_SERVICE"; fail=1; }
n=$(grep -rlF --include='*.java' 'LocalSocketAddress' "$ROOT/hu/src" | wc -l)
[ "$n" -le 1 ] && ! grep -rlF --include='*.java' 'LocalSocketAddress' "$ROOT/hu/src" | grep -qv 'Hmgapid.java' \
    || { echo "scope: local sockets only in Hmgapid"; fail=1; }
# Bluetooth: secure sockets only, never change the car's Bluetooth settings, never scan or pair,
# no Broadcom/OEM Bluetooth classes (fixed strings)
for pat in listenUsingInsecure createInsecureRfcomm listenUsingRfcommOn 'createRfcommSocket('            '.enable()' '.disable()' startDiscovery cancelDiscovery setScanMode createBond removeBond setPin setName            'import com.broadcom' hfbtcm; do
    hits=$(grep -rnF --include='*.java' -e "$pat" $SRC || true)
    if [ -n "$hits" ]; then echo "scope: '$pat' is not allowed in the head unit app:"; echo "$hits"; fail=1; fi
done
# The one exception (the owner's decision, 2026-12-04): PhoneLookup asks Broadcom's hands-free unit
# which phone is connected, read only. Only that file names the class, by reflection, and only
# getProxy (bind), closeProxy (unbind) and isConnected (Android's own hidden BluetoothDevice
# method) are looked up by name; the device list comes from the public BluetoothProfile interface.
# No private reflection there, and the library is optional in the manifest.
LOOKUP=$ROOT/hu/src/com/gen5w/bridge/hu/PhoneLookup.java
for pat in 'com.broadcom.bt.hfdevice' HfDevice 'forName("com.broadcom'; do
    hits=$(grep -rnF --include='*.java' -e "$pat" $SRC | grep -v '/PhoneLookup.java:' || true)
    if [ -n "$hits" ]; then echo "scope: '$pat' is allowed in PhoneLookup.java only:"; echo "$hits"; fail=1; fi
done
[ "$(grep -oE 'com\.broadcom[A-Za-z0-9_.]*' "$LOOKUP" | LC_ALL=C sort -u | tr '\n' ' ')" = "com.broadcom.bt com.broadcom.bt.hfdevice.BluetoothHfDevice " ] \
    || { echo "scope: PhoneLookup.java may name com.broadcom.bt.hfdevice.BluetoothHfDevice only"; fail=1; }
methods=$(grep -oE 'getMethod\("[A-Za-z]+"' "$LOOKUP" | sed 's/getMethod("//; s/"$//' | LC_ALL=C sort -u | tr '\n' ' ')
[ "$methods" = "closeProxy getProxy isConnected " ] || { echo "scope: PhoneLookup.java looks up only getProxy, closeProxy and isConnected, not: $methods"; fail=1; }
for pat in getDeclared setAccessible getField 'getConstructor' 'newInstance'; do
    grep -qF -e "$pat" "$LOOKUP" && { echo "scope: '$pat' is not allowed in PhoneLookup.java"; fail=1; }
done
# Exactly that one element on one line (counted per element, not per line), or none.
libs=$(grep -o '<uses-library[^>]*>' "$M" | tr -s ' \n' ' ')
nlibs=$(grep -o '<uses-library' "$M" | wc -l | tr -d ' ')
case "$nlibs:$libs" in
    "0:"|'1:<uses-library android:name="com.broadcom.bt" android:required="false" /> ') ;;
    *) echo "scope: the only library allowed is com.broadcom.bt, optional, on one line: $libs"; fail=1 ;;
esac
# no vehicle access, no network sockets, no /system writes, no mounts; root only for the USB copy
for pat in 'hmgapi.client' HmgApi 'vehicle(' '"vehicle' MICOM 'mount ' setprop Runtime.getRuntime 'java.net.ServerSocket' 'new ServerSocket(' 'new Socket('            'FileOutputStream("/system' ; do
    hits=$(grep -rnF --include='*.java' -e "$pat" "$ROOT/hu/src" || true)
    if [ -n "$hits" ]; then echo "scope: '$pat' found in the head unit app:"; echo "$hits"; fail=1; fi
done
n=$(grep -rln 'ProcessBuilder' "$ROOT/hu/src" | wc -l)
[ "$n" -le 1 ] && grep -q 'ProcessBuilder(NEMESIS, "root", "-c"' "$ROOT/hu/src/com/gen5w/bridge/hu/UsbExport.java" || { echo "scope: root only in UsbExport"; fail=1; }
[ $fail = 0 ] && echo "head unit scope: ok (BLUETOOTH only, secure RFCOMM only, automatic start off by default, car events need DEVICE_POWER, no settings changes, no vehicle access, HMG-API's daemon for whoami and save-usb only, root only for Save to USB)"
exit $fail
