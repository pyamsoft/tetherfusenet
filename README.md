# TetherFuseNet

Share your Android device's Internet connection with other devices without needing Root.

## Get TetherFuseNet

### Google Play (Google Play APK)

#### Official releases are ONLY published to the Google Play Store.

[<img
src="https://play.google.com/intl/en_us/badges/images/generic/en-play-badge.png"
alt="Get it on Google Play"
height="80">](https://play.google.com/store/apps/details?id=com.pyamsoft.tetherfi)

### Unofficial Releases / Community Supported


#### FDroid (FDroid APK) (IzzyOnDroid Repository)

[<img
src="https://gitlab.com/IzzyOnDroid/repo/-/raw/master/assets/IzzyOnDroid.png"
alt="Get it on IzzyOnDroid"
height="80">](https://apt.izzysoft.de/fdroid/index/apk/com.pyamsoft.tetherfi)

#### OpenAPK (FDroid APK)

[<img
src="https://www.openapk.net/images/openapk-badge.png"
alt="Get it on OpenAPK"
height="80">](https://www.openapk.net/tetherfi/com.pyamsoft.tetherfi/)

#### Github Releases (FDroid APK)

or get the APK from the
[Releases Section](https://github.com/pyamsoft/tetherfusenet/releases/latest).

## Screenshots

### Hotspot Status

#### Status Overview

[<img
src="https://raw.githubusercontent.com/pyamsoft/tetherfi/main/art/screens/phone/main-light.png"
alt="Light Mode: Hotspot Status"
height="200">](https://raw.githubusercontent.com/pyamsoft/tetherfi/main/art/screens/phone/main-light.png)
[<img
src="https://raw.githubusercontent.com/pyamsoft/tetherfi/main/art/screens/phone/main-dark.png"
alt="Dark Mode: Hotspot Status"
height="200">](https://raw.githubusercontent.com/pyamsoft/tetherfi/main/art/screens/phone/main-dark.png)

### Hotspot Behavior

#### Operation Settings

[<img
src="https://raw.githubusercontent.com/pyamsoft/tetherfi/main/art/screens/phone/behavior-light.png"
alt="Light Mode: Operating Settings"
height="200">](https://raw.githubusercontent.com/pyamsoft/tetherfi/main/art/screens/phone/behavior-light.png)
[<img
src="https://raw.githubusercontent.com/pyamsoft/tetherfi/main/art/screens/phone/behavior-dark.png"
alt="Dark Mode: Operating Settings"
height="200">](https://raw.githubusercontent.com/pyamsoft/tetherfi/main/art/screens/phone/behavior-dark.png)

### Hotspot Active

#### In-App

[<img
src="https://raw.githubusercontent.com/pyamsoft/tetherfi/main/art/screens/phone/running-light.png"
alt="Light Mode: Hotspot On"
height="200">](https://raw.githubusercontent.com/pyamsoft/tetherfi/main/art/screens/phone/running-light.png)
[<img
src="https://raw.githubusercontent.com/pyamsoft/tetherfi/main/art/screens/phone/running-dark.png"
alt="Dark Mode: Hotspot On"
height="200">](https://raw.githubusercontent.com/pyamsoft/tetherfi/main/art/screens/phone/running-dark.png)

## What is TetherFuseNet

TetherFuseNet works by creating a Wi-Fi Direct legacy group and an HTTP proxy server. Other
devices can connect to the broadcasted Wi-Fi network, and connect to the Internet by
setting the proxy server settings to the server created by TetherFuseNet. You do not need a
Hotspot data plan to use TetherFuseNet, but the app works best with "unlimited" data plans.

### TetherFuseNet may be for you if:

- You want to share your Android's Wi-Fi or Cellular Data
- You have an Unlimited Data and a Hotspot plan from your Carrier, but Hotspot
  has a data cap
- You have an Unlimited Data and a Hotspot plan from your Carrier, but Hotspot
  has throttling
- You do not have a mobile Hotspot plan
- You wish to create a LAN between devices
- Your home router has reached the device connection limit

## How

TetherFuseNet uses a Foreground Service to create a long-running Wi-Fi Direct Network that
other devices can connect to. Connected devices can exchange network data between each other.
The user is in full control of this Foreground Service and can explicitly choose when to
turn it on and off.

TetherFuseNet is still a work in progress and not everything will work. For example, using the
app to get an open NAT type on consoles is currently not possible. Using TetherFuseNet for certain
online apps, chat apps, video apps, and gaming apps is currently not possible. Some services
such as email may be unavailable. General "normal" internet browsing should work fine - however,
it is dependent on the speed and availability of your Android device's internet connection.

To see a list of apps that are known to not work currently, see the
[Wiki](https://github.com/pyamsoft/tetherfusenet/wiki/Known-Not-Working)

### WireGuard tethering

On the main **Status** screen, enable **WireGuard tethering** to share through WireGuard.
HTTP and SOCKS are disabled while WireGuard is selected. Your proxy settings are reused when
you turn WireGuard off.
The phone forwards TCP and UDP from the encrypted tunnel using its existing internet connection.
The WireGuard listener starts and stops with the TetherFuseNet foreground service.

#### Companion setup

1. Install **TetherFuseNet Companion** on the Android device. Join the TetherFuseNet Wi-Fi and set
   its Wi-Fi proxy to **None**.
2. On the phone, select **Companion**, then **Pair device** while WireGuard tethering is running.
   Enter the eight-digit PIN in Companion, choose **Pair and connect**, and approve Android's VPN
   prompt. If automatic discovery fails, enter the phone IP address shown under **Companion**.
3. In Companion, choose **Open Android VPN settings**, select **TetherFuseNet Companion**, then turn
   on **Always-on VPN**. Leave **Block connections without VPN** off if the device should be able
   to use other Wi-Fi networks when the phone is away.

Companion keeps its private key on the Android device. It discovers the paired phone on Wi-Fi each time
it connects, including when the Wi-Fi Direct address changes. If the device suspends its network
stack during sleep, Companion checks the connection and rebuilds the tunnel on wake. Android's
Always-on setting lets the system relaunch the service if it stops.

#### Manual WireGuard clients

Select **WireGuard client**, then **Export .conf profile** on the phone. You can export before you
start sharing. The endpoint defaults to the phone’s last Wi-Fi Direct address or `192.168.49.1`
and can be edited before export. Import the file in a
[WireGuard client](https://www.wireguard.com/install/) and connect to the TetherFuseNet Wi-Fi with
its proxy set to **None**. Delete the exported copy after importing because it contains the
client's private key. Update the endpoint in the client if the Wi-Fi Direct address changes.

## Privacy

TetherFuseNet respects your privacy. TetherFuseNet is open source, and always will be. TetherFuseNet
will never track you, or sell or share your data. TetherFuseNet offers in-app purchases,
which you may purchase to support the developer. These purchases are never
required to use the application or any features.

## Development

TetherFuseNet is developed in the open on GitHub at:

[https://github.com/pyamsoft/tetherfusenet](https://github.com/pyamsoft/tetherfusenet)

If you know a few things about Android programming and want to help out with
development, you can do so by creating issue tickets to squash bugs, and
proposing feature requests.

APK builds also require Go 1.26.3 or later on `PATH` and Android NDK `28.2.13676358`.
Run `go test ./...` from `wireguard/native` to test the userspace gateway with a WireGuard peer.
The companion APK is built with `:companion:assembleDebug`.

## Wiki

The [Wiki](https://github.com/pyamsoft/tetherfusenet/wiki) is hosted on Github, but a versioned copy
exists in this repository in the `wiki/` folder. The `wiki/` is a submodule and can be updated via
`git submodule update --init --force`

## License

Apache 2

```
Copyright 2026 pyamsoft

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
```
