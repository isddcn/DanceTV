# DanceTV player guide

[English home](../README.md) · [中文指南](README.md) · [Downloads](https://github.com/isddcn/DanceTV/releases/latest) · [Server setup](../server/)

Updated 2 January 2027 · TV 1.0015 · Mobile 1.0034 · Classic 0.1007.2 · Controller Compat 0.1003.32

[Setup](#1-choose-a-screen) · [Storage](#5-organize-your-library) · [Cloud drives](#8-webdav-and-alist) · [Controls](#9-phone-motion) · [Camera](#11a-camera-play) · [Casting](#11b-independent-casting) · [Playing](#12-play-a-song) · [FAQ](#16-frequently-asked-questions)

## 1. Choose a screen

- **Android TV or box** — Install TV. Start Mobile on a phone and connect it to the TV over your local network.
- **Tablet** — Use Tablet mode in Mobile. Its built-in front camera can track a single dancer. Other players can join with phones for handheld play.
- **Phone and external display** — Use Phone mode with independent casting. Your phone runs the game and the display shows the stage.

Local play works without an online account. Public builds have no preset server. Rankings, rooms, online battles and the QR web controller require [configured services](../server/).

## 2. Get ready

Clear space to reach in all directions. Use a wrist strap for handheld play. Charge your device and check free storage before adding songs. Each handheld player needs a separate input device. For camera play, leave enough room for the camera to see you from head to toe.

## 3. Choose a download

| APK | Minimum Android | Use |
| --- | --- | --- |
| TV | 6.0 | Televisions and boxes with .dtv songs |
| Mobile | 8.0 | Phones and tablets with .dtv, .ipk or .jdtv songs |
| Classic | 4.4 | Older TVs |
| Controller Compat | 4.0 | Older phones as motion controllers |

The remaining steps describe TV and Mobile. On a tablet, open Settings and select Phone mode at the bottom right. Use the Tablet mode button on the phone home screen to switch back.

## 4. Install on a TV

Check the operating system under device information. Download the TV APK from [Releases](https://github.com/isddcn/DanceTV/releases/latest). Copy it to a USB drive or transfer it to your TV. Open it with the TV file manager and follow the installation prompts. If necessary, allow that file manager to install the APK, then revoke the permission. For a non-Android TV, connect a compatible Android box via HDMI.

## 5. Organize your library

Use compatible packages you have permission to use. Downloads include no songs. The top folder can have any name.

```text
DanceTV/
  songs/
    songs and packages go here
    covers/
  skin/
    default/
      skin.json
  list/
    song_index.json
```

Select **DanceTV**, the parent of `songs`. The index and external skins are optional. Extract the [skin pack](../skin/) here, avoiding an extra nested skin folder. Change language and appearance in display settings. Once copying finishes, choose Settings → File settings → Refresh song list. On a phone, open Game settings → Game files. Unchanged songs can reuse cached data.

## 6. Local and USB storage

Grant file access when prompted. Select internal or removable storage and browse to the library root. The first scan runs in the background. On writable storage the app can save the missing index. On read-only storage it may only keep a device cache. Keep the drive attached during scanning and play.

## 7. SMB shares

Share the library on a NAS or computer. Give your account permission to list and read folders, plus write permission if you want the shared index saved. Connect both devices to the same network. In file settings, select SMB and scan for shares. Select a share or choose a host and sign in. For a share named Media, try `smb://192.168.1.20/Media/`, then open DanceTV. Check access to the actual subfolder if login works but the folder is empty.

## 8. WebDAV and AList

Run AList on your computer, NAS or server. Authorize the drive there. Give a separate AList user [WebDAV read access](https://alistgo.com/zh/guide/advanced/user.html) to the library. Keep cloud tokens and cookies on the server. Use the **AList account** in DanceTV.

### Baidu Netdisk

Add Baidu Netdisk under Storage in AList and mount it at `/Baidu`. Follow the [driver instructions](https://alistgo.com/zh/guide/drivers/baidu.html) to obtain a refresh token. For a DanceTV folder in the drive root try `https://nas.example.com/dav/Baidu/DanceTV/`. For direct downloads select the Baidu CDN user agent. If direct links fail, try AList's native proxy with the default user agent.

### Quark Drive

Mount Quark at `/Quark` with root folder ID `0`. Follow the [driver instructions](https://alistgo.com/zh/guide/drivers/quark.html) to authorize the account. Choose native proxy and disable transcoded URLs. Use the default user agent and try `https://nas.example.com/dav/Quark/DanceTV/`.

### Verify the path

Replace the example host and path with those visible to your AList user. If `/dav/` already lists songs, stop there. In WebDAV settings, test the connection, select the library, then refresh. A successful listing alone does not guarantee playback. Check whether range requests return HTTP 206 with a valid Content-Range.

**WebDAV never writes the remote index.** DanceTV first uses its local cache, then tries the remote index if needed. Scans are cached on the device. Changing accounts, URLs or devices may require another scan.

## 9. Phone motion

On the host, open Settings and note its IP address. Connect your phone to the same local network, open Mobile in Phone mode, choose Other and enter that address. Select phone motion, bind your player card and hold the phone in your right hand. For casting from the phone itself, select the local option and skip IP entry.

## 10. Bluetooth motion controllers

Use Android 12 or newer on the device receiving the controller. Pair and connect in system Bluetooth settings first. Select the device in the motion controller menu. For a phone bridge, connect Mobile to the host using Other before activating the controller. On compatible tablets you can connect directly under motion and heart rate settings.

## 11. QR web controller

After setting up the relay and browser controller, configure the host's network services and enable Quick Connect. Scan the code on the **game home screen** with your phone. Allow motion access in a compatible browser. If entering manually, use the address and number shown by the game. To replace a number use the network settings.

## 11A. Camera play

Choose a song with a camera icon. In Tablet mode, open Settings → Motion and heart rate → Camera motion. On a phone select the host or start local casting, then choose camera motion. Allow camera access. Place the device near the screen with the front camera facing you. Keep your wrists and feet visible. Wait for tracking to settle or use Calibrate on the avatar screen.

- **Right hand, blue pointer** — Hover over a visible target for two seconds. Move away to cancel.
- **Left hand, red pointer** — Move to the center to open controls. Hold a button for two seconds. Up and down scroll when available. Side buttons change sorting or groups where supported. The center goes back.
- **Relax both hands** to stop input. The left hand takes priority. During play your movements are scored. Leaving the frame can pause the song.

## 11B. Independent casting

Connect through Android's system casting controls. In Phone mode select local play → Independent casting → Start. On a tablet open Settings → Independent casting. Confirm the external screen shows the game and the device shows controls. If both screens mirror each other, the route may not expose a separate display.

Run automatic audio and video calibration. Allow microphone and camera access. Keep the external speakers audible. During the countdown, align the front camera with the target on the display. Hold steady until the test finishes. Repeat after changing displays or audio routes. Exit independent mode to restore local play, then disconnect in Android if needed.

## 12. Play a song

Select a song, choose the dancer to follow and confirm your player card. Choose any battle or workout options before pressing Start. Read the cues at the lower right for upcoming moves. Feedback at the top shows how each move scored. At the end, review stars, special moves and your score.

## 13. Browse and practice

Browse songs by group, explore themed collections or search by part of a title. The camera icon indicates camera support. Resolution labels describe video quality. Pause during a song to add it to favorites. Use watch mode to practice or automatic play to let the game choose.

## 14. Player cards and activity

Select your existing card before starting so records stay together across sessions. Review recent songs, time and calorie estimates on Home. Compatible heart rate broadcasts can be connected in motion settings. A heart rate sensor is optional.

## 15. Rankings and multiplayer

Use the same configured service as your friends. Select a time period on Home and check the song version, player and score date. For a battle, choose PK before Start. For a room, use network settings to create or join by number. Share the number privately. Each host needs the corresponding song.

## 16. Frequently asked questions


### Storage and playback

#### Which password goes into WebDAV?

Use the AList user's credentials. Authorize Baidu or Quark inside AList.

#### Why do Baidu thumbnails load but songs fail?

Test the Baidu user agent for direct links or use the native proxy with the default agent.

#### Why can I browse Quark but not play?

Check authorization, original-file access and range support. Disable transcoding.

#### Will WebDAV scan again at every launch without a list folder?

The device keeps its own cache for that library. Clearing data or switching accounts can invalidate it.

#### Does refresh read thousands of packages again?

It checks for changes and can reuse unchanged entries. Network listing still takes time.

#### Why is my list empty after a successful connection test?

Check that the account can see songs directly beneath the selected root and read files inside it.

#### Why do titles appear without covers?

Check songs/covers, access permissions and package artwork. Allow background extraction to finish.

#### Why are some songs missing?

Names ending in BAT are filtered. Camera mode filters unsupported songs. Finish partial transfers before refreshing.

#### Can I play without a camera_pose folder?

The game can use embedded pose data or compatible original motion classifiers. Check the selected dancer's data.

#### Why does the audio start early in one song?

Compare the same package locally. Report its version and timing rather than adjusting the whole library.

### Screens and controls

#### Does local mode need an IP?

No. Enter an address only when connecting to another host.

#### Why are both screens identical?

Enable independent mode after connecting. Some system routes only mirror.

#### Will 1080p eliminate black bars?

No. Aspect ratio, available display modes and TV scaling all matter.

#### What does calibration measure?

It uses the microphone for sound and the camera for the external display signal.

#### Why did calibration fail despite audible beeps?

Check both permissions, speaker volume, background noise and camera alignment. Try again without moving.

#### Why does casting with tracking stutter?

Test a local song, then add casting and tracking separately to isolate network, decoding or processing load.

#### Where did the blue pointer go?

Lower your left hand and lift your right. Move off a target to cancel selection.

#### Why does the red menu only show Back?

Scroll and group buttons depend on the current page. Center the red pointer and hold an available direction for two seconds.

#### Can two people share camera play?

No. Keep one player in view or switch to controllers for multiplayer.

#### Why can crossing my arms cause a miss?

Overlapping joints and side views can obscure wrists. Improve lighting and leave space around your body.

#### Can I substitute a shallow squat for kneeling?

Use a comfortable range of movement. Scores can differ because the poses differ.

#### Does reaching out of frame guarantee a miss?

No. Visible joints can still provide evidence, but losing too much of the body affects tracking.

#### Why do I miss the same move every time?

Check the selected dancer and timing. Report the exact timestamp, move and input device.

#### Must I swing harder for claps?

No. Follow the rhythm with clear changes in direction. The phone measures motion, not clap volume.

#### Where do I change the avatar above lyrics?

In Tablet mode, open camera motion settings, enable capture above lyrics and choose an avatar style.

#### Why did my player card change with my controller?

Disconnect the previous input, then select your existing profile before confirming your dancer.

### Scores and favorites

#### Why is my local score missing online?

Check server configuration, song version, enabled catalog, profile, period and ranking cutoff. Keep local data while pending scores retry.

#### Do camera scores count online?

Eligible scores can be submitted to the configured service. Check the same song and period.

#### How do I save a song?

Pause during play and choose Add to favorites.

#### What if the home QR code is missing?

Check the relay configuration and enable Quick Connect. Alternatively use Mobile on the local network.

### Installation

#### Which app belongs on my TV?

Use TV for an Android TV or box. Mobile is designed for phones and tablets.

#### Do phones and tablets need different APKs?

No. Mobile includes both modes.

#### Can an older TV run it?

Try Classic on compatible Android 4.4 or later devices. Features differ.

#### What about other TV operating systems?

Use an Android box via HDMI or cast from Mobile.

#### Why won't the APK install?

Check Android version, storage, installer permission and whether an existing build has a different signature.

#### Should I uninstall before updating?

Try installing a compatible signed update over the previous version. Back up data before removing any app.

### Library basics

#### Which folder should I choose?

Select the parent of songs.

#### Can I select songs itself?

Go up one level so the game can also locate skin and list.

#### What is list?

A song index folder. The game can build an index when needed.

#### What is skin?

The directory for external interface themes and translations.

#### Where do new songs go?

Copy complete packages to songs and refresh.

#### Which formats are supported?

TV uses DTV. Mobile reads DTV, IPK and JDTV.

For TV, [convert supported local IPKs to DTV](../Converter/).

#### Will any IPK work?

No. Its package structure, media and motion data must be compatible.

#### Can I score an ordinary MP4?

A video alone lacks the required motion and timing information.

#### Can I play from USB?

Yes, if Android grants access. Keep the drive connected.

#### Can I play from a NAS?

Use SMB or WebDAV and select the library root.

#### Does the SMB computer need to stay on?

The device hosting the share must stay reachable.

#### Why are no songs detected?

Check the root, permissions, file extensions and any active filters.

#### How can I diagnose network stutter?

Compare a local copy and check server throughput, Wi-Fi and available cache space.

### Input devices

#### Can I play without a dedicated controller?

Use a phone, or the camera on a supported song.

#### Which app do I need on the phone?

Use Mobile in Phone mode, or Controller Compat for an older phone.

#### Must both devices use the same Wi-Fi?

They need a reachable local network. A wired TV can work with a Wi-Fi phone.

#### Where should I pair a Bluetooth controller?

Pair it with the bridging phone or the compatible tablet running the game.

#### Which Android version supports Bluetooth bridging?

Android 12 or newer on the bridge.

#### Can I use a regular gamepad?

Menu input may work without the motion data required for scoring.

#### Can I use a Switch or Wii controller?

Compatibility varies. Check that the app actually receives motion samples from your model.

#### Why do buttons work without scores?

Check motion support and the active motion input. Button events alone cannot score a move.

#### Should I hold the phone as well as the controller?

No. Leave the bridge phone connected and hold only the controller.

#### Why can't my phone connect?

Verify the current host IP, network access and guest Wi-Fi isolation.

#### Can I play with an iPhone?

Try the QR controller in a browser that supports motion permissions.

#### Does Quick Connect require a phone app?

No. Scan the host code and grant browser motion access.

### Online play and exercise

#### Can I play offline?

Yes, with local songs and local input. Online services require connectivity.

#### Why won't rankings open?

Check the server URL, service availability and internet connection.

#### Can friends play remotely?

Use a configured room service and have the song available on both hosts.

#### Does a miss remove points?

A miss does not subtract earned points.

#### How many people can play together?

Up to six handheld players, or one camera player.

#### Is a camera required?

No. Phone and motion controller play do not require it.

#### Why is my score low despite matching the dancer?

Check rhythm, selected dancer, device grip or visibility, and casting calibration.

#### Can I practice without scoring?

Use watch mode.

#### Can the game pick songs for me?

Choose automatic play.

#### Are calories exact?

No. Treat activity figures as estimates.

#### Does every wearable work?

The wearable must broadcast heart rate in a compatible mode.

#### Can I exercise without a heart rate device?

Yes. Heart rate monitoring is optional.

### Troubleshooting

#### Why is there audio but no picture?

Check video compatibility and try a different decoding option in playback settings.

#### Why is there video but no audio?

Check output routing and volume. Try another song and review audio decoding settings.

#### What should I do after a crash?

Collect crash logs and reproduction steps before clearing anything.

## 17. Report a problem

Check Settings → Crash logs. Include the device, Android version, app version, storage type, controller or camera mode, song, dancer, timestamp and steps to reproduce. Mention whether local playback behaves differently. Remove passwords, personal details, server addresses and connection codes before posting to [Issues](https://github.com/isddcn/DanceTV/issues).
