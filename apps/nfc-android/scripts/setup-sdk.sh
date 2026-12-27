#!/usr/bin/env bash
set -euo pipefail

# 可复现的 Linux/WSL Android 命令行环境。Android Studio 用户可跳过此脚本，
# 在 SDK Manager 中安装同样的包。
SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
TOOLS_VERSION="15859902"
TOOLS_URL="https://dl.google.com/android/repository/commandlinetools-linux-${TOOLS_VERSION}_latest.zip"

mkdir -p "$SDK_ROOT/cmdline-tools"
tmp_dir="$(mktemp -d)"
trap 'rm -rf "$tmp_dir"' EXIT

if [[ ! -x "$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager" ]]; then
    if [[ -e "$SDK_ROOT/cmdline-tools/latest" || -L "$SDK_ROOT/cmdline-tools/latest" ]]; then
        echo "已有命令行工具目录，请检查 sdkmanager 的安装或执行权限" >&2
        exit 1
    fi
    curl --fail --location --retry 3 "$TOOLS_URL" -o "$tmp_dir/tools.zip"
    mkdir -p "$tmp_dir/tools"
    unzip -q "$tmp_dir/tools.zip" -d "$tmp_dir/tools"
    mv "$tmp_dir/tools/cmdline-tools" "$SDK_ROOT/cmdline-tools/latest"
fi

export ANDROID_SDK_ROOT="$SDK_ROOT"
export PATH="$SDK_ROOT/cmdline-tools/latest/bin:$SDK_ROOT/platform-tools:$PATH"
sdkmanager --sdk_root="$SDK_ROOT" --licenses
sdkmanager --sdk_root="$SDK_ROOT" \
    "platform-tools" \
    "platforms;android-35" \
    "build-tools;35.0.0"

cat <<EOF
Android SDK ready: $SDK_ROOT
Export these variables in your shell:
  export ANDROID_SDK_ROOT="$SDK_ROOT"
  export ANDROID_HOME="$SDK_ROOT"
  export PATH="\$ANDROID_SDK_ROOT/cmdline-tools/latest/bin:\$ANDROID_SDK_ROOT/platform-tools:\$PATH"
EOF
