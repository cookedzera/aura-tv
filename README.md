<a name="top"></a>
<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/readme/wordmark-dark.svg">
    <img src="docs/readme/wordmark-light.svg" alt="Aura" width="52%">
  </picture>
</p>

<p align="center">
  <b>A calmer home screen for Android TV.</b><br>
  <sub>Your apps on frosted glass over living photographs. Free, open source, no ads, no account.</sub>
</p>

<p align="center">
  <a href="https://github.com/cookedzera/aura-tv/releases/latest"><img src="docs/readme/hero.webp" alt="Aura's tvOS-style home on a real TV: a glass dock of apps under a lightning storm over a canyon" width="100%"></a>
</p>

<p align="center">
  <a href="https://github.com/cookedzera/aura-tv/releases/latest"><img src="docs/readme/btn-download.svg" alt="Download 8.0" height="52"></a>
  <a href="#install"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/readme/btn-install-dark.svg"><img src="docs/readme/btn-install-light.svg" alt="Install" height="52"></picture></a>
  <a href="#new"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/readme/btn-new-dark.svg"><img src="docs/readme/btn-new-light.svg" alt="What's new" height="52"></picture></a>
  <a href="#remote"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/readme/btn-remote-dark.svg"><img src="docs/readme/btn-remote-light.svg" alt="Remote" height="52"></picture></a>
  <a href="#help"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/readme/btn-help-dark.svg"><img src="docs/readme/btn-help-light.svg" alt="Help" height="52"></picture></a>
</p>

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/readme/widgets-dark.svg">
    <img src="docs/readme/widgets-light.svg" alt="Aura: free on GitHub, photographs that follow the sun, a small download, Android TV 5.1 and newer" width="100%">
  </picture>
</p>

<p align="center">
  <a href="https://github.com/cookedzera/aura-tv/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/cookedzera/aura-tv?style=for-the-badge&label=release&labelColor=1c1530&color=ffb27a"></a>
  <a href="https://github.com/cookedzera/aura-tv/releases"><img alt="Downloads" src="https://img.shields.io/github/downloads/cookedzera/aura-tv/total?style=for-the-badge&label=downloads&labelColor=1c1530&color=b9a2f0"></a>
  <a href="LICENSE"><img alt="MIT licence" src="https://img.shields.io/badge/licence-MIT-8b93a6?style=for-the-badge&labelColor=1c1530"></a>
</p>

<br>

<a name="install"></a>
<picture><source media="(prefers-color-scheme: dark)" srcset="docs/readme/h-install-dark.svg"><img src="docs/readme/h-install-light.svg" alt="Install" width="100%"></picture>

1. **Get Downloader** from the Play Store on your TV (by AFTVnews, free).
2. **Type `4172997`** and press *Go*. It always fetches the newest Aura. If the code doesn't load, type the address instead:
   ```
   github.com/cookedzera/aura-tv/releases/latest/download/Aura.apk
   ```
3. **Allow and install.** Android asks once to let Downloader install apps: switch it on, press <kbd>Back</kbd>, then *Install*. If Play Protect warns, choose *Install anyway*.
4. **Open Aura.** A short welcome lets you pick a look and your extras, then makes Aura your home.

<p align="center"><img src="docs/welcome.jpg" alt="Welcome home, Choose a look, Make it yours, and You're all set" width="92%"></p>

> [!NOTE]
> On **Google TV** and **Fire TV** the TV keeps the Home button for its own launcher, so the welcome adds one step: **On this TV** walks you through switching on USB debugging, then Aura sets everything up by itself.

<details>
<summary>Why the TV's own home screen stays on</summary>
<br>

Home opens Aura from then on, with the TV's own home screen left on: on Google TV and Xiaomi TVs, switching it off has left TVs black or stuck restarting, so Aura doesn't offer it there. Switched off by an earlier Aura? *Settings → Set up on this TV* brings it back.
</details>

> [!TIP]
> Updating from 7.x? Install over it, or use *Settings → Updates*. Your profiles, tiles and photos stay where they are.

To leave, use *Settings → Remove Aura*: it hands everything back to the TV first, then Android uninstalls it.

<sub>Android TV 5.1 or newer. A few extras need newer Android (Top Shelf and Continue watching 8.0, Block ads 9.0, pictures in recent apps 11); on older TVs they simply don't appear.</sub>

<br>

<a name="new"></a>
<picture><source media="(prefers-color-scheme: dark)" srcset="docs/readme/h-new-dark.svg"><img src="docs/readme/h-new-light.svg" alt="What's new in 8.0" width="100%"></picture>

<p align="center"><img src="docs/readme/whats-new.webp" alt="Aura 8.0's What's new: the screensaver, Movies and Anime, Quick Hub, Pure Black and Smoother" width="92%"></p>

- **A new screensaver:** it opens on the photograph you were looking at, with a small clock top right. Switch scenes, skip, see where a photo was taken, and control your music, all from the remote.
- **Movies and Anime:** 4K stills from the films, series and anime everyone's watching, with no words on the picture and the title's own logo top left, the way tvOS shows it. "Now in cinemas" only when it's true where you live, and only family titles on a kids' profile.
- **4K Photos:** razor-sharp photographs on a 4K TV, and slow-motion aerials that change on a fade to black.
- **A small Now Playing:** your song on a glass card in the corner, in the cover's own colours, with home still in view. On home, the music card is small too.
- **Quick Hub:** a widget beside the Smart Stack that shows what the room is doing: Night Glass, Game mode, the sleep timer, Bluetooth audio, and the song you paused.
- **Pure Black:** true black for OLED TVs, with no grey haze.
- **Smoother:** Fewer freezes and crashes.

<table>
  <tr>
    <td width="33%" valign="top"><img src="docs/readme/control-center.webp" alt="Control Center over an app"><br><b>Control Center, over any app</b><br><sub>Hold <kbd>Home</kbd> while you watch: Wi-Fi, Bluetooth, sleep timer, inputs, picture and sound, without stopping what's playing.</sub></td>
    <td width="33%" valign="top"><img src="docs/readme/bedtime.webp" alt="Bedtime and Kids schedule settings"><br><b>Bedtime and Kids schedules</b><br><sub>At bedtime the TV hands itself to a kids' profile or gently goes to sleep, and comes back in the morning.</sub></td>
    <td width="33%" valign="top"><img src="docs/readme/photo-sources.webp" alt="Photo sources: Cleveland Museum of Art, NASA, Google Earth View"><br><b>Three new photo sources</b><br><sub>The Cleveland Museum of Art, NASA and Google Earth View, plus slow-motion aerials for the screensaver.</sub></td>
  </tr>
</table>

- **Night Glass** dims and warms the screen for late-night viewing, over every app.
- **Quick actions:** wake your PC, smart-home shortcuts, pinned inputs and Game mode.
- **Select several apps at once** to put them in a folder, pin them to the dock or hide them.
- **A living-room viewing preset:** large text, high-contrast borders and reduced motion together.
- **Aura actions on remote buttons**, and **touch, mouse and gamepad** work too.
- **Glass app marks** and **Light or Dark** home glass, polished to the tvOS look.
- **Weather finds the right city**: three location lookups vote, so one wrong guess can't move you.
- **Türkçe:** Aura now speaks Turkish.
- **Aura Companion** <sup>COMING SOON</sup>: the TV side is in Aura (off until you switch it on); the phone app comes in a later update.

<details>
<summary><b>Fixes in 8.0</b></summary>
<br>

- Freezes on low memory and in Continue watching ([#10](https://github.com/cookedzera/aura-tv/issues/10), [#15](https://github.com/cookedzera/aura-tv/issues/15), [#20](https://github.com/cookedzera/aura-tv/issues/20)).
- Home restarting after the screensaver ([#19](https://github.com/cookedzera/aura-tv/issues/19)).
- Holding Volume with a volume regulator ([#18](https://github.com/cookedzera/aura-tv/issues/18)).
- Bluetooth on Xiaomi ([#17](https://github.com/cookedzera/aura-tv/issues/17)).
- Inputs opened by file managers ([#16](https://github.com/cookedzera/aura-tv/issues/16)).
- Fire OS's profile picker ([#13](https://github.com/cookedzera/aura-tv/issues/13)).
- TCL wireless debugging ([#11](https://github.com/cookedzera/aura-tv/issues/11)).
- The Apps button ([#8](https://github.com/cookedzera/aura-tv/issues/8)).
- MediaTek volume and the Input button ([#6](https://github.com/cookedzera/aura-tv/issues/6), [#7](https://github.com/cookedzera/aura-tv/issues/7)).
- Turkish ([#9](https://github.com/cookedzera/aura-tv/issues/9), [#14](https://github.com/cookedzera/aura-tv/issues/14)).
- Kids profiles can't reach Control Center, All Apps or a blocked app from recent apps without the PIN.
- Wallpaper downloads wait for Wi-Fi and free storage, and check a picture is worth keeping before fetching it in 4K.
- A film or show playing in its app opens that app from Top Shelf, not the music screen.
- Photos from your phone of any size, panoramas included, no longer crash the upload.
- A screensaver started by hand lets the TV go to sleep at its usual time.
- Setup leaves Android's Home role alone, Back on home stays home, forgetting Wi-Fi never drops the network you're on, Night Audio always gives the volume back, and Settings steppers don't rebuild home on a held key.
</details>

<br>

<a name="looks"></a>
<picture><source media="(prefers-color-scheme: dark)" srcset="docs/readme/h-looks-dark.svg"><img src="docs/readme/h-looks-light.svg" alt="Two looks, one home" width="100%"></picture>

<table>
  <tr>
    <td width="50%" valign="top"><img src="docs/readme/home-aura.webp" alt="Aura style: a sidebar, the Sky widget, Continue watching and Today over a pine forest"><br><b>Aura</b><br><sub>A sidebar and widgets: the Sky, what you're partway through, and your day.</sub></td>
    <td width="50%" valign="top"><img src="docs/readme/home-tvos.webp" alt="tvOS style: a glass dock over an island in turquoise water"><br><b>tvOS</b><br><sub>Your apps alone, on a glass dock.</sub></td>
  </tr>
</table>

Your apps sit on glass over a photograph that follows the real sun: night skies after dark, golden light at dusk, and fresh 4K photographs every day, never the same one twice.

- **Widgets:** the Smart Stack (what you're partway through, new episodes, tonight's pick) and Quick Hub (what the room is doing), plus the Sky (the sun's arc, the weather) and Today (time in apps, memory) if you want them.
- **App cards:** rest on an app and what you were watching in it lines up above it. <kbd>↑</kbd> walks in, <kbd>OK</kbd> plays.
- Hold <kbd>OK</kbd> on any app to move it, hide it, put it in a folder, change its picture or uninstall it.

<table>
  <tr>
    <td width="50%"><img src="docs/top-shelf.jpg" alt="App cards above the glass tiles"><br><b>App cards</b><br><sub>What you were watching, above the app you rest on.</sub></td>
    <td width="50%"><img src="docs/switcher.jpg" alt="The recent apps deck"><br><b>Recent apps</b><br><sub>Press <kbd>Home</kbd> twice. <kbd>▲</kbd> lifts an app, <kbd>▲</kbd> again closes it, <i>Close all</i> shows the memory you got back.</sub></td>
  </tr>
</table>

<p align="center"><img src="docs/tour.webp" alt="A tour of Aura on a real TV" width="92%"></p>

<br>

<a name="evening"></a>
<picture><source media="(prefers-color-scheme: dark)" srcset="docs/readme/h-evening-dark.svg"><img src="docs/readme/h-evening-light.svg" alt="Music, Watch and the screensaver" width="100%"></picture>

<table>
  <tr>
    <td width="50%"><img src="docs/now-playing.jpg" alt="A song from Spotify on Aura's home screen"><br><b>Now Playing</b><br><sub>A calm card with the cover takes the widgets' place; <kbd>OK</kbd> opens it full screen in the album's colours.</sub></td>
    <td width="50%"><img src="docs/music-saver.jpg" alt="The screensaver with a quote, and the song playing beneath it"><br><b>When the TV rests</b><br><sub>Quotes and photographs, with the song in a small player beneath the words.</sub></td>
  </tr>
</table>

Music never fights for space. While a song plays in Spotify, YouTube Music or any music app, the widgets and app cards step aside. Leave the remote for ten seconds and the music becomes the screen.

**Watch** <sup>BETA</sup> finds something for tonight: a genre at a time, the trailer, and *Open* in the app that has it. Save titles to **My list**, kept per profile. Switch it on in *Settings → Home screen → Watch*.

<p align="center"><img src="docs/readme/aerial.webp" alt="One of Apple's aerials as Aura's screensaver: snowy peaks over a turquoise lake in Patagonia" width="92%"><br><sub>Apple's aerials, streamed in slow motion (shown here at 4× speed).</sub></p>

<p align="center"><img src="docs/readme/screensaver-photos.webp" alt="Four screensaver photographs with their place and photographer: horses at Búlandshöfði, star trails over Chamonix, Valencia at sunset, and a bridge over the clouds in Qingdao" width="92%"></p>

The screensaver: drifting photographs with their place and photographer, fine art from the Art Institute of Chicago, slow-motion aerials, live wind, the night sky at this hour, or **famous quotes** lighting line by line. **Auto** moves between them. Set it up in *Settings → Wallpaper*.

<br>

<a name="remote"></a>
<picture><source media="(prefers-color-scheme: dark)" srcset="docs/readme/h-remote-dark.svg"><img src="docs/readme/h-remote-light.svg" alt="The remote" width="100%"></picture>

| Press | On the home screen | Inside an app (once set up) |
|---|---|---|
| <kbd>OK</kbd> · hold <kbd>OK</kbd> | Open · move, hide, folder, picture, uninstall | |
| <kbd>Home</kbd> twice | Recent apps | Recent apps, over the app |
| <kbd>Menu</kbd> · hold <kbd>Home</kbd> | Control Center (<kbd>Menu</kbd>) | Control Center over the app, without pausing playback |
| <kbd>Apps</kbd> | All apps, by category | All apps, by category |
| <kbd>Input</kbd> | HDMI & TV inputs | HDMI & TV inputs over the app |
| <kbd>Recall</kbd> | Jump back to your last app | |
| hold <kbd>Volume</kbd> | | Keeps stepping until you let go |
| <kbd>Profile</kbd> | Who's watching | Who's watching |
| A spare button | The app or Aura action you gave it | The app or Aura action you gave it |
| <kbd>Back</kbd> | Close whatever is open | |

**Control Center** has Wi-Fi with a speed test, Bluetooth, a sleep timer that fades the sound out (or waits for the end of what you're watching), your HDMI inputs by name, picture, sound, memory and standby.

<p align="center"><img src="docs/readme/settings.webp" alt="Aura Settings: Home screen, Wallpaper, Profile, Weather and more, on glass cards" width="80%"><br><sub><b>Settings</b>, clear and on cards. Everything there can be undone the same way.</sub></p>

| | |
|---|---|
| **Block ads** | Stops ad and tracker servers in every app at once, through Android's own Private DNS. |
| **From your phone** | Scan a code to send photos, GIFs or apps to the TV, or type on your phone's keyboard. |
| **Play on TV** | Send a video from your phone or computer to the TV (DLNA). |
| **Profiles** | Everyone keeps their own apps, folders, tiles and widgets. A kids' profile asks for a PIN for grown-up things. |
| **Tonight's pick** | A film or show worth your evening, by genre and rating, or straight from your TMDB watchlist. |
| **Light mode** | On slower TVs Aura stops moving for nothing. Auto, or your choice. |
| **Always comes back** | If Aura ever keeps crashing, it restarts with its extras off, and hands Home back if it must. |
| **Aura Companion** <sup>SOON</sup> | A phone app for Aura: remote, typing, casting and more. Its TV side is already in *Settings → Aura Companion*, off until you switch it on. |

<br>

<a name="help"></a>
<picture><source media="(prefers-color-scheme: dark)" srcset="docs/readme/h-help-dark.svg"><img src="docs/readme/h-help-light.svg" alt="Help" width="100%"></picture>

<details>
<summary><b>Home still opens the old launcher</b></summary>
<br>

Open Aura → *Settings → Home button*. On Google TV and Fire TV, which keep Home for their own launcher, *Settings → Set up on this TV → Switch everything on* lets Aura answer Home from every app and after a restart. If Android shows the switch greyed out as a *restricted setting* (Android 13+), the same step lifts it.

Any accessibility service, Aura's included, makes a few apps keep their player controls on screen a little longer.
</details>

<details>
<summary><b>The Profile button opens Google's screen</b></summary>
<br>

Some TVs' own software takes the Profile button before any app sees it. Run *Settings → Set up on this TV → Switch everything on* once, then restart the TV: Aura's *Who's watching* takes over.
</details>

<details>
<summary><b>Holding Volume moves only one step in apps</b></summary>
<br>

Run *Settings → Set up on this TV → Switch everything on* once. Aura then hears the remote's own presses and steps the volume for as long as you hold the button.
</details>

<details>
<summary><b>No shows above Netflix or Prime Video</b></summary>
<br>

App cards show what each app shares with Android TV. Netflix and Prime Video share their rows only with Google's own launcher, so elsewhere they stay empty. JioHotstar, YouTube and many others share theirs.
</details>

<details>
<summary><b>A black screen with sound from an HDMI tile</b></summary>
<br>

Live pictures of inputs are off by default because some TVs draw them over the whole screen. Hold <kbd>OK</kbd> on the tile → *Hide from home*; *Settings → Hidden apps* brings it back.
</details>

<details>
<summary><b>What does Aura do with my data?</b></summary>
<br>

Nothing leaves the TV except what each feature fetches: your approximate city (GeoJS, ipwho.is and ipinfo.io, which vote) or a city search and the weather (Open-Meteo), photographs (Windows Spotlight, Bing, the Bing Wallpaper Archive, plus Wikimedia Commons, Wallhaven, Unsplash, the Cleveland Museum of Art, NASA or Google Earth View if you switch them on), aerial screensaver videos (streamed from Apple, nothing saved on the TV), fresh episodes, tonight's pick and Watch (TMDB, using Aura's built-in key or your own, and TVmaze; signing in to a TMDB watchlist is optional), ad-blocking checks (port 853 DNS-over-TLS checks against Control D, AdGuard or Mullvad when you test or set Private DNS), the speed test (Cloudflare) and updates (GitHub).

Watch posters and shelves stay on disk up to a week (and are deleted if Watch is switched off); your My list and pictures of your apps for recent apps stay in Aura's private storage (recent app pictures for two days at most). *Play on TV* makes the TV visible to phones and computers on your home network while it's on, and so does *Aura Companion* (only phones you pair with its code can use it). To catch the Profile button and a held Volume button, Aura reads the TV's own log and, on TVs that log nothing, the remote's presses over the TV's own debugging link, all on the TV. No analytics, no account.

Watch works out of the box. If you'd rather use your own free TMDB key, add it in *Settings → Tonight's pick → TMDB key*.
</details>

<br>

<a name="tinkerers"></a>
<picture><source media="(prefers-color-scheme: dark)" srcset="docs/readme/h-tinkerers-dark.svg"><img src="docs/readme/h-tinkerers-light.svg" alt="For tinkerers" width="100%"></picture>

<details>
<summary><b>Set up from a PC instead</b></summary>
<br>

Turn on *Developer options* and *network debugging* on the TV, then on a Windows PC with `adb`:

```powershell
$env:AURA_TV = "192.168.1.50:5555"
.\tools\backup.ps1        # a snapshot first: everything can be put back from it
.\tools\setup-aura.ps1    # makes Aura home and grants what the extras need
```

`.\tools\restore.ps1 -RemoveAura` puts the TV back exactly as the snapshot recorded it. `tune.ps1` limits background apps (`-Undo` reverts); `debloat.ps1` is a reviewed disable list for the Acer DIX41RKF: read it before using it elsewhere.
</details>

<details>
<summary><b>Build it</b></summary>
<br>

No Gradle: `.\tools\build.ps1` drives aapt2, javac, d8, zipalign and apksigner from the Android SDK (Android Studio's JDK is fine). `-TestPackage` builds a copy under another package name, to test a first install beside the real one.

Plain Java on the Android framework, no AndroidX. Tuned on an Acer DIX41RKF: Realtek RTD2841, Android 11, 1.5&nbsp;GB of RAM.
</details>

<details>
<summary><b>How the glass stays smooth</b></summary>
<br>

<p align="center"><img src="docs/glass.svg" alt="Four layers of glass slide together into one draw" width="100%"></p>

The photograph is blurred once, when it arrives, into a tiny copy that every pane samples: one draw per pane. Panels slide rather than scale text, nothing under an opaque overlay keeps drawing, and still screens draw nothing at all.

<p align="center"><img src="docs/speed.svg" alt="Before and after: missed frames and milliseconds per frame" width="100%"></p>
</details>

<details>
<summary><b>Credits</b></summary>
<br>

Photographs from Windows Spotlight and Bing, the older ones through the
[Bing Wallpaper Archive](https://github.com/npanuhin/Bing-Wallpaper-Archive); they belong to their
photographers, each credited on screen. Quotes: 183 lines from literature, philosophy,
poetry and science, chosen by hand and kept in the app, each signed with its author and work.
Watch and Tonight's pick: [TMDB](https://www.themoviedb.org), with where to watch from JustWatch through TMDB, and
[TVmaze](https://www.tvmaze.com) (CC BY-SA). This product uses the TMDB API but is not endorsed or certified by TMDB.
Weather by [Open-Meteo](https://open-meteo.com) (CC BY 4.0). Type: [Inter](https://rsms.me/inter/) by Rasmus Andersson, SIL Open Font License.

Thank you to [@ahmed-h-ayyad](https://github.com/ahmed-h-ayyad) for the Input button, MediaTek volume and TV inputs fixes, and [@sametlprsln](https://github.com/sametlprsln) for Turkish.
</details>

<br>

<p align="center">
  <a href="#top"><sub>Back to top ↑</sub></a><br><br>
  <sub>The code is <a href="LICENSE">MIT</a> © 2026 iravi. The photographs and the typeface keep their own licences.</sub>
</p>
