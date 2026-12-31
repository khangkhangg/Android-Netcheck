# Netcheck

Netcheck is a free Android app that shows which apps on your phone talk to which countries and servers, and lets you block them. It also compares your apps with public spyware lists and warns you about spam calls. It is made by Khang, [www.vietnamcos.com](https://www.vietnamcos.com).

You need Android 10 or newer. There is no root access to set up and no account to create.

## Download

1. On your phone, open [Netcheck-2.0.apk](https://github.com/khangkhangg/Android-Netcheck/raw/builds/Netcheck-2.0.apk).
2. Tap the downloaded file, then Install. If Android asks, allow your browser to install apps.

## What it does

### Internet traffic

- Lists the connections of each app, with the server, country, network owner, data size and whether the connection was encrypted.
- Shows how much data each app sent and received while Netcheck was watching.
- Blocks one app, or only its Wi-Fi or mobile data. While an app is blocked, pings and messages without an app name are blocked too, because Android does not tell who sent them.
- Records one app for up to 5 minutes into a file in Download, so you can see what it sends.
- Blocks a country or a server for every app.
- Blocks known malware servers and asks you about them. This is on from the start.
- Stops suspicious downloads, then asks you. This covers app and program files sent without encryption. It also covers more than 1 MB from a new server when the app is not from a store and may install other apps.
- Gives new apps from outside a store no internet until you allow them, and scans them first.
- Remembers your answer for each app and server.
- Blocks ads and trackers for all apps or only the apps you choose. This is on from the start.
- Blocks ad and tracking servers that hide behind another name.
- Lists every blocked server with the reason. You can allow one for an hour, for one app or for every app, and undo it later.
- Looks for suspicious servers that are on no list. The smart engine adds up warning signs, such as large uploads while the screen is off. It only records for the first 7 days, then asks you at most 3 times a day. It never blocks on its own.
- Can also block all new apps until you allow them, and unencrypted web connections.

Blocking works only while Netcheck is watching. It starts again by itself after an update. To leave no gap, turn on Android's VPN lock. Settings, VPN lock shows the steps.

### VPN

Netcheck can send your apps through your own WireGuard or OpenVPN server and check their traffic at the same time. Add a setup in Settings, VPN from a file, a QR code or copied text. This works with the WireGuard server of a GL.iNet router, also with obfuscation, and with VPN services that offer a WireGuard file. OpenVPN needs an `.ovpn` file that has everything in one file. See [docs/VPN.md](docs/VPN.md).

You can sign in to AirVPN, AzireVPN and Private Internet Access in Netcheck and choose a city. IVPN and Mullvad work the same way but are experimental, because these companies do not officially support it. For Surfshark, Proton VPN, NordVPN and Windscribe, Netcheck shows the steps to get a setup file. Netcheck is not made or supported by any of these companies.

While the VPN is on, the Status screen shows the location and provider that websites see. The page of the VPN compares it with your location without the VPN, so you can tell if it works.

### Hotspot

Android sends hotspot traffic around every VPN app. Turn on the proxy in Settings, Hotspot, then enter its server and port in the Wi-Fi settings of each device. Netcheck then blocks ads and dangerous servers for these devices, counts their data and sends it through your VPN, if that VPN carries all internet traffic.

- Apps that ignore the proxy settings go around it, with your normal location. Games, calls and other UDP traffic do too.
- Only devices on the hotspot can use the proxy. They cannot reach this phone or private networks through it.
- Netcheck lists the servers that they contact, so tell the people who use your hotspot.

### Tailscale

Netcheck can connect to your Tailscale network, so you can reach your own devices while it checks traffic. This is off until you turn it on in Settings, VPN. Ping, exit nodes, subnet routes and Taildrop are not supported. Netcheck is not made or supported by Tailscale Inc.

### Apps

- Compares installed apps with public lists of spyware, stalkerware and malware.
- Points out risky signs, such as an app that can read your screen, has no icon or did not come from a known app store.
- Adds all warning signs of an app to a risk score from 0 to 100. High risk starts at 65.
- Points out apps that upload a lot while the screen is off, or contact a server at regular times.
- Alerts you when an app gets access to your screen, your notifications or phone controls.
- Shows the trackers inside an app and the permissions it has.
- Watches new apps for 1, 2 or 6 months. Netcheck learns what is normal in the first week online. Then it checks new servers, large uploads and new access, and tells you.
- Checks an APK before you install it. Open the file with Netcheck, or use Spyware scan, Check an app file. You see list matches and what the app could ask for, then install it with or without internet.

- Shows the version of Android System WebView, which apps use to show web pages. The Status screen offers the update when it is an old version or had no update for 90 days.

### Calls

- Shows the country of a caller, and the region when the number reveals it.
- Warns about numbers on public spam lists.
- Warns about numbers of an impossible length, 3 calls from one number in an hour, and one short ring from abroad.
- Blocks numbers, countries, calls from abroad and known spam numbers. Lists that are less certain only warn.
- Imports numbers to block from a text or CSV file, up to 5,000 at a time.

Android asks you to make Netcheck your caller ID and spam app before it can check calls.

### Backup and app lock

- Saves your settings, rules, blocked numbers and WireGuard setups to a file, and restores them on this or another phone. The file always has a password, because it contains VPN keys. History, alerts, watch profiles and the Tailscale sign-in are not in it.
- Can ask for your fingerprint, face or phone PIN before it opens. This is off until you turn it on. Netcheck then locks when the screen turns off, or 1 minute after you leave it. Blocking continues while it is locked, and the buttons on alerts still work.

### Reports

Netcheck prepares a report, and you send it yourself.

- Spam calls can go to 156 in Vietnam, 33700 in France or 7726 in the UK by text message.
- For Germany, Spain and the US, Netcheck copies the details and opens the official page. You can block the number in the same place.
- Suspicious apps can go to Google's malware form, or to a public stalkerware list on GitHub.

## What it cannot do

- Android allows 1 VPN at a time. Netcheck uses that place to check traffic on the phone, so it cannot run together with another VPN app. WireGuard and Tailscale are built in for this reason.
- It cannot check or protect hotspot traffic that does not use its proxy.
- It cannot read encrypted content. It shows where the data goes, not what is inside.
- It cannot recognize a malicious file in an encrypted download, and it cannot stop an installation that another app starts. Downloads that an app hands to Android's download manager show up as Download Manager, without the name of the app.
- It does not show traffic inside your home network, such as to a printer.
- A clean scan does not prove that your phone is safe. New or custom spyware may not be on any public list. The risk score can also flag a safe app, because backup and remote control apps behave in similar ways.
- Ads that come from the same server as the content still show, such as in YouTube, and websites can show an empty box where an ad was. Blocking ads can also break some apps.
- Spam lists cover only the US, Germany, Turkey and Chile. There is none for Vietnam, because no open list was found.
- The short ring warning needs Android 11 or later.
- Callers can fake the number you see. Netcheck cannot check calls that hide their number.

## Privacy

Netcheck has no server of its own, no account, no ads and no analytics. Connection records, call records and scan results stay on your phone. You choose to keep connection and call records for 1, 7 or 30 days.

These are the times when Netcheck itself uses the internet or passes data on:

- **List updates.** The phone downloads the lists straight from their public sources, once a day or once a week. The FCC list comes from a daily copy in this repository, because the FCC site refuses some countries. Those sites get your IP address, as with any download, and the name "Netcheck" with its version. They get nothing about your apps, traffic or calls.
- **DNS lookups.** DNS turns a name such as example.com into an address. Your apps' lookups go to the DNS servers of your network, as they would without Netcheck. If the network gives none that Netcheck can use, they go to Quad9, a public DNS service at `9.9.9.9`.
- **Tailscale.** While it is on, Tailscale's servers get your account, the device name, system version, public keys and network addresses. While it is off, nothing contacts Tailscale.
- **Your own VPN.** While it is on, the VPN server gets the traffic of your apps.
- **The location check.** While your VPN is connected, the Status screen asks get.geojs.io through the VPN where you are. The page of the VPN also asks without the VPN, so that site then sees both IP addresses.
- **The VirusTotal link.** When you tap it, your browser sends the fingerprint of the app file to VirusTotal.
- **The "Ask DNS server" button.** When you tap it on a connection, the address of that server goes to your DNS server to find its name.
- **Reports, links and shared files.** Reports leave the phone only when you send them. The GitHub report is different in one way: GitHub gets the app's name, package name and file fingerprint as soon as you open the page.

For unencrypted web requests, Netcheck saves up to the first 512 characters on the phone so that you can see what was sent. It hides sign-in headers and cookies, but the rest can be private. A raw traffic or debug recording is not cleaned this way, so be careful who you share it with.

## Public lists

| Used for | Sources |
| --- | --- |
| Country and owner of a server | DB-IP |
| Ads and trackers | HaGeZi, hostsVN, AdGuard, IzzyOnDroid |
| Dangerous servers | HaGeZi, hostsVN, CERT Polska, Taiwan police, Spamhaus, Echap, MVT |
| Spyware, malware and risky loan apps | Echap, MVT and Amnesty International, AndroDR, ESET, MALVORA, PRODAFT, CERT-AGID, Lookout, Volexity, Cisco Talos, LoanWatch |
| Spam calls | FCC, FTC complaints mirror, Bundesnetzagentur, Turkish Spam Numbers, SpamChile |

See [docs/SOURCES.md](docs/SOURCES.md) for links, licenses and the lists that were left out.

## Build and install

You need these tools:

- JDK 21
- Android SDK Platform 37
- Android NDK 28.2.13676358
- CMake 3.22.1

Gradle 9.9.4 downloads itself on the first build. The app supports `arm64-v8a` and `x86_64` devices.

1. Clone the repo.

   ```
   git clone https://github.com/khangkhangg/Android-Netcheck.git
   cd Android-Netcheck
   ```

2. Set `ANDROID_HOME` to your Android SDK folder, or open the project in Android Studio, which does this for you.

3. Build the debug app. On Windows, use `gradlew.bat` instead of `./gradlew`.

   ```
   ./gradlew assembleDebug
   ```

4. Turn on USB debugging on the phone, connect it and install the app.

   ```
   adb install app/build/outputs/apk/debug/app-debug.apk
   ```

If Windows reports that a path is too long, add `-PoutDir=C:/nc`. The build then goes to that folder instead of `app/build`.

Run the tests with `./gradlew testDebugUnitTest`.

### Add the VPN library

The libraries for WireGuard, Tailscale and OpenVPN are on the [builds branch](https://github.com/khangkhangg/Android-Netcheck/tree/builds) because of its size. Copy its `jniLibs` folder to `app/src/main/`, or build them yourself with [docs/TAILSCALE.md](docs/TAILSCALE.md) and `ovpn/build.sh`. Without it the app still works, but the VPN switches show an error.

### Sign a release with your own key

Debug builds need no key of yours. Without one, `./gradlew assembleRelease` makes an unsigned APK, which Android does not install.

1. Create a key in the project folder. The file name and alias must be exactly these.

   ```
   keytool -genkeypair -keystore netcheck.keystore -alias netcheck -keyalg RSA -keysize 4096 -validity 10000
   ```

2. Create `signing.properties` next to it with this single line. The key and the keystore must have the same password.

   ```
   password=YOUR_PASSWORD
   ```

3. Run `./gradlew assembleRelease`.

Git ignores both files. Keep a backup of the key, because Android accepts an update only when it has the same key.

## License and credits

Netcheck is under the [GNU General Public License v3](LICENSE).

- The traffic engine comes from [NetGuard](https://github.com/M66B/NetGuard) by Marcel Bokhorst, GPLv3, changed for Netcheck in December 2026. The changes are marked "Netcheck" in the code.
- Tailscale support uses open source code by [Tailscale Inc and contributors](https://github.com/tailscale/tailscale), BSD-3-Clause.
- WireGuard support uses [amneziawg-go](https://github.com/amnezia-vpn/amneziawg-go), MIT.
- OpenVPN support uses [OpenVPN 3](https://github.com/OpenVPN/openvpn3), MPL-2.0, with [Mbed TLS](https://github.com/Mbed-TLS/mbedtls), Apache-2.0.
- QR codes are read with [ZXing](https://github.com/zxing/zxing), Apache-2.0.
- The IPv6 header check follows [TrackerControl](https://github.com/TrackerControl/tracker-control-android).
- Phone number data comes from Google's [libphonenumber](https://github.com/google/libphonenumber).
- [IP Geolocation by DB-IP](https://db-ip.com).
- The other lists are credited in [docs/SOURCES.md](docs/SOURCES.md).
