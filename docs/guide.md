# Living with Aura

[Back to Aura](../README.md#top) · [Setup](../README.md#install) · [TV tour](remote/README.md) · [Privacy](#privacy) · [Build](#build) · [Credits](#credits)

<a name="remote"></a>

## Remote guide

| Press | On Home | Inside an app, after setup |
| --- | --- | --- |
| <kbd>OK</kbd> | Open the highlighted item | Depends on the app |
| Hold <kbd>OK</kbd> | Move, hide, change the image, group or uninstall an app | Depends on the app |
| <kbd>Home</kbd> twice | Recent apps | Recent apps over the player |
| <kbd>Menu</kbd> | Control Center | Depends on the app |
| Hold <kbd>Home</kbd> | Check your Home button settings | Control Center over the app |
| <kbd>Apps</kbd> | All apps by category | All apps by category |
| <kbd>Input</kbd> | HDMI and TV inputs | Inputs over the app |
| <kbd>Recall</kbd> | Last app | Depends on the TV |
| Hold <kbd>Volume</kbd> | Adjust volume | Keep stepping until you let go |
| <kbd>Profile</kbd> | Who’s watching | Who’s watching, on supported TVs |
| A mapped key | Assigned app or action | Assigned app or action |
| <kbd>Back</kbd> | Dismiss the open panel | Depends on the app |

<p align="center"><img src="readme/settings.webp" width="88%" alt="Aura settings on the TV"></p>

### Make it yours

- **Profiles** keep separate app orders, folders, photos and widgets. A kids’ profile can require a PIN to leave.
- **Smart Stack** keeps track of shows, episodes and tonight’s pick. **Quick Hub** shows the sleep timer, Bluetooth audio, Night Glass and Game mode.
- **Watch** is a beta feature in **Settings → Home screen → Watch**. Browse by genre, start a trailer or save a title to **My list**. A TMDB watchlist is optional.
- **From your phone** lets you scan a code to send photos, GIFs or apps to the TV, or type with your phone. **Play on TV** accepts video over DLNA.
- **Control Center** includes Wi-Fi, a speed test, Bluetooth, sound, inputs and standby. Quick actions can wake a PC or run a smart-home shortcut.
- **Bedtime** can switch profiles or put the TV to sleep. **Night Glass** warms and dims the display. [See bedtime settings](readme/bedtime.webp).
- **Light mode** reduces work on slower TVs. For viewing from farther away, try larger text, high-contrast borders or reduced motion.
- **Block ads** uses Android’s Private DNS to filter known ad and tracker domains. This is separate from Aura’s own ad-free home screen.

Android 5.1 is the minimum. App cards and Continue watching require Android 8 or later, Private DNS requires Android 9, and pictures in recent apps require Android 11.

<a name="help"></a>

## Troubleshooting

<details>
<summary><b>Home or Profile still opens the TV’s own screen</b></summary>

Check **Settings → Home button**. On TVs that reserve Home for their launcher, use **Settings → Set up on this TV**. Follow the prompts for your model. Some TVs need a restart before the Profile key changes.

Keep the manufacturer’s launcher enabled. On some Google TV and Xiaomi models, disabling it has caused a black screen or restart loop. If an earlier installation switched it off, see **Set up on this TV**.

Enabling an accessibility service can also make some apps leave their player controls on screen a little longer.

</details>

<details>
<summary><b>Volume only moves one step inside apps</b></summary>

Open **Settings → Set up on this TV** and review the remote permissions. On compatible TVs, enabling them allows Aura to follow a held volume key.

</details>

<details>
<summary><b>Netflix or Prime Video has no app cards</b></summary>

App cards depend on what each service shares with the launcher. Netflix and Prime Video may keep their rows for Google’s launcher. Try a source that shares its rows, such as YouTube.

</details>

<details>
<summary><b>An HDMI tile gives me a black screen with sound</b></summary>

Some TVs draw the input over the whole screen. Hold <kbd>OK</kbd> on its tile and choose **Hide from home**. To restore it, open **Settings → Hidden apps**.

</details>

<details>
<summary><b>Where do I get the APK or return to the stock launcher?</b></summary>

Use the [official release](https://github.com/cookedzera/aura-tv/releases/latest). Install the APK over an existing copy to keep its settings. To hand Home back and uninstall, choose **Settings → Remove Aura**.

</details>

<a name="privacy"></a>

## Privacy and connections

Aura requires no account and has no analytics. Which requests leave the TV depends on the features you enable.

| Feature | Services and local data |
| --- | --- |
| Weather and location | GeoJS, ipwho.is and ipinfo.io help estimate the city. Open-Meteo handles city search and weather. |
| Wallpaper and screensaver | Windows Spotlight, Bing and the Bing Wallpaper Archive, plus optional sources such as Wikimedia Commons, Wallhaven, Unsplash, Cleveland Museum of Art, NASA and Google Earth View. Apple aerials stream to the TV. |
| News in 8.0.1 | Local publishers supply headlines, links and pictures. The TV caches the last stories. The story’s code lets a phone open the publisher’s page. |
| Watch, recommendations and episodes | TMDB, JustWatch through TMDB, TVmaze and artwork providers such as fanart.tv. Signing in to a TMDB watchlist is optional. Watch artwork and shelves are cached for up to a week and removed when Watch is switched off. |
| Profiles and recent apps | **My list** and recent-app pictures stay in private storage on the TV. Recent pictures expire within two days. |
| Local connections | **Play on TV** makes the TV discoverable on the local network. Aura Companion’s TV service is off by default and accepts paired phones when enabled. |
| Remote keys | For Profile and held Volume keys, Aura can read the TV’s log or use the TV’s own debugging connection to read presses locally. |
| Network tools and updates | Private DNS tests use Control D, AdGuard or Mullvad. The speed test uses Cloudflare. Updates come from GitHub. |

To supply your own key, open **Settings → Tonight’s pick → TMDB key**.

<a name="build"></a>

## Build and test

Aura is plain Java on the Android framework. On Windows, install the Android SDK with a platform and Build Tools, plus JDK 11 or newer. From the repository root, run one of the commands below.

```powershell
.\tools\build.ps1                 # Build Aura
.\tools\build.ps1 -TestPackage    # Installable beside the regular app for first-run tests
```

The [build script](../tools/build.ps1) uses aapt2, javac, d8, zipalign and apksigner. Android Studio’s JDK works. For language changes, see [Translating Aura](TRANSLATING.md).

<details>
<summary><b>Set up from a Windows PC</b></summary>

With ADB installed and network debugging enabled on your TV, use your TV’s address in place of the example. Review [backup](../tools/backup.ps1) and [setup](../tools/setup-aura.ps1) before running them.

```powershell
$env:AURA_TV = "192.168.1.50:5555"
.\tools\backup.ps1
.\tools\setup-aura.ps1
```

The [restore script](../tools/restore.ps1) accepts `-RemoveAura` to restore the snapshot and remove Aura. The optional [tuning script](../tools/tune.ps1) accepts `-Undo`. The [debloat list](../tools/debloat.ps1) was written for an Acer DIX41RKF. Review each entry for your model.

</details>

<details>
<summary><b>How the glass works</b></summary>

<img src="glass.svg" width="100%" alt="Four glass layers combine into a single draw">

Aura makes a small blurred copy when a photograph arrives. Each pane samples that copy. The launcher can stop drawing when the screen is still or covered by an opaque panel.

<img src="speed.svg" width="100%" alt="Earlier on-device comparison of missed frames and rendering time">

</details>

<a name="credits"></a>

## Credits

- Photographs belong to their photographers. Windows Spotlight and Bing provide many of the scenes, including older photographs via the [Bing Wallpaper Archive](https://github.com/npanuhin/Bing-Wallpaper-Archive). Aerial footage comes from Apple. The README’s sunrise artwork is a companion to the in-app lake scene.
- The app credits quotes to their authors and works. News stories and their images belong to their publishers.
- Watch and Tonight’s pick use [TMDB](https://www.themoviedb.org), with viewing availability from JustWatch through TMDB, and [TVmaze](https://www.tvmaze.com) (CC BY-SA). This product uses the TMDB API but is not endorsed or certified by TMDB.
- Weather comes from [Open-Meteo](https://open-meteo.com) (CC BY 4.0). [Inter](https://rsms.me/inter/) by Rasmus Andersson is licensed under the SIL Open Font License.
- Thank you to [@ahmed-h-ayyad](https://github.com/ahmed-h-ayyad) for Input, MediaTek volume and TV input fixes, and [@sametlprsln](https://github.com/sametlprsln) for Turkish.

Code © 2026 iravi · [MIT](../LICENSE). Images, footage and typography retain their own licenses.

[Back to Aura](../README.md#top)
