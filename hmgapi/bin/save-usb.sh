#!/system/bin/sh
# Save to USB for the Gen5W Bridge head unit app: the mod's service "save-usb" (root; started only
# when the app asks, through HMG-API's daemon). Android does not let the app write to a USB stick on
# this head unit, so this copies the files the app staged in its cache/export/ folder to the stick
# and folder named in cache/export.request, after checking both, and answers in cache/export.result.
# Since 0.4.1 it also writes system.txt there: the lines of the head unit's own logs (logcat, the
# kernel log) that name this app, which say what ended its process and why (car run 2: it was ended
# within seconds of its screen closing). Only lines naming the app, nothing else of the logs.
# It does nothing else. The unit's shell: mksh with Android 4.4's toolbox (no sed, tr or head).
APP=/data/data/com.gen5w.bridge.hu/cache
REQ=$APP/export.request
RES=$APP/export.result

answer() {
    echo "$1" > "$RES"
    chmod 644 "$RES"
    echo "save-usb: $1"
}

[ -f "$REQ" ] || { answer "failed: no request"; exit 1; }
stick=
rel=
{ read -r stick; read -r rel; } < "$REQ"
case "$stick" in
    /mnt/media_rw/usb[0-9] | /mnt/media_rw/usb[0-9][0-9] | /storage/usb[0-9] | /storage/usb[0-9][0-9]) ;;
    *) answer "failed: not a USB stick path: $stick"; exit 1 ;;
esac
case "$rel" in
    BRIDGE/[0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9]_[0-9][0-9][0-9][0-9][0-9][0-9]) ;;
    *) answer "failed: not a BRIDGE/<time> folder: $rel"; exit 1 ;;
esac
mounted=0
while read -r dev mnt rest; do
    [ "$mnt" = "$stick" ] && mounted=1
done < /proc/mounts
[ $mounted = 1 ] || { answer "failed: $stick is not mounted"; exit 1; }
[ -d "$APP/export" ] || { answer "failed: nothing staged"; exit 1; }
mkdir -p "$stick/$rel" || { answer "failed: could not make $rel on $stick"; exit 1; }
n=0
for f in "$APP"/export/*; do
    # plain files only, never a link: the copy runs as root
    if [ -f "$f" ] && [ ! -L "$f" ]; then
        cp "$f" "$stick/$rel/" || { answer "failed: copying to $stick did not work"; exit 1; }
        n=$((n + 1))
    fi
done
# The head unit's own log lines naming the app: Android's (start, "has died", "Killing ... (adj N):
# reason", "Force stopping ... from pid N") and the kernel's (the low-memory killer names a process
# by the last 15 characters of its name, "gen5w.bridge.hu"). For a force stop, also which process
# asked for it.
sys="$stick/$rel/system.txt"
err="$APP/system.err" # a command's own errors, shown apart: an empty section must not hide a failure
{
    echo "Gen5W Bridge: the head unit's log lines that name the app (com.gen5w.bridge.hu), saved $(date)"
    echo
    echo "[logcat main, system and events buffers]"
    logcat -d -v time -b main -b system -b events 2>"$err" | grep 'bridge\.hu' || echo "(no line names the app)"
    [ -s "$err" ] && { echo "(logcat said:)"; cat "$err"; }
    echo
    echo "[kernel log]"
    dmesg 2>"$err" | grep 'bridge\.hu' || echo "(no line names the app)"
    [ -s "$err" ] && { echo "(dmesg said:)"; cat "$err"; }
    echo
    echo "[processes that asked for a force stop of the app]"
    logcat -d -v time -b main -b system 2>&1 | grep 'Force stopping.*bridge\.hu.*from pid ' | while read -r line; do
        pid=${line##*from pid }
        pid=${pid%%[!0-9]*}
        if [ -n "$pid" ] && [ -r "/proc/$pid/cmdline" ]; then
            name=
            read -r name < "/proc/$pid/cmdline"
            echo "pid $pid: $name"
        elif [ -n "$pid" ]; then
            echo "pid $pid: no longer running"
        fi
    done
} > "$sys" 2>&1
rm "$err" 2>/dev/null
sync
answer "saved $rel ($n files and system.txt)"
