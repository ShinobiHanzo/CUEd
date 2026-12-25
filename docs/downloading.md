# Downloading with spotdl

Three backends, pick one under Downloads → Backend:

## Built-in (default, no setup)

spotdl's pipeline rebuilt in Kotlin inside the app, no Python:

1. **Metadata.** Spotify links are read through Spotify's public embed page (title,
   artists, duration, cover, album/playlist track lists) with no keys. Add your own free
   Spotify developer client id/secret (developer.spotify.com → Create app) and CUEd uses
   the Web API instead: complete long playlists, ISRC, release year and artist genres
   written straight into the tag.
2. **Match.** YouTube Music search via NewPipeExtractor (the library behind the NewPipe
   app; no API key). The best result is picked by title words, artist presence and
   duration, penalising live/remix/cover uploads unless you asked for them.
3. **Download.** The AAC audio stream as `.m4a`, in ranged chunks. No transcoding, so no
   ffmpeg; the quality is what YouTube Music serves (~128 kbps AAC).
4. **Tag.** Title, artists, album, track number, year, genre, cover art, and the source
   link in the comment, written with jaudiotagger. The library scan then picks the file
   up, genres included.

**Whose name goes in the tag.** Best first: Spotify; the artist the app already knew when it queued
the song (release feed, Deezer list, a share from another phone); the artist of the YouTube Music
result; the credits YouTube writes under label uploads; "Artist - Title" in the video title; and only
then the channel. Placeholder channels such as *Release* or *Various Artists* are never used.
MusicBrainz fills blanks (album, year, track number): it lists every taped concert as a recording of its
own, so CUEd compares them all, takes the one with the song's length, and never files a studio song under a
live or bootleg release. With no release that fits, the album stays empty. It may correct a name only when it was a guess from the channel and the
title and length agree. The rules are in `core/download/SongNames.kt`.

**Doubles.** A song that is waiting or running is not queued again, and a job stops before fetching
audio when the library has the song: the same link, or the same title, artist and version with the
length within 3 seconds. The job then reads *Already in your library* and offers *Download anyway*.
Live, remix, acoustic, extended, radio edit and similar versions are different songs
(`core/download/Recording.kt`).

**A list of songs.** *Paste a list of songs* on the Downloads screen takes one song per line, as
`Artist - Title` or a link to the song. Numbering, bullets, tracklist times and labels such as
*(Official Video)* are dropped, columns copied from a spreadsheet work, and *Title comes first* reads
`Title - Artist`. Before anything is queued the sheet shows how each line was read; a line with no
separator, or a link to a playlist or album, is left out and shown. With a playlist name the songs go
into that playlist in the list's order. Without one, songs you already have or that are already waiting
are skipped. The rules are in `core/download/SongList.kt`.

**Songs saved before 0.3.6.** Library → Tracks → **Check names** lists wrong artists and songs saved
twice. It works offline from the download list, the release feed's track lists and the link inside
each file; the rest can be looked up on YouTube. Only ticked songs change. A rename that leaves the
file unreadable is undone, and deleting a copy moves its playlists, plays and star to the one you keep.

Output: **m4a** (the AAC stream untouched, fastest, best quality) or **mp3** (decoded and re-encoded on the phone at 192 kbps with a pure-Java LAME; slower, and a generation lossier). Pick under Downloads → Format.

Limits, honestly: YouTube changes its site every few months and the
extractor has to catch up (update CUEd when downloads start failing with "no stream");
the keyless Spotify path depends on the embed page's layout and may truncate very long
playlists, which is what the API keys are for.

## Termux and companion (spotdl proper)

`spotdl` is Python; Android won't run it natively. These two backends run it elsewhere.

**They are developer-mode features.** Settings → **Developer mode** is off by default; while it
is off the Downloads screen shows only the built-in downloader, the backend chooser and the
Termux/companion test and repair tools are hidden, and every job runs built-in even if Termux or
the companion had been chosen earlier. Switch it on to get the chooser back; the previous choice
is remembered. Spotify API keys are developer-mode too: without it, Spotify links are read from
the public embed page and the release feed uses MusicBrainz. Developer mode also unlocks **Theme colours** under Settings: the nine colours the
app is drawn with, with the desktop's presets; they apply only while developer mode is on.

## Option A: Termux on the phone

1. Install Termux from F-Droid (the Play Store build is abandoned).
2. In Termux:
   ```bash
   pkg install python ffmpeg
   pip install spotdl
   termux-setup-storage
   mkdir -p ~/.termux && echo "allow-external-apps=true" >> ~/.termux/termux.properties
   ```
   Then restart Termux.
3. In Android settings, grant CUEd the **"Run commands in Termux"** permission
   (Apps → CUEd → Permissions, or Apps → Termux → the additional-permissions list).
4. CUEd → Downloads → Backend → **Termux**. Paste a link, Queue.

CUEd runs spotdl through a Termux login shell (`bash -l -c …`) with Termux's `PATH` and
`LD_LIBRARY_PATH` pinned, via the `RUN_COMMAND` intent, and gets the exit code and output
back through a pending intent. Files land in `Music/CUEd` and the library rescans.
When something fails, turn on Settings → Debug log, reproduce, then Share log: it holds
the resolved link, every search result and score, the chosen stream, and Termux's full
stdout/stderr. **Test built-in downloader** and **Test spotdl in Termux** on the Downloads
screen run quick checks (python, spotdl,
ffmpeg, storage) and shows the result, so a broken install is visible before queueing.

If a job fails with `libpython… not found`, that was the old direct launch without the
Termux environment; update CUEd. If `spotdl: command not found`, run `pip install spotdl`
inside Termux again (a Termux update can reset Python).

## Option B: companion server on a computer or Pi (Windows, Linux, macOS)

Windows: install Python 3.9+, double-click `tools/spotdl-server/run.bat`.
Linux/macOS: `tools/spotdl-server/run.sh`. First run creates a venv and installs spotdl;
if ffmpeg isn't on the PATH, spotdl fetches its own copy. The console prints the exact
`http://ip:8766` to enter in the app.

CUEd → Downloads → Backend → **Companion (LAN)** → enter `http://<that-machine-ip>:8766`

With the CUEd desktop (`cuedd`, 0.2.4 or later) the address is `http://<desktop-ip>:8770` and the
desktop only serves the downloader to a phone it is paired with: CUEd sends the pairing token of
the desktop whose LAN address matches, so pair first (Desktop → Scan). A desktop can instead allow
unpaired devices on its Wi-Fi in its Downloads tab.
→ Test. Downloads run on the computer and the finished files are pulled over to
`Music/CUEd` by the phone. Good for weak phones and for bulk playlist pulls.

The server is ~150 lines, has no auth and is meant for a trusted LAN. Tunnel it
(Tailscale, WireGuard, SSH) rather than exposing it.

## Sharing links from any platform

Share a link to CUEd from any music app, or open a link with CUEd, and it lands in the
Downloads box with what was detected ("Apple Music album", "Deezer playlist"…). Share
text that only says "Song by Artist" works too: it becomes a search.

spotdl itself only reads Spotify and YouTube links, so other platforms are resolved
first, when the job runs:

| Shared | What happens |
|---|---|
| Spotify / YouTube / YouTube Music track, album, playlist | Straight to spotdl |
| Apple Music, Tidal, SoundCloud, Amazon, Deezer **track or album** | song.link (Odesli, open, no key) finds the matching Spotify link; if none, the title and artist become a search |
| **Deezer** playlist or album | Expanded track by track through Deezer's public API, one job per track |
| Apple Music, Tidal, SoundCloud, Amazon **playlist** | Not readable without an account: the job fails with a clear message. Share a Spotify/YouTube/Deezer playlist, or the tracks one by one |
| Bandcamp or anything else | The page's title becomes a search |

## Lyrics with downloads

Two checkboxes on the Downloads screen:

- **Save .lrc lyrics files next to tracks**: passes `--generate-lrc` to spotdl. With the
  companion, the `.lrc` comes back with the audio and is imported into CUEd. With
  Termux, it sits next to the file for other players; CUEd can read it there on
  Android 10 and older (newer Android hides non-media files from other apps).
- **Look lyrics up in CUEd after download** (default on): embedded tag first, then
  lrclib.net if allowed in Settings → Lyrics.

spotdl also embeds lyrics into the file's tag when it finds them, and CUEd reads those
on every Android version, so most downloads carry their words regardless.

## Source links

When a track was downloaded through CUEd its source URL is stored, so sharing it as a
link lets the other phone re-download rather than copy the file. For files that arrived
some other way you can set the source link from the track menu.

## When YouTube says "Sign in to confirm you're not a bot"

YouTube refuses the network you are on, not the song or the app. Two things matter:

- **Update CUEd.** Up to 0.3.6 the built-in downloader first asked in a way YouTube now often
  refuses, and gave up when it did. From 0.3.7 it uses a NewPipeExtractor version without that
  request. Videos marked "made for kids" cannot be fetched this way.
- **Give it time, or change network.** YouTube still turns away some networks (shared or hotel
  Wi-Fi, VPNs). The queue then waits instead of failing: it tries again after 15 minutes, then
  after longer pauses up to six hours, and at once when you switch between Wi-Fi and mobile data.
  *Try now* on a waiting job sends one attempt, at most one a minute. While it waits, nothing
  else in CUEd asks YouTube for videos either.

CUEd does not try to get past the check itself.

## Termux: "libpython3.13.so not found"

Termux upgraded its Python (3.13 → 3.14) after spotdl was installed, so pip
packages with native code still point at the old libpython. Downloads →
**Repair spotdl** reinstalls spotdl for the current Python (it runs
`pip install --force-reinstall spotdl` through Termux and shows the tail of the
output). If the repair itself fails on `curl_cffi`, run in Termux:

```
pkg install -y libcurl clang rust
pip install --force-reinstall --no-cache-dir spotdl
```

## m4a files and tags

YouTube serves its AAC audio as a fragmented MP4 (DASH). Tag libraries that rewrite
such a file in place corrupt it, which is what "the retagged copy isn't readable" meant.
CUEd now remuxes the stream into a plain MP4 with the platform muxer (sample copy, no
re-encode) at download time, and again on demand when Track details writes to an older
file, then writes the `ilst` metadata itself (`core/tag/Mp4Tags`, unit-tested). mp3
tags come from `core/tag/Id3v2`. There is no third-party tag library in the app any
more. Nothing is imported into the library until the platform extractor confirms it
plays, and a queue stops after five unplayable items in a row instead of cycling.

## Playlists come back as playlists

Share a Spotify, YouTube or Deezer **playlist** link and CUEd does more than queue its tracks: it
creates a playlist of the same name (or reuses one that already has that name) and gives every
track its slot in the original order. Tracks the library already has go in at once without a
download; the rest join the playlist the moment their file lands, so a half-finished import is
already a playable playlist that fills in as the queue drains. Album links get the same treatment
as an *album playlist* named "Artist – Album", so a shared album is one tap away in Playlists as
well as grouped under its tags in the library.
