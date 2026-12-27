#!/usr/bin/env bash
set -e

export ANDROID_HOME="/mnt/c/Users/Stanislav/AppData/Local/Android/sdk"
export ANDROID_NDK_HOME="/mnt/c/Users/Stanislav/AppData/Local/Android/sdk/ndk/28.2.13676358"
export GOROOT="/home/ard/go/pkg/mod/golang.org/toolchain@v0.0.1-go1.27.0.linux-amd64"
export PATH="$GOROOT/bin:/home/ard/go/bin:$PATH"
export GOMODCACHE="/mnt/c/Users/Stanislav/go/pkg/mod"
export GOTOOLCHAIN=local
export GOPROXY=off

cd /mnt/d/yptun/cores

TAGS="with_gvisor,with_dhcp,with_wireguard,with_utls,with_clash_api,with_quic,with_naive_outbound,with_openvpn"
VERSION="1.14.10"
LDFLAGS="-X github.com/sagernet/sing-box/constant.Version=${VERSION} -s -w -checklinkname=0"
OUTPUT="/mnt/d/yptun/YPtun/sharedUI/build/generated/cores/cores.aar"

gomobile bind \
    -target=android/arm,android/arm64,android/amd64 \
    -androidapi 21 \
    -tags "${TAGS}" \
    -trimpath \
    -ldflags "${LDFLAGS}" \
    -o "${OUTPUT}" \
    github.com/openlibrecommunity/olcrtc/mobile \
    github.com/sagernet/sing-box/experimental/libbox \
    github.com/samosvalishe/free-turn-proxy/freeturn \
    wg-turn-client/wdttmobile \
    masterdnsvpn-go/mdnsmobile \
    github.com/olc/awgproxy/awg \
    kazcores/sstp \
    kazcores/xraybridge

echo "BUILD SUCCESS: ${OUTPUT}"
