# What Cobalt TV does, in each app

Cobalt TV is two apps over one portal protocol: the **Android** app (`app/`, for a Fire TV, an
Android TV or a phone) and the **web** app (`server/`, a Go server on a Raspberry Pi and the page
it serves to a television's browser, a laptop or an iPhone).

This is the one list of what Cobalt TV does. A feature is not done until it is in both apps, or
until its row here says why one app does not have it. Each app's column says `yes`, `partly` or
`no`; a row that is not `yes` twice must give its reason in Notes. `go run ./cmd/parity` (from
`server/`) reads this file and fails on a gap with no reason, and CI runs it on every pull request,
where it also fails a change to either app's code that neither changes this file nor says
`Parity: …` in a commit message. See `CLAUDE.md`.

## Portals

| Feature | Android | Web | Notes |
|---|---|---|---|
| Add, change and remove portals: a name, the address in any of its usual shapes, the MAC address | yes | yes | |
| The MAC address keyed in on a hex keypad | yes | yes | |
| The box's model, serial number, device IDs and signature, for portals that check them | yes | yes | |
| Opens straight into the portal that was open last | yes | yes | |
| With only one portal, opens straight into it without asking; Settings has the way to the list of portals, to add or switch | yes | yes | |
| The channel watched last playing in the preview when the portal reopens | yes | partly | A browser will not start sound before a key or a tap. The Pi's kiosk is started with that allowed and does it; a phone shows the channel in the strip above the sections, one tap from playing. |
| A portal added on one screen is there on the others | no | yes | The server keeps the portals, so one typed on a phone appears on the television. The Android app keeps its own, on the device. |
| What the portal refused, said plainly: no portal there, MAC not registered, subscription expired, another box's IDs, too many screens | yes | yes | |
| Diagnostics: what was asked of the portal and what it answered, with the token cut short | yes | yes | |
| VPS proxy: everything fetched from the portals goes by a server of one's own, over SSH, set up by the app itself once its key is added there; nothing goes round it, and Diagnostics counts what went which way | yes | yes | On the web it is the Cobalt server that goes by the VPS, for every screen at once; each Android device has a key and a tunnel of its own. |
| The VPS's own Cobalt TV keeps a copy of the portals, brought up to date as they change | yes | yes | |
| The same copy has what the screens remember: pins, where films were left | no | yes | The Android app keeps those in a form of its own, on the device; the server's are what the VPS's Cobalt reads. |
| Clients of one VPS: each Android device, and each Cobalt server with all its screens, is a client the VPS's Cobalt TV knows by name | yes | yes | |
| While nobody is the primary client, every client has the primary's rights: writing and giving out policies, reading what was watched, switching the proxy off | yes | yes | |
| A primary client: any client can become it while nobody is, or once the one who is has accessed nothing for a week; it can step down | yes | yes | The week is counted from the primary's last-accessed time and from nothing else: taking the part does not hold it. |
| Policies, written by the primary: live TV and each section of the library narrowed to the categories chosen, portal by portal | yes | yes | The web app's editor offers every portal the server has; the Android app's offers the portal that is open, and keeps a policy's rules for other portals as they are. |
| The primary puts each client, itself included, under a policy or under none | yes | yes | |
| Under a policy, lists and searches show only its categories: genres, channels, the library's categories, "All", and what a search finds. Playing is never refused | yes | yes | Each client keeps to its policy itself: the VPS carries connections and cannot see what is in them. What was left part-way, favourites and recent channels are not narrowed. |
| Only the primary, or a client the primary allows, can switch the proxy off or forget the VPS and so reach the portals directly | yes | yes | A client the VPS has never told how it stands, or whose VPS has a Cobalt TV from before there were clients, is not held. |
| What each client played is told to the VPS and kept there a year; the primary reads it newest first, a page at a time, for everyone or one client | yes | yes | What is played while the VPS cannot be reached waits and is told later. A stream opened again within five minutes is one watching. Downloads and recordings are not noted. |
| Client metrics for the primary: when each client last accessed something, was last seen and was first seen | yes | yes | |
| The version, on the list of portals | yes | yes | |

## Live TV

| Feature | Android | Web | Notes |
|---|---|---|---|
| The channel list with numbers, logos, what is on now and how far through it is | yes | yes | |
| What is playing in a preview beside the list, with now and next | yes | yes | |
| On a phone, what is playing as a strip above the sections, to tap for full screen or to stop | yes | yes | |
| Full screen with a banner: number, name, programme, progress, what is next | yes | yes | |
| Next and previous channel, a channel by its number, the last channel | yes | yes | |
| Swipe up or down for the next or previous channel | yes | yes | |
| Favourites, kept by the portal: hold OK or long-press, or tap the star | yes | yes | |
| Recent: the twenty channels watched last; the portal reopens on the list it was left on | yes | yes | |
| Categories with how many channels each has | yes | yes | |
| Pin a category to the top (hold OK or long-press), move a pinned one up or down, hide one, find one by name | yes | yes | |
| A hidden category's channels leave All; search and numbers still find them | yes | yes | |
| The categories over the picture while a channel plays full screen | yes | yes | |
| On a phone, the categories as a wall of tiles, each in a colour of its own with how many channels it holds; a tap opens one, a long-press pins it, and its channels have the way back to the wall | yes | yes | A category has the same colour in both apps. The portal reopens on the channels it was left on. |
| On a phone, channels as tiles (logo, number, star, what is on now) or as a list, the choice remembered | yes | yes | |
| On a phone, a channel's tile shows a still of what it was showing when it was last watched, in place of its logo; a category's tile shows the still of the channel watched last in it | yes | yes | A still is taken soon after the picture comes and every half minute while it plays, and is kept on the device or in the browser that took it (the newest 40 to a portal), not shared between them. A picture that cannot be copied (a protected stream, or a decoder that hands over only black) leaves the logo. |
| A stream that drops is asked for again, a few times, before giving up | yes | yes | |

## Guide

| Feature | Android | Web | Notes |
|---|---|---|---|
| A grid: the channels of the list in hand, the next three hours, what is on now filled as far as now | yes | yes | |
| One channel's day, back as far as the portal keeps it and on to tomorrow | yes | yes | |
| A programme that has ended, played back from the portal's archive | yes | yes | |
| The programme on now, started from its beginning (hold OK or long-press) | yes | yes | |
| The view chosen last is remembered; a phone starts on one channel | yes | yes | |
| Now and next per row where the portal will not answer for every channel at once, or has more than 1500 | yes | yes | |

## Library

| Feature | Android | Web | Notes |
|---|---|---|---|
| Video club, Series, Radio, Karaoke and Audio club, whichever the portal offers | yes | yes | |
| Categories per section, pinned and hidden the same way as live TV's | yes | yes | |
| A wall of posters or a list, the choice remembered | yes | yes | |
| On a phone, a section opens on its categories as a wall of tiles, Continue watching first; a tap opens one as posters or a list | yes | yes | |
| Search within the category that is open, and no further; in All, the whole section | yes | yes | |
| A series opens into its seasons and episodes | yes | yes | |
| A film or episode left part-way starts there next time; one watched to its end is forgotten | yes | yes | |
| Continue watching as the first category, and a mark on a title left part-way wherever it is listed | yes | yes | |
| The episode before and the one after, by name, while one plays | yes | yes | |
| At an episode's end the next is offered and nothing starts by itself | yes | yes | |
| Back ten seconds, on thirty, a tap or a click along the bar | yes | yes | |

## Search

| Feature | Android | Web | Notes |
|---|---|---|---|
| Channels by name or number | yes | yes | |
| Films and series by title | yes | yes | |

## What plays

| Feature | Android | Web | Notes |
|---|---|---|---|
| HLS channels | yes | yes | |
| MPEG transport stream channels | yes | yes | |
| MP4 films | yes | yes | |
| Channels on an iPhone or iPad | no | yes | The Android app does not run on one. Safari cannot be fed a transport stream, so the server cuts it into HLS as it arrives, with nothing re-encoded. |
| Films in MKV, AVI and other containers | yes | partly | A browser plays the containers it was built to: MP4 everywhere, MKV in Chromium and not in Safari. ExoPlayer in the Android app reads more. Nothing is converted on a Pi. |
| MPEG-2 video; MP2, AC-3 and E-AC-3 sound | yes | partly | Browsers have no MPEG-2 or MP2 decoder. Safari decodes AC-3 and E-AC-3, Chromium does not. Nothing is re-encoded on a Pi, which could not keep up. |

## Other screens

| Feature | Android | Web | Notes |
|---|---|---|---|
| Cast to a Chromecast or Google TV | yes | no | Off while the VPS proxy is on, and says why: a Chromecast fetches the video itself, round the VPS. A page can start a Cast session only with Google's sender script, fetched from Google at every start: the page's content policy allows no script but its own, and a server on a home network must work with the internet down. Chrome's own menu still casts the tab, and Safari is offered AirPlay. |
| AirPlay to an Apple TV | no | yes | Safari offers it for what it plays itself. The Android app's player has no AirPlay. |

## Saving films and recordings

| Feature | Android | Web | Notes |
|---|---|---|---|
| Save to a share on the network: SAND Harbor's, a NAS's, any WebDAV server; its address and password are tried out when they are saved | yes | yes | A share that takes a file in parts (SAND Harbor's) is sent parts. Any other is sent each file in one request, under a name of its own until it is whole. A NAS that speaks only SMB is reached by turning its WebDAV on, or on the web by mounting it on the server and saving to that folder. |
| Save to a folder on the device the app runs on | yes | yes | Android: Downloads, or the app's own folder on a USB drive or SD card, which is all Android lets an app write to there. Web: the device is the server, so it is a folder on the Pi (a USB disk, a mounted NAS), given as a path; a browser cannot be handed files of this size to keep. |
| Save a film, a series, a season or an album, after a count of the files and their sizes | yes | yes | |
| Download all of the list on show | yes | yes | |
| Record a channel: thirty minutes to twelve hours, or to the end of the programme on now | yes | yes | |
| Downloads: under way, waiting and done, how fast, cancel, try again, remove, stop a recording and keep it | yes | yes | |
| Clear finished takes what is saved or cancelled off the list; Clear failed takes every failure, those that could be tried again too | yes | yes | |
| Pause all, Resume all and Cancel all, for every download at once; a recording is left alone | yes | yes | |
| Sent in parts and carried on after a dropped network or a restart; what is already there is not sent again | yes | yes | To a folder, and to a share that takes parts. A plain WebDAV server cannot be asked how far a file got, so there a file that was interrupted or paused begins again, and a recording that is cut off keeps nothing. |
| Carries on with the app closed | yes | yes | On the web it is the server that fetches and sends, so the page can be closed and the phone put away. |

## The device in hand

| Feature | Android | Web | Notes |
|---|---|---|---|
| A television layout, driven by a remote's arrows, OK, Back, Menu, Guide, channel and media keys | yes | yes | |
| A phone layout, driven by touch: one column, the sections along the bottom | yes | yes | |
| Installs as an app of its own | yes | yes | |
| What a portal's screens remember is shared between them | no | yes | The server keeps where films were left, what was watched and which categories are pinned, so a phone and the television agree. The Android app keeps its own, on the device. |
