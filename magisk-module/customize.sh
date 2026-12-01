#!/system/bin/sh
SKIPUNZIP=0

ui_print "================================================"
ui_print "  Belial Studio Pro v6.0 — Zygisk Audio Engine  "
ui_print "  C++17 Vocoder + ONNX AI + Full-System Native  "
ui_print "================================================"

if [ "$ARCH" != "arm64" ]; then
  abort "! 仅支持 arm64-v8a 设备 (检测到: $ARCH)"
fi

ui_print "- 设置守护进程与共享库权限..."
set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/bin/belial_audiod" 0 0 0755
set_perm "$MODPATH/service.sh" 0 0 0755
set_perm "$MODPATH/zygisk/arm64-v8a.so" 0 0 0644

mkdir -p /data/adb/belial_voice
chmod 0755 /data/adb/belial_voice
if [ ! -f /data/adb/belial_voice/scope.list ]; then
  cat <<'EOF' > /data/adb/belial_voice/scope.list
com.tencent.tmgp.sgame
com.tencent.tmgp.pubgmhd
com.tencent.mm
com.tencent.mobileqq
com.ss.android.ugc.aweme
com.discord
cn.soulapp.android
com.duowan.mobile
EOF
  chmod 0644 /data/adb/belial_voice/scope.list
fi

ui_print "- 安装完成！请重启设备并配合「贝利亚声卡 Pro v6.0」App 使用。"
