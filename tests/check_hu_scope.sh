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
# Exported: the test screen, and the automatic-start receiver (the owner's decision, 2026-12-04: start
# with the connected phone). The receiver ships disabled and reacts to Bluetooth's ACL broadcasts only.
[ "$(grep -c 'android:exported="true"' "$M")" -le 2 ] || { echo "scope: only the test screen and AutoStart are exported"; fail=1; }
grep -A3 'android:name=".AutoStart"' "$M" | grep -q 'android:enabled="false"' || { echo "scope: AutoStart must ship disabled"; fail=1; }
actions=$(grep -o '<action android:name="[^"]*"' "$M" | sed 's/.*name="//; s/"$//' | LC_ALL=C sort -u | tr '\n' ' ')
[ "$actions" = "android.bluetooth.device.action.ACL_CONNECTED android.bluetooth.device.action.ACL_DISCONNECTED android.intent.action.MAIN " ] \
    || { echo "scope: unexpected intent actions in the manifest: $actions"; fail=1; }
# Bluetooth: secure sockets only, never change the car's Bluetooth settings, never scan or pair,
# no Broadcom/OEM Bluetooth classes (fixed strings)
for pat in listenUsingInsecure createInsecureRfcomm listenUsingRfcommOn 'createRfcommSocket('            '.enable()' '.disable()' startDiscovery cancelDiscovery setScanMode createBond removeBond setPin setName            'import com.broadcom' 'forName("com.broadcom' hfbtcm HfDevice; do
    hits=$(grep -rnF --include='*.java' -e "$pat" $SRC || true)
    if [ -n "$hits" ]; then echo "scope: '$pat' is not allowed in the head unit app:"; echo "$hits"; fail=1; fi
done
# no vehicle access, no network sockets, no /system writes, no mounts; root only for the USB copy
for pat in 'hmgapi.client' HmgApi 'vehicle(' MICOM 'mount ' setprop Runtime.getRuntime 'java.net.ServerSocket' 'new ServerSocket(' 'new Socket('            'FileOutputStream("/system' ; do
    hits=$(grep -rnF --include='*.java' -e "$pat" "$ROOT/hu/src" || true)
    if [ -n "$hits" ]; then echo "scope: '$pat' found in the head unit app:"; echo "$hits"; fail=1; fi
done
n=$(grep -rln 'ProcessBuilder' "$ROOT/hu/src" | wc -l)
[ "$n" -le 1 ] && grep -q 'ProcessBuilder(NEMESIS, "root", "-c"' "$ROOT/hu/src/com/gen5w/bridge/hu/UsbExport.java" || { echo "scope: root only in UsbExport"; fail=1; }
[ $fail = 0 ] && echo "head unit scope: ok (BLUETOOTH only, secure RFCOMM only, automatic start off by default, no settings changes, no vehicle access, root only for Save to USB)"
exit $fail
