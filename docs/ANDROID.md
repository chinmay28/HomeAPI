# HomeAPI on Android

The HomeAPI app puts HomeAPI on an Android phone. It works one of two ways, and
you can switch between them at any time in the app's settings:

| Mode | What runs where | Use it when |
|---|---|---|
| **Connect to a server** (thin client) | HomeAPI runs on another machine — a Raspberry Pi, a desktop, a server. The phone opens it, as a browser would. | You already run HomeAPI at home and want it on your phone. |
| **Run HomeAPI on this phone** (full stack) | The whole server runs on the phone, with its database in the app's private storage. | You want a HomeAPI with no other machine — or a phone that scripts and displays on your Wi-Fi can read and write. |

Either way the app shows HomeAPI's own web GUI, so everything the browser does,
the app does: entries, categories, search, bulk delete, the dashboard, the
Minion 3 preview, export and import. This page covers what is different on a
phone. How it is built is in [`apps/android/README.md`](../apps/android/README.md).

## Install the app

Every [release](https://github.com/chinmay28/homeapi/releases) attaches it as
`homeapi.apk`, and the latest is always at:

```
https://github.com/chinmay28/homeapi/releases/latest/download/homeapi.apk
```

Open that address on the phone, download the APK, and open it. Android asks once
to let your browser install apps; allow it. A newer release installs over the
old one, keeping your settings and, in full-stack mode, your data.

It needs Android 10 or newer. Full-stack mode needs a 64-bit ARM phone (nearly
every phone sold since 2017); on any other, the app is a thin client only and
says so.

## The first screen

The app asks where HomeAPI is.

- **Connect to a server.** Type the server's address — `192.168.1.20`,
  `pi.local`, or `https://home.example.com` — or tap **Find on this network**,
  which lists every HomeAPI server that answers on your Wi-Fi. An address with no
  `http://` or `https://` means `http://` on HomeAPI's own port, 9999.
  Discovery needs a server from this release or later (older ones don't answer),
  not started with `--discovery-port 0`, with UDP port 9998 open.
- **Run HomeAPI on this phone.** The server starts on the phone and the app
  opens its GUI, empty and ready for entries.

The app's version is in small text under **Continue**. The round badge at the
bottom is the developer's mark; tap it to see it full screen.

## Switching between the two

The page fills the screen; the app puts nothing above it. Which HomeAPI is
open is the first thing in the app's settings, under **Connection** — **On
this phone**, or **Server:** and the server's name — with the switch to the
other one right below it, labelled with where it goes (**Switch to this
phone**, **Switch to pi.local**). Tapping it closes the settings and opens the
other one. Long-press the app's icon for the same switch, beside **Settings**.

Switching keeps both sides as they are: the list of servers, and which one is
in use, is remembered while you use the phone, and the phone's database is untouched while you use a
server. Switching to the phone starts HomeAPI there; switching away stops it,
as the setting below does. If no server has been set yet, the switch reads
**Connect to a server** and first asks for one (with **Find on this
network**); Back from there leaves you on the phone. On a phone that cannot
run HomeAPI there is nothing to switch to, so the settings show only the
server, and say why.

## Settings

The app's settings are behind **App settings** on HomeAPI's Settings page (shown
only inside the app), and behind a long press on the app's icon (**Settings**),
which works whatever the server offers. A server from before that button —
an older HomeAPI whose page has none — gets a small, translucent gear of the
app's own at the top of the page, in the middle of HomeAPI's header; tap it
for the same settings. A page that has its own button tells the app so, and
then the app draws nothing over it.

| Setting | Mode | What it does |
|---|---|---|
| On this phone / Server: *name* | both | Which HomeAPI the app opens: full stack (on this phone) or thin client (a server elsewhere, with its address). |
| Switch to this phone / Switch to *server* / Connect to a server | both | The other mode, in one tap; Settings closes and it opens. If no server address is set yet, the app asks for one first. Each mode keeps its own settings and data. |
| Servers | both | The servers the app can open, in the order it fails over, and which one is in use — see [More than one server](#more-than-one-server-and-failover). |
| Serve other devices on this network | full stack | Off: only this phone can reach the API. On: the server listens on every interface, so `curl http://<phone's address>:9999/api/entries` works from a laptop, a script or a Minion display on the same Wi-Fi, and other HomeAPI apps can find the phone. HomeAPI has no password and plain HTTP is not encrypted — turn this on only on a network you trust, as with any HomeAPI server. |
| Keep running when the app is closed | full stack | Off: HomeAPI stops when you leave the app. On: it keeps serving other devices and the widget; a notification says it is running and has a **Stop** button. |
| Name on the network | full stack | What other HomeAPI apps list this phone as. The phone's own name unless you change it. |
| Port | full stack | 9999 unless another app on the phone has it. |
| Server log, Restart, Stop | full stack | What the server has said lately, and control over it. |

Switching to thin client stops the server on the phone but never deletes its
database; switching back opens it again.

## Export and import

- **Export** (HomeAPI's Settings page) saves `homeapi-export-<date>.json` to
  *Downloads/HomeAPI*, with a message when it lands. From there, any file
  manager or the Files app can share it.
- **Import** opens Android's file picker, which reaches the phone's storage and
  any app that offers files (Drive, Dropbox, a USB stick).

Moving data between the phone and a server is an export on one and an import on
the other; the format is the same everywhere.

## More than one server, and failover

*App settings › Servers* holds a list instead of one address: every HomeAPI
the phone can open, in order. Since two HomeAPIs can now be kept the same
(*Sync with another HomeAPI*), two servers usually hold the same entries and
either can serve the phone.

- **Add a server** takes an address, written as on the first screen, and an
  optional name (*Kitchen Pi*). **Find on this network** adds one that answers
  discovery. The same server can't be in the list twice — `pi.local` and
  `http://pi.local:9999` are the same one.
- **Tap a server** to use it now, edit it, move it up or down, or remove it.
  The one in use is marked. The last server can't be removed while the app
  connects to a server — switch to the phone instead.
- **Failover.** With two servers or more, the app checks the server in use
  every 15 seconds while it is on screen (never in the background, never in
  full-stack mode). When it fails to answer twice in a row — or a page fails
  to load and the check straight after fails too — the app opens the next
  server in the list that answers, at its start page, and says *Couldn't
  reach pi.local — switched to nas.local*, on the screen and as a
  notification. The list's order is your preference and is never changed.
- **None answers?** The app shows *Cannot reach* with **Retry**, says so once,
  and keeps checking every server in order; it opens the first that answers.
  If that is the server you were on, it simply reopens — that is not a switch,
  and is not recorded.
- **With one server** there is nothing to switch to: nothing is announced or
  recorded, and *Cannot reach* shows as always — but once a page has failed to
  load, the app checks every 15 seconds and reopens it when it answers again.
- **No switching back by itself.** When a server earlier in the list comes
  back, the app stays where it is, so a page is never reloaded under you. Tap
  that server in the list to go back.
- **Failover history** (in the Servers screen, or the notice's action) keeps
  the last 20 automatic switches: when, from which server, to which, and why
  (*timed out*, *connection refused*, *name not found*, *HTTP 503*, *not a
  HomeAPI server* …). **Clear** empties it. Servers you pick yourself are not
  recorded.
- **Notifications.** When you add the second server, the app asks to post
  notifications (Android 13 and later), on their own *Server failover*
  channel. Saying no is fine: the notice in the app still shows.

Upgrading from a version with one address makes that address the list's only
entry; nothing else changes. The home-screen widget reads from the server in
use, so it follows a failover.

## The home-screen widget

Long-press the home screen, choose **Widgets**, and drag **HomeAPI** out. It asks
for a key — `tickers`, say — and then shows that entry's value from whichever
server the app is set to, exactly as stored. Tap it to read it again; Android
also refreshes it every half hour, and in full-stack mode it refreshes the
moment the server on the phone comes up. On launchers that offer it, long-press
the widget to change its key. A key made only of digits is an entry id to the
API (`/api/entries/12`); the widget's title shows which entry it found.

In full-stack mode the widget can only read while the server runs: turn on
**Keep running when the app is closed** if you want it current with the app
closed.

## Full stack: what to know

- **Where the data lives.** `homeapi.db` in the app's private storage, which no
  other app can read and Android's backups leave out. **Uninstalling the app
  deletes it** — export first.
- **The time zone** is the phone's (the app passes it in `HOMEAPI_TZ`; Go on
  Android would otherwise run in UTC), so a Minion 3 display served by the phone
  shows local time.
- **When the phone sleeps**, Android may slow the server down even with *Keep
  running* on. A phone on a charger serves best.

- **Syncing with another HomeAPI** (*Settings › Sync with another HomeAPI* in
  the page, see the user guide) works from the phone: give it the other
  HomeAPI's **IP address** — the server on the phone cannot look up names like
  `pi.local` — and the phone does the calling whenever it is running, catching
  up on whatever happened while it was not. To have another HomeAPI call the
  phone instead, turn on **Serve other devices on this network**.

## Thin client: what to know

- **HTTPS with a private certificate.** If your server's certificate is from
  your own CA, install that CA in Android (*Settings › Security › Encryption &
  credentials › Install a certificate › CA certificate*); the app trusts it. A
  certificate nothing on the phone trusts is refused, not clicked through.
- **Plain HTTP** is allowed, as for HomeAPI on a home network.
- **Can't reach the server?** The app says so, with **Retry** and **App
  settings**. Check the phone is on the same network, or on your VPN. With a
  second server in the list, the app switches to it by itself (above).
- Links that leave the server open in the phone's browser.
- The page's sync settings are the server's: pairing from here pairs the
  server you are connected to, not the phone.

## Troubleshooting

| Symptom | What to do |
|---|---|
| *HomeAPI on this phone would not start*, with a log | Another app may hold the port: change **Port** in settings. Otherwise share the log (**Server log › Share**) with a bug report. |
| **Find on this network** finds nothing | The server is older than this app, was started with `--discovery-port 0`, a firewall blocks UDP 9998, or the phone is on another network (guest Wi-Fi, mobile data). Type the address instead. |
| Other devices can't reach the phone | Turn on **Serve other devices**, and use the address in the notification. Some Wi-Fi networks (guest, "client isolation") block devices from reaching each other. |
| The widget says it cannot reach the server | In full-stack mode, open the app (or turn on *Keep running*); in thin-client mode, check the phone's network. Then tap the widget. |
| **App settings** is missing from the Settings page | The server is older than the app. Long-press the app's icon and pick **Settings**. |
