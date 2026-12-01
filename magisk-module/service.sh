#!/system/bin/sh
MODDIR="${0%/*}"

# Wait until boot completes before starting high-priority audio engine daemon
while [ "$(getprop sys.boot_completed)" != "1" ]; do
  sleep 2
done
sleep 2

mkdir -p /data/adb/belial_voice /data/local/tmp/belial_models
chmod 0755 /data/adb/belial_voice /data/local/tmp/belial_models

# Launch belial_audiod with bundled libonnxruntime.so on LD_LIBRARY_PATH
pkill -f belial_audiod 2>/dev/null || true
if [ -x "$MODDIR/bin/belial_audiod" ]; then
  LD_LIBRARY_PATH="$MODDIR/lib:/system/lib64" nohup "$MODDIR/bin/belial_audiod" >/data/local/tmp/belial_audiod.log 2>&1 &
fi
