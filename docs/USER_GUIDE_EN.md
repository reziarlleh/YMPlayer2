# YMPlayer2 — user guide

Current stable release — [2.12.1-build188](https://github.com/reziarlleh/YMPlayer2/releases/tag/v2.12.1-build188).

YMPlayer2 plays music from your device and USB storage, Yandex Music, internet
radio, music videos and [audiobooks from Yandex](#audiobooks). Music features include [lyrics](#lyrics) and
[a fallback for My Vibe when the connection drops](#music-when-offline).

[Download the latest APK](https://github.com/reziarlleh/YMPlayer2/releases/latest) ·
[Russian guide](USER_GUIDE.md) · [Project home](../README.md) ·
[4PDA discussion](https://4pda.to/forum/index.php?showtopic=1127108)

## Contents

- [Install and get started](#install-and-get-started)
- [Android Auto from your phone](#android-auto-from-your-phone)
- [Find your way around](#find-your-way-around)
- [Buttons and states](#buttons-and-states)
- [Lyrics](#lyrics)
- [Local music, USB and search](#local-music-usb-and-search)
- [Listening history](#listening-history)
- [Recently added](#recently-added)
- [Yandex sign-in and profiles](#yandex-sign-in-and-profiles)
- [Your collection, recommendations and My Vibe](#your-collection-recommendations-and-my-vibe)
- [Music when offline](#music-when-offline)
- [Queue and playlists](#queue-and-playlists)
- [Select several tracks](#select-several-tracks)
- [Offline music](#offline-music)
- [Cache location and MP3 export](#cache-location-and-mp3-export)
- [Audio quality and equalizer](#audio-quality-and-equalizer)
- [Internet connection](#internet-connection)
- [Audiobooks](#audiobooks)
- [Music videos](#music-videos)
- [General and profile settings](#general-and-profile-settings)
- [Language and skins](#language-and-skins)
- [Interface size](#interface-size)
- [K4811 sidebar](#k4811-sidebar)
- [Updates, diagnostics and donations](#updates-diagnostics-and-donations)
- [Quick troubleshooting](#quick-troubleshooting)
- [Radio](#radio)
- [Returning to your session](#returning-to-your-session)

## Install and get started

YMPlayer2 requires Android6 or later.
The same APK works on phones, tablets, Android
TV and car head units; the layout adapts to the screen.

1. Download the APK and open it. On Android8 or later, allow installation from that
   source if asked. Android6/7 uses the global **Unknown sources** switch in the
   system security settings. Return to the installer after enabling it.
2. Open **YMPlayer2**.
3. For your own music, go to **Library → Local files → Folders → Music folders** and add a folder.
4. For Yandex Music, choose a profile and sign in with a device code.

2.x is an independent application. It does not need 1.x and has its own accounts,
settings, playlists, cache and update channel. Both applications can be installed
at the same time. To update 2.x, install the new APK over the existing application;
uninstalling it first would remove its private data.

<a name="android-auto-from-your-phone--from-2100"></a>

## Android Auto from your phone

Install the APK on your phone, select a profile and grant access to music
folders. Connect the phone to a compatible car and select **YMPlayer2** in
Android Auto. Browse local and USB folders, playlists, cached favorites, Yandex
Music and radio. Clips play as audio. Yandex Music, radio and clip audio on the
car display use the active phone profile’s Yandex account. Local music is
available in the built-in Local profile.

If YMPlayer2 is missing from the launcher after installing the APK, open
**Android Auto settings** on the phone. Expand the version information and tap
it ten times. Confirm developer mode and enable **Unknown sources** under
**Developer settings** in the overflow menu. Check **Customize launcher** and
reconnect. [Google’s instructions](https://developer.android.com/training/cars/testing#unknown-sources).

YMPlayer2 installs on Android 6.0 or later. Google lists Android 11.0 or later
on the phone and a compatible car display for wired Android Auto. Wireless
connections have additional requirements, including 5 GHz Wi-Fi.
[Android Auto requirements](https://support.google.com/androidauto/answer/6348019).

## Find your way around

| Section | What it contains |
| --- | --- |
| **Player** | Current track, playback controls, queue, My Vibe and equalizer shortcut. |
| **Library** | Local/USB folders and playlists, your Yandex collection and recommendations. Open downloaded tracks from your profile settings. |
| **Search** | Search by track, artist or album; choose the source you want to search. |
| **Radio** | Internet radio: favourites, cities, genres, the full catalogue and station search. |
| **Clips** | A personalized stream of Yandex music videos. |
| **Books** | Audiobook genres, search, My shelf, chapter controls and offline listening. |

The menu sits at the bottom in portrait mode and on the left on wide screens.
The profile icon and settings button are in the top bar. Select the wide logo
to open **About**. In the mini-player, tap the track title to return to the player or the book title to see its chapters.

Each section has its own top level. Each
press of **Back** inside a section goes up one level immediately. Settings
and the queue return you to the screen where you opened them. One press
in Clips returns you to the previous section.

At the top of a section, the first press shows a hint. Press **Back** again
within **two seconds** to close the interface. The same section opens next
time. You can still control background playback from the media notification
and with media buttons.

For example, press **Back** in a chapter list to return to the books. Press it
again to see a hint above the mini player. One more press within two seconds
closes the interface. The next launch opens **Books**, so the media buttons
control audiobook playback.

<p align="center"><img src="user-guide/build184/books-back-en.png" width="260" alt="Exit hint above the mini player in Books"></p>

When artwork is missing, the player shows the copper YM logo on the selected skin’s background.

<p align="center"><img src="user-guide/build175/tv-player.png" width="800" alt="YMPlayer2 on Android TV with the header and left navigation"></p>

*Illustrations below include earlier stable releases with Russian labels. They
show the layout and controls; the current app supports English.*

## Buttons and states

| Icon | Action |
| :---: | --- |
| ![Play](user-guide/icons/play.svg) / ![Pause](user-guide/icons/pause.svg) | Start/resume playback or pause. |
| ![Previous](user-guide/icons/previous.svg) / ![Next](user-guide/icons/next.svg) | Previous or next track. |
| ![Stop](user-guide/icons/stop.svg) | Stop playback. |
| ![Queue](user-guide/icons/queue.svg) | Open the queue. |
| ![Add to queue](user-guide/icons/add-queue.svg) | Add this track to the queue. |
| ![Check](user-guide/icons/check.svg) | On a track card: already in the queue. It does not mean downloaded or liked. In selection/editing dialogs: selected or done. |
| ![Shuffle](user-guide/icons/shuffle.svg) | Play the list indefinitely in random order. Highlighted when enabled. |
| ![Repeat](user-guide/icons/repeat.svg) / ![Repeat one](user-guide/icons/repeat-one.svg) | Repeat the list or the current track. No highlight means repeat is off. |
| **Continue with radio** | Start radio after a Yandex list ends, using that list’s source. Available for lists with a known source; turns shuffle and repeat off. |
| ![Equalizer](user-guide/icons/equalizer.svg) | Open your selected external equalizer or DSP. |
| ![More](user-guide/icons/more.svg) | Additional actions for this item and source. |

Select an artist’s name to open their Yandex page with popular tracks and albums.
The track’s **More** menu contains actions for its artists; a like beside the
track applies to the track itself.

**Open** in the Android TV system audio card returns the app as you left it,
keeping the current page, scroll position and open dialogs. When the app comes
back to the foreground, the profile’s **Playback on app open** setting applies.
**Stop** ends the audio. Some TV launchers send Pause and keep the position.

On Android TV, Left/Right on the progress bar seeks within the track. Up/Down
moves to another control. Regular lists offer shuffle and repeat.
Yandex lists with a known source also offer continuation with My Vibe.
In My Vibe, Yandex chooses the next tracks, so shuffle and repeat are hidden.

<p align="center"><img src="user-guide/build177/phone-player.png" width="280" alt="Player with the copper logo, placeholder artwork and playback controls"><img src="user-guide/build175/phone-library.png" width="280" alt="Local music folder and the separate Yandex Music tab"></p>

## Lyrics

Tap **Lyrics** by the cover. When the lyrics have timestamps, the player
highlights the current line and scrolls the text with the track. After scrolling
by hand, tap **Jump to current line** to follow playback again. Scroll plain
lyrics manually. Tap **Cover** or press Back to return to the usual player view.

The player requests Yandex Music lyrics when you open them. For a file on your
device or USB storage, lyrics can come from an MP3 tag or a matching `.lrc`
file. For example, put `Song.lrc` next to `Song.mp3`. If the track has no lyrics,
the cover stays visible with the **Lyrics unavailable** message.

<p align="center"><img src="user-guide/build175/phone-lyrics.png" width="280" alt="Lyrics with the current line highlighted above the playback controls"></p>

## Local music, USB and search

On Android 6–10, adding a new folder offers **System folder picker** and **Folder on storage**.
Use the latter if a head unit does not show USB storage in its system picker.
Allow YMPlayer2 to read storage, open the desired folder, then select **Use this folder**.
Another file manager’s access does not grant access to YMPlayer2. Files stay in place;
access depends on the firmware and permissions. Android11+ uses the system picker.

Open **Library → Local files → Folders → Music folders**. Choose **Add from device**
or **Add from USB / SD**. Choose a folder you previously authorized, or grant
Android access to a different folder. Go back to **Folders** and open it.

Play a file or choose **Play folder and subfolders**. Use the search button to
search the open folder and its subfolders. Sort the listing or manage connected
folders from the **⋮** menu. Use **Select tracks** to mark files or entire
folders and uncheck individual songs inside them. Your selection carries across
folders. Play the selection or add it to a local playlist. **Playlists** includes
**Local favorites**.
Use the heart in the player or the **⋮** menu next to the file to add or remove a track. The dislike button also removes a track from local favorites. Each profile has its own local favorites.

The file menu offers copy, move, rename and delete where storage and access
allow the operation. Removing a connected folder in **Music folders** disconnects
it from the library. Connected folders are shared by all profiles.

The local engine supports MP3, AAC/M4A, FLAC, Ogg Vorbis/Opus/FLAC, Opus, ordinary
PCM WAV and AMR. A filename extension alone cannot guarantee playback: the
container, codec and device decoder also matter. AIFF is excluded; APE, WMA,
DSD and a dedicated ALAC decoder are not included in the supported set. There is
no bundled FFmpeg decoder package. See the [format details in the Russian guide](USER_GUIDE.md#форматы-локальной-музыки).

Use **Local files** to search device and USB music or **Yandex Music** to search the online catalogue. Results stay empty until you enter a query. Use **Select tracks** beside the results. In a signed-in Yandex profile, open **Profile settings → Profile offline cache → Cached tracks** for downloaded likes.

<p align="center"><img src="user-guide/build175/phone-search-en.png" width="280" alt="Search with separate Local files and Yandex Music options"></p>

Yandex search requires sign-in. **Top** combines result types. A result labeled **My Vibe by genre** starts that wave and opens the player. Other tabs narrow the results to tracks, artists, albums or playlists. The query remains when you switch sources.

## Listening history

Open **Library → ⋮ → Listening history**. Each profile keeps its last 500 distinct
tracks, with the most recently played first. Playing a track again moves it to
the top. Only actual audio playback creates a record; selecting, buffering,
prefetching or restoring a paused track does not.

The history stores track information, not audio files or signed stream addresses.
Select a track to play it again as a one-track list using its current source. An unavailable USB
track keeps its name, but you must reconnect its storage. Yandex playback still
requires the current profile’s account or usable offline download.

**Clear** asks for confirmation and clears only this profile’s history. It does
not remove files, offline downloads or playlists.

<p align="center"><img src="user-guide/build175/phone-history.png" width="280" alt="Listening history for the current profile"></p>

## Recently added

Open **Library → Local files → ⋮ → Recently added** to find new device and USB tracks.
Choose a source or load the next page. Rescanning and changing file tags keep
the original order. Disconnected USB tracks retain their labels but cannot
play until you reconnect the drive. Music added before this feature remains
in the regular library: its original date is unknown. Forgetting a folder
and adding it again counts as a new addition.

<p align="center"><img src="user-guide/build175/phone-recent.png" width="280" alt="Recently added files with a source filter"></p>

## Yandex sign-in and profiles

1. Open **Profiles** and choose **Add Yandex profile** or open the account page for an existing Yandex profile.
2. Request a sign-in code. Write it down before opening the browser: the next page may not allow pasting it.
3. Open the Yandex authorization page, enter the code and approve access.
4. Return to the player and wait for confirmation. If the code expires, request a new one.

You never enter your Yandex password in the player. 2.x stores its own sign-in;
it does not read the credentials of 1.x. Each profile has its own account, queue,
position, history and personal collection. Switching profiles does not mix accounts.
A fresh installation has one built-in **Local** profile for device/USB music,
local playlists and settings. It cannot be renamed or removed and does not sign
in to Yandex. **Add Yandex profile** opens device-code sign-in. A new profile
appears in the list once sign-in succeeds and its account name is available.
If the name could not be loaded, use **Refresh account details**; you do not need
to approve an already completed sign-in again. **Cancel sign-in** removes the
unfinished connection. Names always come from Yandex and cannot be edited.
**⋮** beside a Yandex profile lets you remove it with confirmation. Removing the
active profile returns to Local paused. Your local music and custom cache folder
are kept; the removed profile’s private cache is deleted.

An account-only action from Local offers a choice of Yandex profiles. If none
exist, it offers to connect an account. Connecting requires confirmation;
**Cancel** preserves the current section and local playback. Opening the offer
does not create a profile or request a sign-in code. Choosing an account or
completing sign-in immediately continues the original action. If you requested
My Vibe or offline playback, it starts without a second tap. Selecting a user
directly in Profiles still opens their player paused.

Selecting another user restores their queue and position **paused**. Press Play
when you are ready. Language, theme, selected skin and interface scale are also
personal from2.8.0. Connected local/USB folders, Android permissions, installed skin
packages, audio quality, the cache switch and the Wi-Fi rule remain shared. From2.8.1,
each Yandex profile has its own cache location. Open **Profiles → Profile settings**
for the current user’s personal options. The gear button opens General settings.

Existing Main, On the road, Guest and previously created profiles retain their
IDs, accounts and data; Local is added separately. Cached account details provide
account names without another sign-in, replacing old custom aliases. Account
names are never translated and remain available after signing out. Local music
works in every profile.

<p align="center"><img src="user-guide/build175/phone-profiles-en.png" width="280" alt="Profiles with the built-in Local profile and the option to add a Yandex profile"></p>

## Your collection, recommendations and My Vibe

Choose **Yandex Music** in the library to browse liked tracks, favorite albums,
favorite artists and playlists. Recommendations show suggested playlists.

**Select tracks** opens a bottom bar in the Yandex Music library. Tap a row to toggle its check box. Use **⋮** to select a range, clear the selection, select the loaded tracks, or load the rest of the list and select all tracks. Play the selection, add it to the queue, or close selection with **×**.

Songs you uploaded to your playlist on the Yandex Music website also appear
in the normal track list. Access depends on your account; other users' private
uploads are not playable. An uploaded song's artist may have no Yandex catalog
page. To download a song for offline listening, enable the cache and like it.
You can also synchronize the
offline cache, just as you would with other tracks.
Select **My Vibe** on the main player screen to start your personalized stream. It prepares the next track while
the current one plays. In2.6.4 its temporary window contains up to ten tracks.
The current and next tracks take priority, then complete audio files for the rest
are prepared. The previous track and its file remain available for going back;
older files are removed. This temporary buffer does not like songs or add them
to your permanent offline collection. Regular playlists and albums of any length
are not downloaded in full by this rule.

Switching from My Vibe to Offline, a local list or radio keeps its current
song, position and prepared queue. Select **My Vibe** to resume them. Complete
audio files are reused, so you can return while offline. New recommendations
are fetched as you advance. Explicitly stopping My Vibe clears its queue;
applying changed Vibe settings starts a fresh selection. Selecting the active My Vibe
keeps its prepared queue, track and position.
The saved queue belongs to its profile and account; another account cannot use it.

The top row has three shortcuts. The first two open **My Vibe** and **Offline**.
The third resumes the last local list. The active source is highlighted, with
its name or the playlist title below. The equalizer/DSP and queue controls are
in the same row. The wide layout places controls on the left and artwork and
track details on the right. Offline mode is available with an empty cache as
long as caching is enabled.

Play a local playlist, folder or selection once to add it to this profile's
recent lists. Tap the third shortcut to resume the last list at its saved track
and position. Hold it, or hold and release OK on a remote, to open the five-slot
menu. Tap a pin to keep or unpin a list. If all five slots are pinned, a short
press still resumes the last list you played, including a sixth one.

**Local favorites** appears at the top of the menu as soon as you like a local
track. It has its own row outside the five slots and disappears from the menu
when you remove the last favorite.

A Yandex track, artist, album or playlist has **Start … radio** in its More menu.
The track menu places artist and album radio commands next to their own names.
The chosen source is kept for subsequent recommendations and restoration.
The app restores the previous playing or paused state as described below.

The radio icon next to repeat enables **Continue with radio when the list ends**.
It appears for a Yandex list with an identifiable source: an album, playlist,
artist's popular tracks or Liked tracks. Continuation is unavailable for local lists, cached tracks and search results. Playback still uses the
already loaded pages when you select “Play shown tracks”.

Shuffle, repeat list/one track and radio continuation are mutually exclusive:
enabling one turns the others off. Shuffle plays indefinitely within the chosen
device/USB/Yandex list. Turning it off does not restore a previous mode. All
three controls are hidden during radio playback. Pause and Stop do not start
radio; Stop keeps the source. Manually editing the queue clears its association
with the original playlist.

Settings are available only while **My Vibe** is active, including when paused.
If another source is playing, first select My Vibe from the source button.
Offline playback, playlists and radio based on an item do not show this button.
Select **More (…)** on the right, inside the My Vibe
button, to customize activities, music selection, mood and language. Available
choices and regional language labels come from Yandex for the current account.
Any is the first choice in each group.
A separate Russian-only filter alongside a regional language has not yet been
verified through the API.

Choices are saved in YMPlayer2 for that account. **Close** keeps the current music
playing and uses the choices the next time you start My Vibe; **Start My Vibe**
starts a new session immediately. **Reset choices** returns to Any. These choices
do not change Yandex's web player settings. All controls work with a TV remote;
only the settings dialog scrolls when it needs more space.

Likes and dislikes apply to the item shown:

- A track like adds it to **Liked tracks**; an artist like adds the artist to favorites.
- An album can be added to favorite albums. Favoriting an album does not like every track on it.
- A track dislike means do not recommend that track; an artist dislike means do not recommend that artist.

The buttons show server marks or saved marks with pending changes. If the state is unknown, refresh it
before interpreting an unfilled icon as an unliked item. Artist actions are
available through the track’s More menu or the artist page.

Saved marks are available offline for this profile/account. Changes made without
a connection are kept across restarts and sent to Yandex when the connection
returns. Unliking or blocking a track removes its download locally; blocking also
removes it from Liked tracks. A track like queues a download only when the cache
is enabled. Artist and album likes do not download their entire catalogs.

## Music when offline

In a Yandex profile, open **Profiles → Profile settings → Music when offline**
and turn on **Switch automatically**. It is off by default. Pick the offline
cache, the last local list, or offline music with the last local list as a
backup if the cache is empty. Choose how to return to My Vibe.

- When the connection drops, My Vibe finishes the tracks it has prepared.
  When that queue ends, the fallback track starts at 0:00.
- If the connection returns before the switch, the player fills the existing
  My Vibe queue and keeps the current track and position.
- With **Automatically after the track**, the player prepares a new My Vibe
  track after five seconds of stable connectivity. Once the audio is ready,
  My Vibe starts at the end of the fallback track and fills its queue with up
  to ten tracks. With **Manually**, use the **My Vibe** shortcut to return.

Pausing, stopping or choosing another source cancels the pending transition.

<p align="center"><img src="user-guide/build175/tv-wave-fallback-en.png" width="800" alt="Music when offline settings on Android TV"></p>

## Queue and playlists

Open **Queue** to inspect the current list, remove items or move them. The add
icon on a track becomes a check mark once it is already in the queue.
Regular lists support shuffle and repeat. My Vibe manages a short upcoming
sequence itself; ordinary queue modes do not apply to it.

Local playlists contain references to your device/USB tracks. Create a playlist,
rename it, add/remove tracks and enter editing mode to change their order.
Use **Sort playlist** to preview a new order before applying it. Move a selected
group to the start, end or before a track you find by name. Use the drag handles
or up/down controls for manual changes. **Undo reorder** restores the previous order.
Removing a playlist item keeps the underlying file.

Yandex playlists are separate server lists. You can create and edit your own
playlists, rename them and add/remove/reorder tracks. Drag the handle in the
Yandex playlist editor, or use the position command for an exact move with a remote.
Other users’ playlists
are available for listening; the app does not grant editing rights to them.

## Select several tracks

Choose **Select tracks** in a track list, then select cards or checkboxes.
On a remote, press OK. Selecting does not start playback, and loading another
page keeps your choices. **Add to queue** adds available tracks in the order
selected, skipping existing queue members. **Add to local playlist** adds device
and USB tracks to an existing playlist or creates a new one. Yandex tracks can
join the queue but cannot join local playlists.

The action bar stays visible while you scroll in selection mode. Cancel or Back
clears the selection. Changing section, profile, source, filter or search also
clears it. Your audio files stay untouched. If a local track disappears before
saving, the whole playlist change is rejected; adjust your selection and retry.

<p align="center"><img src="user-guide/build175/phone-bulk.png" width="280" alt="Selecting multiple local tracks with the available actions"></p>

## Offline music

**Settings → Offline cache settings** contains the shared cache switch, Wi-Fi-only
rule and download quality. These apply to every profile.

**Profiles → Profile settings → Profile offline cache** contains the selected user’s
folder, synchronization, integrity check and clear command. Turn the cache on in
General settings and sign in to that profile’s Yandex account to change folders
or synchronize. Back returns to the relevant general or personal settings.

**Library → Offline** contains the downloaded tracks and **Play downloads**;
settings and track lists remain separate.

1. Enable the cache and choose the Wi-Fi rule in General settings.
2. Open **Profiles → Profile settings → Profile offline cache**, select
   **Sync liked tracks** and wait for completion.
3. Open **Library → Offline** and play the list or a track.

Only liked tracks and their covers are synchronized. Favorite artists, albums
and whole playlists are not downloaded automatically. New track likes queue a
download once Yandex confirms the change, provided the cache is enabled and the
connection meets the Wi-Fi-only setting. Pending downloads survive a restart and
resume when a suitable connection returns. Unliking or blocking a track removes
its cached file and cancels a pending download. Use synchronization for likes made
outside YMPlayer or to retry missing downloads. Collections remain specific to
both the profile and its Yandex account.

In 2.6.5-build125, routine sync and a full integrity check are separate actions:

**Sync liked tracks** checks your current collection and downloads missing files.
New audio downloads take priority over artwork repairs and metadata updates for
saved tracks. Completed audio files are not read in full again. The first check
on a new storage device lists its files. Sync can continue with the screen off.
After a brief network interruption, it resumes the interrupted download when
a suitable connection returns.

**Check and repair cache** rereads saved audio and artwork, checks their checksums
and downloads damaged or missing files. Use it if you suspect corruption,
including damage that leaves the file size unchanged. This action also requires
a signed-in account and a connection that meets the Wi-Fi-only setting. Checking
a large collection can take time; use the same cancel button to stop it.
Completed, verified downloads are kept.

The list opens without auditing every audio file. A verified, unchanged download
does not need another whole-file read before each Play or Next. New or changed
files are checked again. Use **Check and repair cache** to repair a damaged download; Offline mode
does not replace it with an online stream.

Original artwork is saved with the audio and read from your selected cache
folder, including USB storage. Tracks without source artwork show the app logo.
If a cover disappears, check access to the folder. Sync downloads missing artwork;
the full check repairs damaged images. Moving the cache does not require
downloading intact artwork again.

Selecting **Offline** immediately shows that preparation is in progress. It does
not wait for a local-folder or USB scan. The saved catalogue speeds up the first
opening after launch; changed entries are read again. A new or slow storage device
can take longer. Stop, selecting another source or switching profiles cancels the
pending switch. Access and integrity checks for the selected audio file remain.

Switching from Offline to My Vibe preserves the offline track, position, order,
shuffle and repeat mode. Selecting the **Offline** shortcut resumes from that
point. Restoring the app respects a manual pause. If the saved track was removed,
an available track is selected. Profiles and Yandex accounts have separate sessions.

You can disable the cache on an always-online TV with little storage. This stops
synchronization and prevents new playback requests from using cached music.
Existing downloads remain; use the delete command to reclaim space. Re-enabling
the cache makes retained downloads available again. The switch applies to the
device, while downloaded collections remain account/profile-specific. My Vibe’s
temporary next-track preparation is separate from this permanent cache.

## Cache location and MP3 export

Open **Profiles → Profile settings → Profile offline cache → Choose cache folder**.
With shared caching enabled, choose a regular device or USB folder. Every Yandex
profile has its own location; one can use private storage while another uses USB.
Music folders in the local library remain shared.

- Empty folder: the app creates its own YMPlayer2-offline-… subfolder and moves
  only this profile’s cache, preserving other profiles and unrelated files.
- Existing portable cache for the same account: confirm attaching and merging.
  Valid audio is reused without downloading it again. Two profiles cannot use
  the same live root; separate subfolders on one drive are allowed.
- Old cache: choose a set and confirm conversion. This requires a connection and
  the current account’s confirmed Liked tracks. Matching songs are imported;
  the original unbound old set is retained.
- Another account or an unsupported newer format: attaching is refused without
  rewriting those files.

Free space is checked before copying. Files and checksums are verified before
committing the new location and removing the old managed cache. **Cancel move**
keeps the original until commitment; afterwards cleanup finishes. **Move to
internal storage** moves only this profile. Keep the USB drive connected.
A missing drive or revoked access does not silently select another location.

Updating adopts known old caches in place without downloading them again. When
shared caching is off, conversion waits until it is enabled; paths and files stay.
Private caches are removed with the app or profile. A cache in a regular shared
folder survives. After reinstalling or moving devices, sign in to the same Yandex
account, grant Android folder access again and select the complete folder containing
**ymplayer2-cache.json**, audio, artwork and checksums. Copy the entire folder.
Sign-in credentials, settings and playback queues are not stored in it. App-private
folders are unsuitable for keeping files after uninstalling.

Synchronization reuses matching files, downloads missing songs and removes unliked
tracks only from this profile’s managed cache. A full check repairs damaged files.
Older app versions do not support the new cache; keep a backup until you have
verified the result. [Implementation and checks](OFFLINE_CACHE_2_8_1_VERIFICATION.md).

In **Library → Offline → …**, or the **…** menu of a Yandex album/playlist,
select **Export MP3 (to USB / folder)**. Choose **128, 192, 256 or 320 kbps**
(320 by default; no Auto option). This saved choice controls output files,
independently of streaming and cache quality. Edit the filename template, check the
preview and choose **Choose folder and export**. The template is saved;
**?** opens the variable reference.

| Variable | Value |
| --- | --- |
| `{number}` | Position in the exported list, starting at 01 |
| `{artist}` | Original artist name |
| `{title}` | Original track title |
| `{album}` | Album name, if available |
| `{id}` | Track ID |

<p align="center"><img src="user-guide/build175/export-en.png" width="300" alt="MP3 export settings with filename template help"></p>

Example: `{number}. {artist} - {title}`. The .mp3 extension is automatic.
Unsupported filename characters are replaced; slashes do not create subfolders.
Existing files are kept and collisions receive (2), (3)… suffixes.

All pages are exported in list order. Export does not add entire albums or
playlists to the permanent liked cache. Verified downloads in the current
account are used first; other tracks require a connection and an available full
source. An MP3 with the selected bitrate may be copied without recompression.
MP3 at another bitrate, supported AAC and other sources are converted locally
to MP3 at the selected constant bitrate, 44.1 kHz, with track tags. Protected or unavailable
tracks are not replaced with previews. Conversion cannot improve source quality.
The output is independent of YMPlayer; an older hardware player must also support
the drive, filesystem and this MP3 format.

Transfers continue in the background with a notification. **Stop export** removes
the current temporary file and keeps completed MP3 files. The result shows
completed/failed counts. After process termination, start export again. A writable
SAF folder with measurable free space is required; a file manager must support
the system folder picker, rather than merely being able to browse USB itself.
The next export cleans up the app’s interrupted temporary files and keeps
completed MP3 files.

## Audio quality and equalizer

**Settings → Audio quality** has independent choices for **Online playback**
and offline downloads: Auto, 128 kbps, 192 kbps, 320 kbps and Maximum. The API’s
available files determine the actual format/bitrate; the app does not transcode
each track to the selected number. **Auto and Maximum currently work the same
way: both select the highest available bitrate. Auto does not adjust quality
to connection speed.** For128,192 and320 kbps, the player selects the best
available option at or below the chosen value, or the closest higher option
when none fits.

A change affects newly requested streams/downloads. It does not rewrite the
current track, already prepared My Vibe audio or existing downloads. To replace
the whole offline cache at a different quality, change the setting, delete its
files and synchronize again.

The player’s equalizer/DSP button opens an external app or system panel. Use
the More menu to choose a different handler. YMPlayer2 has no built-in
multiband equalizer.

## Internet connection

Radio, Clips and Yandex Music allow five seconds for the connection to become
available. If it does not, **No internet connection** and **Retry connection**
appear. Retry starts a fresh five-second check. When the connection returns,
the notice disappears and the catalogue reloads. Service errors are shown
separately when internet access is available.

Local files, USB and the offline cache stay available without internet access.
Switching to them clears the notice. A stopped player does not start just because
the network returns; an explicit retry can reconnect failed playback. Clips keep
their position and paused state. If the first connection arrives while the clip
screen is in the background, return to that screen to start the video.

## Audiobooks

Use a Yandex profile to open **Books**. If you are using Local, choose a connected profile or confirm that you want to connect an account. Availability depends on your subscription. Some editions require the Yandex Books option.

### Find and play an audiobook

1. Browse **Catalog** or **Genres**, or enter a title or author in **Books**. Music search, local files and USB folders stay separate.
2. Select **Filters** in the results. Filter by publication year or show only books with a single chapter or multiple chapters. Sort by popularity, date or title. Filters apply to the pages already loaded and to any additional results you load.
3. Open an edition and select **Listen** or choose a chapter. A partially played chapter resumes at its saved position. A finished chapter starts over. Use **About the book** to expand the description.
4. Drag the slider in the current chapter row, or use **−15** and **+30** to seek in seconds. Previous and Next switch chapters. From other screens, tap the book title in the mini player to return to the chapters. The system media card receives the artwork, author, book and chapter titles.
5. In **Catalog → Continue listening**, tap ▶ beside the current book to resume it without adding it to your favorites. Tap its title to open the chapter list. If the saved chapter is unavailable, choose another one. Select **Listen again** to restart a finished book.

<p align="center"><img src="user-guide/build180/books-catalog-en.png" width="260" alt="Search with filters"> <img src="user-guide/build180/books-genres-en.png" width="260" alt="Audiobook genres from Yandex"></p>

<p align="center"><img src="user-guide/build186/books-resume-en.png" width="260" alt="The current book from Yandex"> <img src="user-guide/build188/books-progress-en.png" width="260" alt="Finished chapters and remaining time"></p>

### Continue on another device

Sign in to the same Yandex account. **Continue listening** shows the one book Yandex suggests. When you open the catalog, return to the app or resume listening, YMPlayer2 checks the book, chapter and position. If you started another title on a second device, it replaces the book on pause here. A book already playing keeps playing. When Yandex returns no title, this section stays hidden.

YMPlayer2 sends your listening activity and chapter progress to Yandex during playback. Pause while online before switching devices. To return to another book, open **My shelf → You recently listened to** or find the book in search.

The chapter list shows how much time is left. Reaching the end of a chapter marks it as **Finished**. Skipping to the next chapter leaves it unfinished. Select **⋯** beside a chapter to **Mark as listened** or **Mark as unplayed**. These actions leave your shelf and downloads unchanged.

You can resume offline if the audio is already on your device. Otherwise, reconnect and retry. When the connection returns, YMPlayer2 sends pending edits to Yandex unless the account has a newer change for the same chapter. If you see **Progress not synced**, tap **Retry**.

After reconnecting, YMPlayer2 checks progress, sends pending changes and asks Yandex which book to resume. Seeking while paused updates your position without starting a new listening session.

### Books and the music player

If you left the app in the **Books** catalog, press the hardware **Play** button once as soon as the app opens. You can leave the chapter list closed. The player waits for your profile, checks the chapter and position with Yandex, then resumes the book. Offline playback requires a saved copy of the chapter. If the book cannot resume, the player will not switch to music.

While the player is fetching this information, **Pause**, **Stop** or switching to another section cancels the request. This also applies when you choose a chapter. If the book cannot start, your paused music stays paused. While you browse another book, the hardware Pause button controls the book you hear.

Hardware media buttons control chapters in **Books**, videos in **Clips**, and the main player elsewhere. Open **Player** to return to your music queue and resume the track. Each device keeps its own music queue and position. Only audiobook progress is shared across devices.

YMPlayer2 returns to the last section after a restart or when you bring it back to the foreground. If you left the chapter list open, it reopens that book for the same profile. Your playback startup preference still applies.

### My shelf and offline listening

**My shelf** has two lists from your Yandex account.

- **You recently listened to** shows chapters in the order Yandex returns them. Tap ▶ to resume that chapter or its title to open the chapter list. The history can include books you never liked. Refreshing keeps the pages you have expanded. If a chapter becomes unavailable, tap its title to choose another chapter from the book.
- **Saved for later** shows your favorite books. Open a book and tap **Add to my shelf**. It also appears in Yandex Music. **Remove from shelf** removes your like in Yandex even when downloads are off.

Reopen or refresh the shelf to see changes made on another device.

Once Yandex confirms removal, YMPlayer2 deletes the shelf download. Your listening position and temporary cache stay intact. If Yandex is unavailable, the player keeps the last confirmed list and files until the shelf refreshes successfully.

Open **Profile settings → Audiobook settings** or tap the gear on your shelf. Both options are independent, apply to the selected profile and are off by default.

| Setting | What stays on this device |
| --- | --- |
| **Cache the entire current book** | Chapters load ahead during playback. If you start another book by mistake and switch back, chapters that have already loaded play without downloading again. This leaves your shelf unchanged. |
| **Download favorite books** | Only titles in **Saved for later** download automatically, including new additions. The shelf shows progress and offline availability. Turning this option off cancels unfinished downloads and keeps completed ones until you remove the books from the shelf. |

Under **Favorite books folder**, choose a folder on your device or USB drive. YMPlayer2 checks free space and moves the profile’s shelf downloads. Use **Move back to app storage** to reverse the move. The music folder and temporary book cache stay in place. Keep the drive connected throughout the move. Uninstalling the app removes its private data. Files in the chosen folder remain on the drive. To use them again, connect the same Yandex account and select the same folder. Once the shelf refreshes, the app marks matching books with a complete set of verified chapters as available offline.

After a temporary network error, YMPlayer2 retries when you reconnect or at the next connection check. A manual pause stays in effect. If a chapter file goes missing, retry shelf synchronization to check for missing files and download them again. Reconnect the original drive to move downloaded books. If the folder is empty, you can switch back to app storage without the drive.

The book cache and automatic shelf downloads share the download quality and **Wi-Fi only** options with music. Downloads need a network connection and access to all chapters. Before a trip, wait for **All chapters available offline**. Without a connection, open **My shelf** for books downloaded from your shelf.

<p align="center"><img src="user-guide/build188/books-playing-en.png" width="260" alt="Player in the active chapter row"> <img src="user-guide/build186/books-shelf-en.png" width="260" alt="Recently played chapters and books saved for later"> <img src="user-guide/build182/books-settings-en.png" width="260" alt="Book cache and folder settings"></p>

### Download a book as MP3

Available since **2.12.1-build188**.

1. Open a book and tap **Download as MP3** beside the shelf button above the chapters. You can export a book without adding it to your shelf. All chapters must be available.
2. **Export MP3** shows the path to the first file. Choose a bitrate. Books default to **128 kbps**. The player remembers this setting separately from music.
3. Tap **Choose folder and export**. Pick a folder on the device or a USB drive. The player creates a folder for the author with a subfolder for the book.

<p align="center"><img src="user-guide/build188/books-mp3-action-en.png" width="270" alt="Download as MP3 next to the shelf button"> <img src="user-guide/build188/books-mp3-en.png" width="270" alt="Chapter path and bitrate options"></p>

For example, the first file might be `Maria Ivanova/Island Journey/01. Part 1.mp3`. Chapters follow the order in the book. If the edition title has no identifiable author, the player uses **Unknown author**. The music filename template has no effect on books.

The player uses chapters already on the device. Missing chapters require a connection. Removing a book from the shelf or clearing the cache leaves exported MP3 files intact. If a file already exists, the new copy gets a suffix such as ` (2)` or ` (3)`.

## Music videos

**Clips** requires Yandex sign-in and a network connection. Audio and video do
not play at the same time. Tap the video to show or hide controls. During playback
the controls hide after five seconds; they remain visible when paused or on error.
Buttons respond to the first tap. You can switch from touch to remote controls.

**← Back** and the system Back button close the video and return to the section
you opened it from. The clip stays paused; music/radio does not resume automatically.
The return section also survives process termination. Older sessions
without that record return to Player.

Selecting **Clips** again starts playback from the saved position. Restoring
the app preserves its previous play/pause state. While a requested start is
buffering, the button shows Pause; you do not need a second Play press.

The screen stays awake while a clip plays or buffers, preventing the Android TV
screensaver from covering the video. Pausing or leaving the video player restores
the device's normal idle timer.

The center button plays/pauses; the side buttons select the previous/next clip.
The **NOW** panel shows the current title and artist, **NEXT** shows the next
clip. Its name may be pending while the next item is being found. The current
panel’s background darkens from left to right as playback progresses; the next
panel is unaffected. Rotation keeps the clip and playback position.

On a remote, the first arrow/OK press reveals hidden controls and focuses
play/pause. The next press operates the controls. Media Play/Pause/Next/Previous
buttons also work. The headset button toggles playback. Fast forward and rewind seek within the current video. **Stop** pauses it. **Back** returns to the section where you opened Clips.
After using touch controls, press OK once to select play/pause and again to activate it.

<p align="center"><img src="user-guide/build175/tv-clips.png" width="800" alt="Android TV video controls with the current and upcoming clip"></p>

*Android TV clip player with a test video.*

## General and profile settings

Use the gear for device-wide settings such as audio quality, the offline cache
switch, updates and diagnostics. Open **Profiles → Profile settings** for
language, size, theme, skins, playback on app open and the active profile’s
cache folder. A Yandex profile also has [Music when offline](#music-when-offline).

<p align="center"><img src="user-guide/build175/phone-settings-en.png" width="280" alt="Device-wide settings"><img src="user-guide/build175/phone-profile-en.png" width="280" alt="Settings for the Local profile"></p>

## Language and skins

Choose **Profiles → Profile settings → App language**. Auto follows the system and is the default.
The list includes Belarusian, English, French, German, Kazakh, Russian, Spanish
and Ukrainian, ordered by their English names. Each entry also shows its native
name. Changing language keeps playback running and leaves your music, playlist
and skin names unchanged.
From2.8.0 the language choice is saved separately for each user.

### Skins and backgrounds in 2.11.2

Under **Profiles → Profile settings → Skins**, tap a card to preview the colors
throughout the screen, including the header and navigation. Jade (Нефрит), Iris
(Ирис), Ruby (Рубин) and Amber (Янтарь) join the four existing skins.

Scroll the **Background** row sideways to see **Skin default**, **Solid**,
**Aurora**, **Waves**, **Fabric** and **Grid**. Each card previews its own background.
Starting with **2.12.1-build188**, the pattern continues behind the section buttons at the bottom or along the side.
You can also change just the background of your current skin. **Apply** saves both
choices for this profile. **Cancel** or leaving without applying restores the previous
appearance. Before deleting or replacing an imported skin, switch every profile using it to another skin.

<p align="center"><img src="user-guide/build188/phone-skins-en.png" width="280" alt="Skin preview with waves behind the bottom navigation"></p>

<p align="center"><img src="user-guide/build188/player-rail-en.png" width="510" alt="Waves behind the side navigation in landscape"></p>

In **Profiles → Profile settings**, **Appearance** chooses Dark, Light or System. The choice is saved immediately
and survives app termination. System follows Android’s current light or dark theme. **Skins** chooses the palette and
supported icon artwork. Built-in Oxide (Оксид), Harbor (Гавань), Olive (Олива)
and Silver (Серебро) skins have both
dark and light palettes.

For a custom skin, download a **.ymskin** package and import the whole file; do
not unpack it. Review the preview before applying. An invalid package does not
replace the active skin. Switch away from an imported skin before deleting it.
Deletion leaves the original downloaded package intact. Skins do not move buttons
or change their actions, the launcher/TV logo or the K4811 sidebar’s styling.
See [skin packages](../skins/README.md) and the [author guide](SKIN_AUTHOR_GUIDE.md).

<p align="center"><img src="user-guide/build175/phone-language-en.png" width="280" alt="App language settings for the current profile"></p>

## Interface size

Open **Profiles → Profile settings → Interface size**.
Drag the slider or tap **− / +**. The player and navigation resize immediately
while the controls stay in place. **100%** resets the preview. **Apply** saves
the size for this profile. **Cancel** or leaving without applying restores the previous size.

<p align="center"><img src="user-guide/build178/phone-scale-en.png" width="280" alt="YMPlayer2 · scale · Build 178"></p>

The range is 50–200% in 10% steps. On a remote, Left and Right adjust the slider. Up and Down move focus. Android display settings stay unchanged.

The main player does not scroll. On a tight screen its enlargement is limited
to keep the main controls visible. Other pages can scroll. Video controls and
text use the selected size when opened; the video's aspect ratio is preserved.
The separate K4811 sidebar keeps its own dimensions.

## K4811 sidebar

This panel is intended for **K4811** head units. Open **Settings → Sidebar**,
grant Android’s display-over-other-apps permission and enable it. A short swipe
from the configured edge opens the panel; its small gesture area is invisible.

Choose which controls to include: volume up/down, mute, play/pause, home, menu,
back, sleep and reboot. Hide is always last. Disabling all optional controls
disables the panel. Reboot asks for confirmation. The menu opens the K4811 app
list, and play/pause controls the active player. Auto-hide can fold the panel
after eight seconds. This vendor integration is not a general promise for all
Android devices.

## Updates, diagnostics and donations

**Settings → App update** can check on launch, at most once daily. Use the
manual check whenever you need it. Download an offered release and approve
Android’s installation prompt. If GitHub is unavailable, choose the backup
download when offered. The APK is checked before the installer opens.
Automatic checking does not mean silent installation.
On Android6/7, the installer permission step opens the global security settings
and the **Unknown sources** switch instead of a per-app permission page.

New events identify the operation and result category: network, server, access,
unavailable item, response format, no new tracks, decoder, storage or application.
Where available, they include the HTTP status, DNS/TLS/timeout cause, Media3 code,
returned/accepted track counts and wave recovery attempts. These help separate
causes; an error code alone does not prove a server fault. Secrets, stream URLs
and API response bodies are excluded.

From2.8.0, the journal also records playback commands, the controller identity
Android provides (including its package identifier), and when the app window
enters or leaves the foreground. System UI can appear as the app's media
notification controller; that does not always identify the original widget
or the user's gesture.

**Settings → Diagnostics** lets you inspect, refresh, clear and export the
error journal to Downloads. After a crash, reopen the app and export the log
before clearing it. From2.3.3, it includes the last Java exception type and
stack without exception messages, device/display settings and the selected
keyboard. Android11+ also provides system process-exit reasons; Android10
does not support that part. Search text, track titles and tokens are not
recorded. Reports stay on your device until you choose to share them.

Radio connection, playback and error events also appear in the journal,
without stream URLs, station or track names, or tokens.

On Android6–9, export opens the system file picker instead: choose
a destination and save the report. A toast confirms the result. Cancelling
the picker does not save a file.

**Clear** removes the saved crash and events and hides older system exit records
from later exports. A useful bug report includes the app version,
device/Android version, music source, steps, journal and a screenshot if relevant.
Use [GitHub Issues](https://github.com/reziarlleh/YMPlayer2/issues) or the
[4PDA topic](https://4pda.to/forum/index.php?showtopic=1127108). Keep passwords,
tokens and live sign-in codes out of public reports.

**About** is available from Settings and from the wide header logo. It shows
the version, GitHub link, donation button and QR code. Scan the QR code with
your phone when using a TV; it leads to the same donation page as the button.

<p align="center"><img src="user-guide/build177/phone-about.png" width="280" alt="About with version 2.11.1-build177, project link and donation QR code"></p>

## Quick troubleshooting

| Problem | Check |
| --- | --- |
| Code accepted in the browser, sign-in still pending | Return to the account page; check network/profile and request a new code if it expired. |
| No device tracks | Add the folder through Music folders, grant access and refresh the library. |
| USB entries unavailable | Reconnect storage and check folder access. Playlist/history metadata is not a substitute for the source file. |
| Downloaded likes are missing | Check the cache switch, profile and synchronization. Check pending downloads and the Wi-Fi-only setting; a queued like may still be waiting for a connection or a successful transfer. |
| Downloads sound unchanged after changing quality | The setting affects new downloads. Delete the cache and synchronize again to replace it. |
| Custom skin will not import | Select the complete .ymskin file and check its package format. The active skin remains in place on error. |
| No equalizer available | Install a compatible equalizer/DSP or select an available system handler. |
| GitHub cannot be reached | Use the backup update source or the APK attached to the 4PDA topic. |




## Radio

**Radio** sits between **Search** and **Clips**. When you open it from the **Local**
profile, the player offers to select a Yandex profile or connect an account.
Your station collection uses that profile's Yandex account.

- **Collection** shows favourite stations followed by the general catalogue.
  The player's heart adds or removes the station, rather than liking the song
  currently on air. Each profile has its own collection on Yandex.
- **Cities** opens a searchable city picker. A city selects local station streams;
  **All cities** clears this filter.
- **Genres** filters the catalogue; **All genres** clears the filter.
- **All stations** shows the general catalogue and loads more as you scroll.
  Cities, genres and search results use a vertically scrolling station grid.
  After a network error, **Retry** continues without losing the stations already loaded.
- **Search all stations** always searches the full catalogue, regardless of the
  city or genre filter. Clear the search field to return to your filter.

Each station has separate heart and Play buttons: the heart adds or removes
it from your collection, and Play starts the stream. Select its image/name to
open a larger card with the description supplied by Yandex. **Back** returns to
the same list, scroll position and remote-control focus. Opening the card does
not change the stream currently playing. The player shows the station,
city, and **On air now** title/artist when supplied by the station. **Stop** closes
playback; **Play** reconnects to the current live broadcast. Radio has no seeking,
repeat or shuffle. It retries temporary network failures; stopping, switching
profiles or starting music/clips cancels those retries. The last station is saved
per profile. In **Auto**, opening the app resumes a station that was playing and keeps a stopped station stopped. Live radio returns to the current broadcast,
not a saved timestamp.

Collection keeps two horizontal carousels: favourites and all stations. Both
load more as you scroll, without a separate More stations button; Retry remains
available after a loading error. Its
player stays below them in portrait and to their left in landscape. Other pages
use the main area for the grid, with the selected stream in the mini-player.
Touch and remote controls are supported. Background playback uses the same
notification and media controls as music; the mini-player returns to Radio.
Starting music or a clip stops the station. Broadcasts are not downloaded to
Liked Songs offline. Show subscriptions and liked radio tracks are not included.

For CWG, select YMPlayer2 as the external player and allow CWG notification access.
In the tested CWG3.6.3-R2, long-press Play to choose a player. CWG shows the station
logo and current song/artist. Its Pause closes the stream; Play reconnects to the
live broadcast. The logo may appear after the text while the image downloads.

[The stable release](https://github.com/reziarlleh/YMPlayer2/releases/latest) updates the existing app and keeps its data.

The previous and next media buttons on a headset, a remote or the system player
tune stations in the list where you started playback. The radio panel has the
same buttons. In **Collection**, starting a station from **All stations** sets
the full catalogue. Starting from **Favourites** sets the favourites list.
Cities, genres and search results have their own lists. The playback order stays
the same while you browse another list or leave Radio. Next loads further pages
as needed. Once a list of two or more stations is fully loaded, the buttons cycle
through it. After **Stop**, the buttons select a station until you press **Play**
to start the stream.

<p align="center"><img src="user-guide/build175/tv-radio.png" width="800" alt="Android TV Radio with playback controls and the station carousel"></p>

## Returning to your session

Open **Profiles → Profile settings → Playback on app open**. Each profile chooses:

- **Auto** — the default; keeps the existing restoration rules described below.
- **Off** — does not automatically start saved playback. Audio already playing
  in the background continues when you open the UI. Manual Play still works.
- **On** — continues the selected source whenever you open the app, including
  returning to an existing paused background player. It keeps the track, queue
  and position; radio returns to the live broadcast. An empty local queue stays stopped.

Rotation and navigation inside the app do not trigger another start. Ordinary
profile switching opens the other profile paused. A newer Pause, Stop, source
or profile change cancels a pending start; On applies at the next real UI entry.
A background service starting only for system media controls is not a UI entry.

The following describes **Auto**.

The app remembers the selected section and last player. Music and clips
return to their saved position. Playing content
resumes, while paused content stays paused. Radio restores the same station
and its playing/stopped state, using the current live broadcast. Only the last
source resumes, without another player starting alongside it. Radio also saves
its selected tab, search query and filter separately for each profile.

Disconnecting Bluetooth or headphones may pause the music. Reopening the app
keeps that pause; press Play to continue. Stop ends playback and resets the
position to the beginning of the track.

Dismissing the system media card
keeps the selected track, paused position and prepared Vibe tracks. Reopening
the app stays silent. Use Stop in the app or the TV panel to reset the Vibe.
A background service started only to provide media metadata stays silent and
does not replace your saved playback mode. A temporary account-storage error
does not erase the selected track or position; online playback still needs a working sign-in.

The Vibe queue survives app restarts together with its prepared audio files
and previous track.
Saved playback can continue from these files while the internet reconnects.
A saved pause keeps the same track and position; background preparation does not
select another track. New recommendations are requested as you advance.
Explicit Stop clears the window for a fresh start. Applying changed settings with
**Start My Vibe** immediately starts a new selection. Selecting **My Vibe** again
keeps the same queue, track and position, continuing playback or resuming a pause.
Once the prepared tracks run out, the player waits for a connection or
[switches to the fallback source](#music-when-offline) if you enabled that setting.

A temporary network error does not replace the selected song with the next one
at the beginning. Reconnecting does not undo Pause or Stop. If you need to sign
in again, the queue is retained for the same account; another account does not
inherit its Vibe.

Position is saved once a second and when leaving the screen. An abrupt process
termination can lose a short final interval; a power loss before the OS writes
the data to storage cannot be recovered reliably. Backgrounding a clip pauses
its video while retaining its previous play intent. Returning restores that
intent; an explicit Pause or Close saves a paused session.

Booting the device or querying media metadata does not start playback. Resume
happens when you open the app. If you left the clip player and selected another
section, that section opens; the clip position remains available when you open
Clips again. An unavailable USB/file, missing login or network failure can prevent
playback. Select an available source or retry.


Missing local artist, album and genre tags use labels in the selected UI language.
Real names remain unchanged. Older ambiguous labels are re-read from the original
media on the next library refresh when the folder or USB drive is available; archived names are kept verbatim.

---

[The documentation verification note](USER_GUIDE_VERIFICATION.md) records how
the 2.11.0 screenshots were captured.


If temporary audio cannot be saved, check free storage space and storage access.
The prepared current track keeps playing. After fixing the storage problem,
use the wave retry control to resume preparation. Storage errors do not trigger
automatic network retries.
