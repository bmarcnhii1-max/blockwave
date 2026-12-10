Change Log
==========

BlockWave 1.1.1
----------------------------
- Fixed: Video playback stuck before the content on some sites after blocking the pre-roll.
  Blocked direct media files (.mp4/.webm/.mov) are now answered with a tiny valid MP4 so the
  ad <video> element fires 'ended' and the player advances to the real content instead of
  buffering forever on a 404.
- Fixed: EasyList exception rules now veto hosts-file blocks too (CompositeAdBlocker).
  The bundled supplements let player ad-decision beacons through so players that wait on
  adroll decisions can complete; the creatives themselves remain blocked.
- Fixed: Minified release builds crashed on launch ("Unsupported type class ...").
  Mezzanine reader interfaces are now kept from R8 renaming (they dispatch on canonical name).

BlockWave 1.1.0
----------------------------
- New: Adblock engine rewritten in Rust (rust/adblock-matcher, JNI): EasyList parsing,
  matching and cosmetic filtering now run natively with a required-literal prefilter
  (~4x faster matching than the Kotlin matcher). The Kotlin implementations were removed.
  Toggle in Settings -> Ad blocking -> "Native (Rust) adblock core".
- New: Custom filter lists by https URL (Settings -> Ad blocking -> Custom filter lists),
  with per-list rule counts and update times.
- New: HTTPS-only upgrade mode (Settings -> Privacy).
- New: Blocked hosts list on the current page (Page Tools).
- New: Element picker — Page Tools -> Hide element saves a per-site cosmetic rule.
- New: Find-in-page in the Gecko screen.
- Fixed: Master "Block ads" switch now applies immediately (previously required restart).
- Fixed: "Update filter lists now" actually revalidates instead of serving the 365-day HTTP cache.
- Fixed: Filter downloads validate payload shape; HTML error pages can no longer replace a good cached list.
- Fixed: Cosmetic ~domain exclusions now suppress only their own selector.
- Fixed: Blocked counter resets per page; allowlist is per registrable domain and session-only in incognito.
- Fixed: Gecko system Back navigates tab history instead of exiting; popup tabs are ad-checked and capped;
  address bar uses the configured search engine; engine failures show a message instead of silently closing.
- Fixed: Incognito no longer persists allowlist entries or exposes Open in Gecko.
- Fixed: LeakCanary launcher icon hidden in debug builds; allowBackup disabled; javascript: intent scheme removed.
- Fixed: Release dependency lockfile regenerated (release builds were broken); 16 KB page-size aligned native library.

Upcoming
----------------------------
- New: Modernized UI components
- New: Bottom tabs UI option
- New: Kagi search engine and suggestions support
- New: Force websites to render in dark mode
- New: Toggle to enable/disable opening links in other apps (on by default)
- New: Proper OSS attribution screen
- New: Different app icons for Lite and Plus
- New: Setting for changing app icon
- New: Dynamically limit active tabs for improved memory management
- Fixed: A large number of accumulated bugs
- Removed: Ask search engine option (RIP)

Version 5.1.0 *(2019-10-01)*
----------------------------
- Made copy link action available in incognito mode.
- Fixed bug with bookmark and tab drawer transparency.
- Added feature to freeze old tabs until they are accessed if the app restarts.
- Added button to search suggestions layout that inserts the suggestion rather than searching for it.
- Added support for full sandboxed incognito mode on Android Pie (API 28) and up.

Version 5.0.2 *(2019-09-07)*
----------------------------
- Target Android 10 API 29
- Update desktop and mobile user agents
- Fixed segfault that occurred when some URLs were clicked
- Added dialog to show SSL certificate info when SSL icon is tapped

Version 5.0.1 *(2019-09-01)*
----------------------------
- 64 bit I2P support

Version 5.0.0 *(2019-08-31)*
----------------------------
- Minimum SDK Version 19
- Target Android 28
- Converted project to Kotlin
- New icon
- Fixed bugs
    - Deleting an item from history now reloads the page
    - Downloads are now ordered by the time they were downloaded
    - Typing spaces in search suggestions no longer causes problems
    - Playing a video in full screen will now default to landscape orientation
    - Adding a shortcut now works on Android O
    - Search Suggestions no longer allowed in incognito for security
    - Pasting text into the search bar no longer keeps text styling
- Ad blocking
    - Added support for allowing/disallowing ads on per site basis
    - Ad block support on Lite version
    - Rewrote ad blocker to support new sources (only available on Plus version)
        - Default Hosts file
        - Hosts from URL
        - Hosts from local file
    - Improved ad blocker loading performance
- UI Improvements
    - Improved button backgrounds and enable/disable buttons when actions are disabled
    - Improved start up performance
    - Adding a bookmark now shows a dialog prompt to allow folder selection
    - Support re-opening tabs via long press on new tab in incognito
    - History is now opened in a new tab
    - Adding a bookmark now shows a toast
    - Added ongoing incognito notification to notify you there is an incognito window open
- Updated translations
- Browser now handles web search intents
- Ignoring an SSL warning now ignores it for the duration of the session
- Option to send 'save-data' header with requests
- Support for Naver search engine
- Support for WebRTC (Added permissions, camera + mic, which are asked for at runtime only when WebRTC is enabled) - by default disabled

Version 4.5.1 *(2017-06-28)*
----------------------------
- Fixed bug with folders disappearing on bookmark homepage
- Updated history page
- Updated bookmark page
- Updating target to Android O
- Updating default bookmark favicons
- Fixed occasional bug with bookmark long press
- Updated downloads page design
- Enhanced keyboard shortcuts
- Fixed bug in google search suggestions for certain languages

Version 4.5.0 *(2017-06-08)*
----------------------------
- Translation updates
- Memory leak fixes
- Basic keyboard shortcut support
- Improved browser dialogs
- Improved ad block efficiency
- Improved bookmark storage
- Added setting for black status bar
- Added downloads page
- Baidu search suggestions option
- Updated bookmark page UI
- Updated history page UI
- Fixed numerous bugs

Version 4.4.1 *(2016-11-05)*
----------------------------
- Fixed bookmark/tab drawer crash
- Fixed search suggestions crash on start up
- Fixed bug where links wouldn't open in the browser if you had the "restore lost tabs" option disabled

Version 4.4.0 *(2016-10-30)*
----------------------------
- Android 7.0 support
- Improved long-press menu
- Bookmark and tab drawers can be swapped
- Improved downloading of files
- Improved link handling for apps
- DuckDuckGo powered search suggestions
- UI improvements for readability
- Fixed text selection bugs in URL bar
- Fixed find in page bug
- Fixed image sync problems with bookmarks
- Fixed various crashes
- Fixed search suggestion bug


Version 4.3.3 *(2016-04-23)*
----------------------------
- Added option to request "Do Not Track"
- Added option to hide X-Requested-With header
- Added option to hide X-Wap-Profile
- Added language support in google search suggestions
- Added home screen widget
- Added new tab button on tablet UI
- Added tab add/remove animation on both tablet and phone UI
- Added close tabs dialog (long-press back button)
- Number icon instead of hamburger icon for better usability
- Back/forward arrows change color in tablet UI to indicate that you can go back/forward
- Search bar color now matches rest of UI
- Smoothed drawer/open close experience
- Fixed intent handling vulnerability
- Fixed downloading crash (marshmallow)
- Fixed various bugs related to settings, settings not getting remembered, etc.
- Fixed bugs that happened when browser went to the background
- Fixed bugs with search bar size changing/not changing when supposed to
- Updated ad block definition
- Started to improve app architecture

Version 4.2.3 *(2015-09-30)*
----------------------------
- Tablet UI (optional)
- Support for Marshmallow
- Improved Reading Mode
- Added animations between screens
- Fixed some memory leaks
- Added bookmark folder support!
- Improved full-screen mode
- Settings revamp (thanks community)
- Updated icons + UI cleanup
- Added actions to the bookmarks drawer
