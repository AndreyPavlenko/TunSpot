# TunSpot

[![Download APK](https://img.shields.io/badge/Download-APK-2ea44f?style=for-the-badge&logo=android&logoColor=white)](https://github.com/AndreyPavlenko/TunSpot/releases/latest)
[![Donate](https://img.shields.io/badge/Donate-PayPal-0070ba?style=for-the-badge&logo=paypal&logoColor=white)](https://www.paypal.com/donate/?hosted_button_id=NP5Q3YDSCJ98N)

TunSpot shares your Android phone's active VPN connection over a Wi-Fi hotspot without root access and without proxy configuration on connected devices.

## Features

- **Zero-config clients**: Laptops, tablets, and car head units connect to the Wi-Fi hotspot normally with transparent L3/L4 routing (TCP, UDP, ICMP, and DNS).
- **Rootless**: Uses a privileged `ShellServer` started via Wireless ADB (or USB ADB) together with a native C++/lwIP TUN engine.
- **Fail-closed**: Monitors the active VPN and stops routing if the VPN disconnects.
- **Live telemetry & diagnostics**: Displays ShellServer, VPN, and hotspot status, connected client count, RX/TX traffic, active TCP/UDP/ICMP sessions, and diagnostic logs.

## Requirements

- Android 13 or higher (`arm64-v8a` or `armeabi-v7a`)
- An active VPN app on the phone
- **Developer options → Wireless debugging** enabled (or a PC with `adb`)

## Setup & Usage

### 1. Install

Download the latest APK from [GitHub Releases](https://github.com/AndreyPavlenko/TunSpot/releases/latest) and install it on your phone.

### 2. Pair Wireless ADB (one-time)

1. Open Android **Settings → Developer options** and enable **Wireless debugging**.
2. Open TunSpot and tap **Pair Wireless ADB**.
3. In **Wireless debugging**, tap **Pair device with pairing code**.
4. Enter the 6-digit pairing code in the TunSpot notification (or via **Enter code** in the app).

**PC fallback**: Connect your phone to a computer with `adb` and run:

```bash
./scripts/start-shell-server.sh
```

### 3. Start Routing

1. Connect your VPN app. Make sure TunSpot is **not** excluded in the VPN's split-tunneling settings.
2. In TunSpot, confirm **ShellServer** is connected (if stopped, enable **Wireless debugging** and tap **Start Server**).
3. Tap **Start Router**.
4. Connect your other devices to the phone's Wi-Fi hotspot. No proxy settings are required.

## Troubleshooting

- **VPN not detected**: Verify your VPN is connected and TunSpot is not excluded from the VPN tunnel.
- **Diagnostics**: Open **Logs** in the app and tap **Run Diagnostics** to inspect ShellServer, Wireless ADB, VPN, and native engine state, or copy/share the log output.

## Building from Source

```bash
./gradlew assembleRelease
```

## License

Licensed under the [GNU General Public License v3.0](LICENSE). See [THIRD-PARTY-LICENSES.md](THIRD-PARTY-LICENSES.md) for third-party notices.
