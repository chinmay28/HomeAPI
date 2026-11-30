# HomeAPI on Android

The HomeAPI app puts HomeAPI on an Android phone. It works one of two ways, and
you can switch between them at any time with one tap:

| Mode | What runs where | Use it when |
|---|---|---|
| **Connect to a server** | HomeAPI runs on another machine — a Raspberry Pi, a desktop, a server. The phone opens its web GUI, as a browser would. | You already run HomeAPI at home and want it on your phone, or scripts and displays need its REST API. |
| **Run on this phone** | HomeAPI is a native app on the phone, with its own database in the app's private storage. No server runs. | You want a HomeAPI with no other machine. |

How the app is built is in [`apps/android/README.md`](../apps/android/README.md).

## Install the app

Every [release](https://github.com/chinmay28/homeapi/releases) attaches it as
`homeapi.apk`, and the latest is always at:

```
https://github.com/chinmay28/homeapi/releases/latest/download/homeapi.apk
```

Open that address on the phone, download the APK, and open it. Android asks once
to let your browser install apps; allow it. A newer release installs over the
old one, keeping your settings and the phone's data. It needs Android 10 or
newer, on any processor.

## The first screen

The app asks where your HomeAPI is.

- **Connect to a server.** Type the server's address — `192.168.1.20`,
  `pi.local`, or `https://home.example.com` — or tap **Find on this network**,
  which lists every HomeAPI server that answers on your Wi-Fi. An address with no
  `http://` or `https://` means `http://` on HomeAPI's own port, 9999.
  Discovery needs a server not started with `--discovery-port 0`, with UDP port
  9998 open.
- **Run on this phone.** The app opens its own HomeAPI, empty and ready for
  entries.

The app's version is in small text under **Continue**. The round badge at the
bottom is the developer's mark; tap it to see it full screen. Later launches go
straight to the mode you chose.

## Switching between the two

Switching is instant and loses nothing: the phone's entries stay on the phone
and the server's address stays in the settings, so each mode comes back
exactly as you left it.

- **On this phone**, the app bar always says *On this phone*; its **⋮** menu has
  **Use server pi.local:9999** (or **Use a server**, if none is set yet).
- **On a server**, a slim bar above the server's page names the server and has
  **Use this phone**.
- **Long-press the app's icon** for **Switch to server** / **Switch to phone**.
- **App settings** has the same switch, as **Run on this phone**.

If no server address is set yet, switching to the server first asks for one
(with **Find on this network**); **Back** leaves you on the phone, unchanged.

## Run on this phone

The phone's HomeAPI has the web GUI's screens, names and colours, light or dark:

- **Dashboard** — featured stats (**Customize stats**: total entries,
  categories, the largest category, a category's count, or an entry's value),
  and the categories, each opening its entries.
- **Entries** — filter by category, search keys and values, fifty to a page;
  the **+** button opens the new-entry form. With a filter or search set,
  **Delete all … matching** removes every entry it matches, after saying how
  many.
- **Entry detail** — the entry's id, category, key, value (JSON shown formatted
  and marked **JSON**), and when it was created and updated; **Edit** and
  **Delete**.
- **Settings** — appearance (system, light, dark), the switch to a server,
  **Export Data** and **Import Data**.

Values behave exactly as on a server: a value is kept byte for byte as you type
it, JSON objects and arrays are recognised as JSON (and can be reformatted with
**Format JSON**), and the same key may be used in different categories but only
once in each.

### Moving data between the phone and a server

**Export Data** saves `homeapi-export-<date>.json` wherever you choose — the
same file a server's Settings → Export makes. **Import Data** reads such a file
(from the phone's storage, Drive, a USB stick…), merging (skip entries that
exist) or replacing (overwrite their values). So moving data is an export on one
side and an import on the other, either way round. As on a server, imported
entries are dated when they are imported.

### Where the data lives

In the app's private storage, which no other app can read and Android's backups
leave out. **Uninstalling the app deletes it** — export first.

If you used an earlier version's *Run HomeAPI on this phone*, which ran the
HomeAPI server on the phone, your entries are carried over the first time the
new version opens, with their ids and dates; the old database file is kept, not
deleted.

### Not in the phone app yet

- **The REST API.** Nothing on the phone listens on the network, so scripts,
  `curl` and other devices cannot reach the phone's entries. Earlier versions
  could ("Serve other devices", by running the server on the phone); if you
  need an API, run HomeAPI on a server — a Raspberry Pi is plenty — and connect
  to it.
- **The Minion 3 e-paper display**, which the server draws.
- **Being found** by other HomeAPI apps on the network (the phone is not a
  server).

## Connect to a server

The app shows the server's own web GUI, so everything a browser does, the app
does: entries, categories, search, the dashboard, the Minion 3 preview, export
and import.

- **Export** (Settings → Export) saves `homeapi-export-<date>.json` to
  *Downloads/HomeAPI*, with a message when it lands.
- **Import** opens Android's file picker.
- **App settings** on the server's Settings page (shown only inside the app)
  opens the app's own settings.
- **HTTPS with a private certificate.** If your server's certificate is from
  your own CA, install that CA in Android (*Settings › Security › Encryption &
  credentials › Install a certificate › CA certificate*); the app trusts it. A
  certificate nothing on the phone trusts is refused, not clicked through.
- **Plain HTTP** is allowed, as for HomeAPI on a home network.
- **Can't reach the server?** The app says so, with **Retry** and **App
  settings**. Check the phone is on the same network, or on your VPN.
- Links that leave the server open in the phone's browser.

## The home-screen widget

Long-press the home screen, choose **Widgets**, and drag **HomeAPI** out. It asks
for a key — `tickers`, say — and then shows that entry's value, exactly as
stored, from whichever HomeAPI the app is set to: the server, or the phone's own
entries. Tap it to read it again; Android also refreshes it every half hour, and
the app refreshes it when you switch modes or save an entry on the phone. On
launchers that offer it, long-press the widget to change its key. A key made
only of digits is an entry id, as in the API (`/api/entries/12`); the widget's
title shows which entry it found.

## Troubleshooting

| Symptom | What to do |
|---|---|
| **Find on this network** finds nothing | The server was started with `--discovery-port 0`, a firewall blocks UDP 9998, or the phone is on another network (guest Wi-Fi, mobile data). Type the address instead. |
| The widget says it cannot reach the server | Check the phone's network, then tap the widget. |
| **App settings** is missing from the server's Settings page | The server is older than the app. Use the bar above the page, or long-press the app's icon. |
| Scripts can no longer reach the phone | The phone no longer runs a server (see *Not in the phone app yet*). Export the phone's data, import it on a HomeAPI server, and point the scripts there. |
