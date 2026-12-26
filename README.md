# Signal Radar

Android scanner (built for the Galaxy S24 Ultra, works on Android 12+) that finds Bluetooth and Wi-Fi
devices around you, labels them by manufacturer, shows them on a radar, and flags Flock / ALPR cameras,
hidden cameras, camera glasses, body cams and trackers.

## Install
Open the **Releases** page on your phone, download the newest `SignalRadar-1.N.apk`, and open it.
Every push builds a new numbered release; new versions install over 1.74 and newer. Uninstall anything older first.

### Rooted phones
There's a second app, **Signal Radar Root**, for rooted phones only. It has its own release named *rooted phones only*, and the file is
`SignalRadar-ROOTED-PHONES-ONLY-1.N.apk`. It installs next to the normal app. See [The rooted app](#the-rooted-app).

## What it does
- **Radar** – live blips for BLE, classic Bluetooth and Wi-Fi devices. Distance comes from signal strength
  (Wi-Fi RTT when the access point supports it), shown as a range like "2–5 m" because walls and bodies move it
  a lot. Pick *Indoors* or *Outdoors* to match where you are, and tap *I'm 1 m away* on a device's page to
  calibrate it. *Auto* range fits the rings to what's nearby. Map bearings use coordinates. A sweep gives a temporary estimate only when recent readings have a distinct peak.
  Hollow dots indicate unknown direction. Tap a count to filter live Bluetooth and Wi-Fi devices.
- **Devices** – everything seen, with manufacturer (IEEE MAC registry, Bluetooth SIG company IDs, Wi-Fi WPS
  manufacturer/model), category, RSSI, estimated distance, raw advertising data.
- **Bluetooth details in plain words** – for a paired device, *Connect and read device info* lists its services and items by
  name, says what each one is for and shows the actual values. Values nobody has published how to read get clearly marked guesses,
  and you can give unknown codes your own names. It only reads. The maker, model and type a device reports are kept on the phone
  and used to name it in the list. Serial numbers stay covered until you tap *Show*.
- **GATT explorer** – the green card at the top of the Radar, Devices and Tools screens. Pick a paired or nearby Bluetooth LE device, or use the button near the top of its page. If a device can't be opened, the app says why and what to try. Read single items and their descriptors, watch live updates, send values
  (with a reply, without one, signed, or double-checked), and see or change message size (MTU), radio mode (PHY) and pace (connection
  priority). It also shows live signal, pairing state and the raw broadcast. Nothing is sent until you confirm it, and items that can update, reset or
  unlock a device need an extra tick. The session log leaves the phone only when you save or share it.
- **Phone as a Bluetooth device** (Tools) – the phone acts as a battery, heart rate strap, room sensor, text link or your own service,
  and shows who reads, watches or sends what. It runs only while its screen is in use.
- **Find** – big live RSSI, warmer/colder, Geiger-style beeper, direction sweep, Wi-Fi RTT ranging.
- **Threats**
  - Flock: MAC prefix `B4:1E:52` (Flock Safety), BLE manufacturer `0x09C8` (XUNTONG battery pack), Raven
    services `0x3100–0x3500`, `Flock-…` / `FS Ext Battery` / `Pigvision` names, plus weak community OUIs.
  - Hidden cameras: spy-cam hotspot names (V380, HDWiFiCam, LookCam, iCSee…), camera-maker OUIs, Bluetooth
    camera class, WPS camera models.
  - Camera glasses (Meta / Luxottica / Snap company IDs), body cams (Axon etc.), trackers (AirTag away from owner,
    Tile, SmartTag, Google Find Hub).
  - Police vehicles: an Axon fleet MAC, or a fleet-router MAC (Cradlepoint, Sierra Wireless, Peplink) together with a
    police-style network name. A fleet-router MAC alone is only shown as a mobile router, since buses, ambulances
    and stores use the same routers.
- **Tools**
  - *Scan this Wi-Fi for cameras*: ONVIF WS-Discovery, SSDP, and a port sweep (RTSP, Dahua 37777, XMeye 34567…)
    with banner grabbing.
  - *ALPR map*: license-plate cameras mapped by DeFlock / OpenStreetMap near you, shown on the radar with live
    distance and bearing.
  - *Lens finder*: flashlight + glint filter camera view; front camera for IR LEDs.

## HackRF One

Plug a HackRF One into the phone with a USB-C data cable and open the *HackRF One* card on the Radar, Devices or Tools screen. No root needed.
On OnePlus phones, first turn on OTG in the phone's settings. The app only listens: it has no transmit mode, keeps the antenna port's power off,
and doesn't decode sound, pictures or messages.

- **Look around** sweeps 1 MHz to 6 GHz about once a second, or a smaller part faster, and lists every signal that stands out with its place, width,
  strength and what usually lives there in the United States.
- **Analog video** transmitters (wireless cameras, video senders, racing drones) are recognised by their line rhythm, 15,734 or 15,625 lines a second,
  and show up under Threats. The picture isn't decoded.
- **Compare two places**: save what's on the air in one place, and whatever is much stronger in the next one stands out.
- **Walk towards it** follows one signal with a meter and a beeper, and turns the sensitivity down by itself when you get close.
- **Wait for short signals** notes chirps near 315, 345, 390, 433 and 915 MHz: when, where, how long and how strong, never what was sent.

Apart from analog video, what a signal is remains a guess from its place and shape, and the app says so. It can't find cameras that don't transmit, tell
Wi-Fi gadgets apart, or measure distance. The sweep, video and chirp detection are tested against a simulated HackRF (`app/src/sharedTest`), which the
emulator tests plug in over Android's real USB code.

The USB requests follow Great Scott Gadgets' [libhackrf](https://github.com/greatscottgadgets/hackrf). The code here is separate.

## USB Wi-Fi adapters

Plug a USB Wi-Fi adapter into the phone and open the *USB Wi-Fi adapter* card (always on Tools, on Radar and Devices once one is plugged in). No root and no
special kernel needed: the app brings its own drivers and talks to the adapter over Android's USB port.

- **Works with** MT7612U (Alfa AWUS036ACM and others), RTL8812AU, RTL8811AU, RTL8821AU, RTL8188EUS, RTL8192EU and RTL8192CU. Other adapters are named, and the
  app says that it can't use them.
- **Hears** access points on 2.4 and 5 GHz, hidden ones too, and what a normal scan never shows: the gadgets using them, such as a camera busy on somebody's
  Wi-Fi, the network names gadgets call out for, and floods of disconnect messages.
- **Walk towards it**: open a device from the adapter and it stays on that channel, so the meter and beeper follow it live.
- **Only listens.** The drivers have no code to send Wi-Fi frames, switch the adapter's automatic answers off or leave it without an address to answer for, and
  hold the send queues where the chip has them. The app looks at the start of each frame (who, how strong, what kind, and network names), and keeps none of the rest.

The drivers are tested against simulated adapters (`app/src/sharedTest`): what they write matches, step by step, what the Linux and FreeBSD drivers write to the
same simulated adapter, apart from the steps that are only about sending. The emulator tests also plug a simulated MT7612U in over Android's real USB code.

MediaTek's program for the MT7612U ships unchanged with the app. Its terms, and those of the Linux and FreeBSD drivers the register values come from, are in
[`LICENSE.txt`](app/src/main/resources/wifi/LICENSE.txt) and in the app under *Licences* on the adapter's screen.

## Profiles, saved scans and reports

1. Open History and select Home, Work or Vehicle, or create a profile. Device names and trusted IDs belong to that profile. Open a device to name it or mute its alerts. A rotating address can break the association.
2. Use Save scan to record the current fresh Bluetooth and Wi-Fi observations. Recording is manual. The local Room database keeps snapshots for 30 days and cleans them up at startup and hourly while open. Delete individual scans or clear a profile in History.
3. Select a scan and an earlier baseline in that profile. New, present and missing compare identifiers only. A change in dB compares two readings. It cannot prove movement or identity.
4. Save PDF or CSV through the Android document picker. Reports omit raw addresses, coordinates and advertised names. Profile names, custom labels, times and titles are included. Select a local destination to keep them on the phone. Exported files survive app deletion and history expiry.

Existing trusted IDs move to Home. Settings use DataStore. Scans, comparisons and aliases use Room and a ViewModel. Raw scan state stays in the scanner. The map is opt-in and sends precise coordinates to external providers when refreshed.

## Optional hardware

- From device details, tap Explain on device. Gemini Nano runs only where ML Kit reports it available. A model download requires a separate tap. Only fixed categories, signal bands and rule labels go into the prompt. The evidence summary works without a model.
- In Tools, enable UWB on two compatible Android 14+ devices supporting provisioned unicast. Choose Host on one and Join on the other. Type the host code on the joining phone and the joining address on the host. Keep both screens open, start Join first, then Host. Do not share pairing details publicly. Stop or leave the screen to end the session. This cannot range arbitrary Wi-Fi or Bluetooth devices.

## Where the Bluetooth names come from

`scripts/gen_gatt_names.py` builds `gatt_names.txt` from the Bluetooth SIG's public assigned numbers and Nordic Semiconductor's
[bluetooth-numbers-database](https://github.com/NordicSemiconductor/bluetooth-numbers-database). Names for Puffco's own codes come from
people who studied the device, listed in `GattMakers.kt`. They aren't confirmed by the maker, and the app says so.

## Limits (phone hardware)
- Apps can't put a phone's own Wi-Fi in monitor mode, so without a USB adapter they can't see Wi-Fi *clients* or probe requests, only access points
  and Bluetooth advertisers. Newer Flock firmware is mostly radio-silent, which is why the ALPR map is included.
- Android allows 4 Wi-Fi scans per 2 minutes per app. Turn off *Developer options → Wi-Fi scan throttling* for faster
  Wi-Fi updates.
- Location must be on for Android to return scan results.

## The rooted app
Everything above, plus **Root tools** on the Radar and Tools screens. Root is asked for when you first start one. They only observe: nothing
is transmitted, and nobody else's gadgets are touched. Code lives in `app/src/rooted`; the normal app contains none of it.

| Tool | What it does | What it changes while it runs |
| --- | --- | --- |
| Faster Wi-Fi scanning | Scans as often as every 5 s, also in the background | Nothing (battery saving is off for the app if you pick background) |
| Bluetooth traffic | Shows what the phone and its gadgets say to each other, with values explained | Android's Bluetooth log is on. Bluetooth restarts at start and stop |
| Paired devices | Chip, version and encryption strength from Android's own list | Nothing. Keys are never read |
| Listen to Wi-Fi | Access points and the gadgets using them, heard passively, and floods of disconnect messages | With the phone's own chip, Wi-Fi is off |
| Network traffic | Which servers this phone's apps talk to, and which gadgets announce themselves | Nothing |
| Wi-Fi link | Signal per antenna, real speed, busy channels | Nothing |
| Plugged-in radios | What's on USB and whether the kernel can use it | Nothing |

Everything is put back when a tool stops or the app closes. If the phone restarts in the middle, the app offers to put it back the next time.

Passive listening with the phone's own chip needs a kernel whose Qualcomm Wi-Fi driver allows it (`/sys/module/wlan/parameters/con_mode`). The
Snapdragon 865 phones' QCA6390 can do it, but many kernels hear one channel only or nothing, and a wrong one can restart the phone. The app checks and
says so first. For most phones a [USB Wi-Fi adapter](#usb-wi-fi-adapters) is the easier way.

Root runs one small helper (`RootHelper.kt`) that knows a fixed list of jobs and takes only fixed words and numbers, so nothing heard over the air
can end up in a root command.

## Build
GitHub Actions builds both apps on every push to `main` (`.github/workflows/build.yml`) and publishes a release for each. Only the normal app's is marked latest.
Vendor tables in `app/src/main/assets` are regenerated with `python3 scripts/gen_vendor_data.py`.
