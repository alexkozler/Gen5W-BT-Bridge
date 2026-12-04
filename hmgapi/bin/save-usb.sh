#!/system/bin/sh
# Save to USB for the Gen5W Bridge head unit app: the mod's service "save-usb" (root; started only
# when the app asks, through HMG-API's daemon). Android does not let the app write to a USB stick on
# this head unit, so this copies the files the app staged in its cache/export/ folder to the stick
# and folder named in cache/export.request, after checking both, and answers in cache/export.result.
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
sync
answer "saved $rel ($n files)"
