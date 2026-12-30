# Changelog

From 0.2.0 on, one release covers both apps, tagged `v<version>`. 0.1.0 is tagged `v0.1.0`. 0.3.0 and 0.3.1 shipped Android only.

## 0.4.4 (Android)

**Downloaded chapters no longer crash the app.** Reading or opening a chapter saved as a CBZ file could close Tsuzuki without a message, more often with large pages. Chapters from your own files were affected too. If it still closes on you, please send a log.

Windows stays on 0.4.3.

## 0.4.3 (Android and Windows)

Bug fixes. Make a backup before you update: this version upgrades the library database on Android, and older versions can't open it afterwards.

**Android**

- **Faster opening with many extensions.** Each extension file is now read once at launch. With 40 extensions, that is 40 reads instead of 1,640. The daily extension check no longer holds up the screen, and the Library no longer waits for extensions to load.
- **Kotatsu backups bring more with them.** Reading progress and history now come over, also for titles outside MangaDex. Titles whose source you don't have yet keep the source's name. You can restore the same backup again.
- **History keeps up with you.** A chapter opened with the next-chapter button is in History straight away, not only when you leave the reader.
- **The reader uses less memory** on very tall pages, which should help on tablets where it crashed. If it still crashes on yours, please send a log.
- **Changing chapters in a long strip** takes you straight to the right page.
- **Changing the page layout mid-chapter** keeps you on your page. Before, it could jump to the end and mark the chapter as read.
- **Sort and Show in a title's chapter filters** show their choices again.
- **WebDAV passwords stay out of backups** and synced files. Older backups may still contain yours, so be careful who you share them with.
- **Syncing two phones over WebDAV or Google Drive** keeps the sources, settings and saved searches they share. A damaged file on the server is reported instead of being overwritten.
- **Restoring an older backup** no longer replaces newer notes and reader settings.
- **The shared crash log** is now called `tsuzuki_crash_logs.txt` and says more about freezes.

**Windows**

- **Skipping to the next chapter** no longer marks the one you left as read.
- **Extension stores that looked empty** now show their extensions.
- **Extensions are checked before they run.** An unsigned one, or one signed by somebody else than before, is refused.
- **Shelves:** deleting your last shelf now reaches the phone, once both apps are on 0.4.3.
- **Syncing with your phone** no longer repeats the whole library after every change. One leftover merged title could cause that, and it made page turns slow to arrive and used battery on the phone.

## 0.4.2 (Android)

- **Adding sources works again.** In 0.4.0 and 0.4.1, every new source ended in "Failed" with a Retry button.

## 0.4.1 (Android)

- **Tsuzuki opens again on Android 10 to 13.** 0.4.0 crashed the moment it started on those versions.
- **Pairing with a PC** no longer crashes before Android 13.

## 0.4.1 (Windows)

Its files are part of the [v0.4.0 release](https://github.com/Errnolink/tsuzuki/releases/tag/v0.4.0).

- **Updates show what they're doing.** The download has a progress bar, then a restart button. Before, 135 MB downloaded without a word.
- **Messages at the top of the window are visible again.** In 0.4.0 "Restart to update" and sync errors were hidden for most people.
- **A click on one of those messages** no longer drags the window.

## 0.4.0 (Android and Windows)

The biggest update so far: a new look and a rebuilt reader on Android, and a Windows app that stands on its own as a manga reader. It installs over the last version and keeps your library.

**Before you update**
- **Make a backup.** This version upgrades the library database, and older versions can't open it afterwards.
- **Android 10 or newer is now needed.** On Android 8 and 9, stay on 0.3.1.

**Install**
- **Android:** `tsuzuki-arm64-v8a.apk` for almost every recent phone, `tsuzuki-universal.apk` for other CPUs.
- **Windows:** `TsuzukiReader-win-Setup.exe` (Windows 10 or 11, 64-bit), or update from inside the app. The installer is not code-signed: in SmartScreen choose **More info**, then **Run anyway**.

**Highlights**
- A new look called Blend, with big covers and colours from your wallpaper
- Pull down to update, and watch new chapters drop in as covers
- A new reader layout, with less waiting and less wasted data
- Links from other apps open in a card, without leaving what you were doing
- A home screen widget that shows up when a title you picked has a new chapter
- Merged titles that are one library entry with every source in it
- MangaBaka tracking
- Windows: read, search, download and track without a phone

### Android

#### New look
- **Blend.** Larger covers, calmer pages, and accent colours taken from your wallpaper. It's the app's one look now.
- **Choosing several items works the same everywhere.** Hold a cover or chapter: what you chose is outlined, and the actions sit at the bottom, near your thumb.
- **The bottom bar folds away** as you scroll, and holding the Library tab brings your categories up to your thumb.
- **Calmer movement.** Pages, sheets, tabs and menus now move at one pace, and covers no longer blink when a title opens or closes.
- **Tablets, foldables and phones on their side** get their own layouts: a side rail, settings in two panes, and covers that use the full width.
- **Better with large text, right-to-left languages and a keyboard or mouse.**

#### Library and updates
- **Pull down to update.** New chapters drop in as covers while the check runs. If something failed, it says why and lets you retry just those titles.
- **Pull again soon after** and you still see what the last update found. Titles that simply have no chapters no longer count as failed.
- **An icon for every category**, synced and included in backups.
- **Smart updates (off by default)** learn when a title usually releases and check around that time.
- **Filter updates by category.**
- **Chapters you've read or bookmarked stay** when MangaDex takes them down, marked as unavailable. Before, they disappeared along with your read marks.

#### Merged titles
- **Merging no longer makes an extra title.** The one you already have stays, and the other source's chapters go straight into it.
- **The same chapter from two sources is one row.** Unfold it to pick another version.
- **Taking a source out deletes nothing.** Its chapters, read marks and downloads are kept.
- **Titles you merged before can be updated.** Tsuzuki asks once after this update. It saves a backup first and keeps your read marks, pages, bookmarks, history and downloads.
- **Not now is fine too.** Your old merged titles keep working, and **Update merged titles** waits under Settings, Advanced.

#### Feed, History and calendar
- **Feed groups each day's chapters by cover.** Tap a cover to read or download its chapters in place.
- **History by day and month**, with a quick way back to today.
- **The release calendar** has a new page of its own, reached from History.
- **Faster "Mark all as read"**, which now covers everything and not only the newest 500.
- **Scanlators you blocked are hidden in the Feed too**, and "Mark all as read" skips them.

#### Reader
- **New layout.** The page steps back when the controls open, and the slider, buttons and chapter list sit together below it.
- **Page overview.** See the whole chapter as thumbnails, or as one long zoomable strip for webtoons.
- **Less waiting, less data.** The page on screen always loads first, and pages you flick past are no longer downloaded for nothing.
- **Pages keep clear of the hinge** on foldables when two are shown side by side.
- **Reading settings fit on one short sheet**, and a reading mode applies to that series unless you say otherwise.
- **A thin progress line** along the edge of the page while you read.

#### Title page and covers
- **Swipe up on a cover** to see every cover the title has, then save one or set it as yours.
- **Pick a cover from your photos**, or from MangaBaka when MangaDex doesn't have the title.
- **The cover follows the volume you're reading.**
- **Categories and tracking change right inside their menus**, without another page.
- **Compare sources before merging** and see which chapters each one has.

#### Browse and search
- **Browse opens with covers to flick through** and says whose list you're looking at. Tap the name to pick another source.
- **Your sources as icons**, in the order you choose.
- **Settings have their own search** in the header.
- **Global search includes your local files.**

#### Links and widget
- **Links from other apps open in a card** over the app you're in. Pull it up to open the full page, or push it down to go back.
- **Links, notifications and widgets open on the first tap.**
- **New chapter widget.** Pick titles, and their covers appear on a shelf on your home screen when there's something new.

#### Tracking
- **MangaBaka** is a new tracker.
- **Tsuzuki signs in under its own name** at AniList, MyAnimeList, Bangumi and Shikimori. You don't need to sign in again.
- **Automatic linking is reliable.** It carries on after a site or your network goes down, and never links a title again after you unlinked it.
- **Finishing a chapter never lowers your progress** on a tracker.

#### Downloads
- **One notification for the whole queue**, with overall progress.
- **Long downloads you start keep going** in the background on Android 14 and newer.
- **The queue survives restarts**, retries ask for fresh page addresses, and cancelling can be undone.
- **Chapters of a merged title** download from the source they belong to.

#### Sync, backup and safety
- **Quieter sync with your PC.** It finds your PC again after an address change, and runs without banners.
- **Syncing through WebDAV or Google Drive keeps the further progress** when you read on both devices.
- **An old automatic backup is only deleted once the new one is complete.**
- **Safer extension stores.** Updates only come from the store that signed the extension, and every install is checked first.
- **Sturdier restores and Neko imports**, which no longer lose errors or stop halfway.
- **The unlock page can't be covered** by other apps on Android 12 and newer.
- **See why the app closed** in the advanced settings, next to the crash log.

#### E-Hentai
- **Built in**, with its own settings, favourites sync and batch add.
- **Page previews on a gallery's page**, and the newest version of a gallery opens first.
- **Far fewer requests.** Opening a gallery takes one request, and the app stops at the first ban or limit page.
- **Galleries as rows** with their kind, language, rating and pages.

### Windows

The Windows app is now a full manga reader. Your phone can sync with it, but it doesn't need one.

#### New
- **New design** with cover shelves on Home, a sidebar with your categories, and a library that shows whole covers.
- **Search every source at once.**
- **Extensions work in the app**, with their own filters and settings, and the sources your library needs can be installed for you.
- **AniList and MyAnimeList**, signed in through your browser. Changes show right away and finished chapters are sent for you.
- **Automatic linking to trackers**, off until you turn it on.
- **Checks for new chapters by itself** while it runs in the tray.
- **Merged titles work as on the phone**: one title, with the chapters of every source in it. It asks once whether to update the ones you merged before.
- **Faster with big libraries.** Pages open with less waiting, even with thousands of titles.
- **Works down to small laptop windows** and with Windows' larger text.

#### Reader
- **New controls, page thumbnails and long-strip previews**, and zoom that's remembered per title.
- **A clear end-of-chapter page** that takes you to the next chapter.
- **Arrow keys, Escape and the mouse back button** work wherever you are in the reader.

#### Sync and backup
- **Reading on both your phone and PC keeps the further page**, both histories and your categories.
- **Restoring an older backup never moves your reading place back.**
- **Your PC proves who it is** before a phone syncs with it.
- **Update the phone and PC in any order.** Reading keeps syncing if only one has this version; changing merged titles waits until both do.

### Fixed
- **Android:** tapping to turn a page could reload the whole chapter or jump back to the top (#6).
- **Android:** a chapter downloaded from a title outside your library could crash the reader, and **Add** in its message did nothing (#4).
- **Android:** the About screen could hang and then crash (#5).
- **Android:** "Remove from library" in History's menu now removes the title.
- **Android:** when a title's source isn't installed, the message now says so in plain words.

### Not included yet
- Signing in to MangaBaka, Bangumi and Shikimori on Windows.

## 0.3.1 (Android)

### Reader

- **Drag the minimap lens.** In Webtoon mode, drop the blue frame on any page of the side minimap and the reader jumps there when you let go; hold it at an edge and the strip keeps scrolling. The strip stays where you left it and recentres when the controls hide.
- **Page controls jump once, on release.** The slider, scrubbers and page strips show where you will land while you drag and move the page only when you let go.
- **Webtoon page jumps land at once** instead of scrolling through every page in between, and the page counter no longer flips back to the page you left (#3).
- **Capture is a long screenshot.** It opens on what you were reading, scrolls through the pages around it, and its edges drag past the screen so one capture can span several pages. All four edges crop freely, including on a full page; images are stitched from the original pages at full resolution.
- **Snappier controls:** the reader bars appear faster and slide away without bouncing.

### Search

- **The search field opens on every tab**, not only the first one you used.
- **Global search** no longer draws a dark pill over the status bar, and closing its field leaves a search button to bring it back.

### Title page and Browse

- **Similar works again** and adds MangaDex's own recommendations, so newer titles get suggestions too; MangaUpdates recommendations load for titles with the new MangaUpdates ids.
- **MangaDex Recommended loads again** in Browse recommendations.

### App updates

- **One tap is enough:** Check for updates asks GitHub fresh, shows the download, and opens the install dialog itself while the app is open; a second tap no longer restarts the download, and the background notice uses its own App updates channel.

## 0.3.0 (Android)

### Reader

- **The Compose reader is now the only reader engine**, bringing a two-tier page preloader and a rebuilt image pipeline: tap-edge turn glow, smaller tap zones, double-tap and pinch zoom toggles, smart long-strip gap scaling, dual-page split and rotate for webtoons, landscape zoom and spine margins, a 16-bit E-Ink mode, automatic per-page backgrounds, and tall-page splitting.
- **A rebuilt reader screen.** A floating top bar shows the chapter title and page count over a progressive blur, and a five-action glass dock opens Chapters, Page Overview, Quick Lighting, Capture and Settings as cards that pour out of their buttons.
- **Filmstrip and storyboard.** Pull the handle above the scrubber for live page thumbnails in paged mode, or a Webtoon storyboard strip with a live viewport frame.
- **Vertical reading gets one symmetric side bar** holding the scrubber, page counter and chapter arrows, which expands into a zoomed seven-page Webtoon minimap.
- **Sliders morph into a frosted glass lens while you drag** them, then spring back on release.
- **Return to p.N.** Jumping three or more pages pins where you were on the rail and floats a glass pill that takes you back.
- **The chapter list is rebuilt:** card rows with a count badge, an accented Reading now card, dimmed read chapters, and auto-scroll to your chapter.
- **Quick Lighting** is a floating card for brightness, dimming, warmth, grayscale and invert.
- **Page Overview** is a thumbnail grid with All and Current tabs, 2×/3×/4× density, sharp tall-Webtoon thumbnails, a frosted backdrop, and equal-width previous and next chapter buttons.
- **Capture frames the live screen** (Webtoon seams, spreads and zoom level preserved) with steady crop handles, plus a Full page mode; save or share as a PNG.

### Look and motion

- **Liquid Glass everywhere.** Bars, menus, docks and cards blur whatever sits behind them, and scrolling content melts into the top bar's progressive blur band. Edge refraction is on by default on Android 13 and newer.
- **Menus pour out of the button that opened them** and drain back on close; submenus rise beside the menu.
- **A magnifying lens follows your finger** when you hold a tab bar item or segmented control.
- **The tab bar folds away as you scroll down** and springs back on the way up, on tab switch, and on search.
- **Continue and Resume transitions expand from your tap point**, with coordinated background scaling and spring motion.
- **Consistent tactile controls:** switch thumbs stretch under your finger, sliders become lenses, buttons squeeze on press, spinners morph, progress bars ripple, toasts stack as glass pills, and selection action bars scroll instead of clipping Done.
- **Wallpaper colours, one icon set, clearer TalkBack:** an optional Material You palette (on by default on Android 12+), cover-derived tinting, filled active tab glyphs, and better state announcements.

### Library and Continue reading

- **Continue reading cards show reading recency and page-progress rings**, pass drags into the library grid, and open a dedicated See all screen.
- **The filter menu is rebuilt** (active-filter count, layout picker, columns, sort with tap-to-flip, categories and quick filters), and search moved to the bottom of the screen and searches the whole library.
- **Library updates run in parallel,** cadence prediction filters bad chapter drops, and volume-aware recognition understands Vol. N patterns and fills single gaps.
- **Layout switching keeps covers in place** while tiles glide, and the download queue takes drag-to-top and swipe-to-cancel.

### Title page

- **The cover zooms out of the tile you tapped**, flies into place, and shrinks back into the tile on back or predictive back.
- **Chapter rows are scannable:** unread dot, chapter number, scanlator, date, per-row download button, and source names directly on merged titles.

### Feed, History and Upcoming

- **One Feed | History capsule** switches between updates and history, with multi-selection actions.
- **Same-day updates group under a shared cover** with per-day expand and collapse, preloaded covers, and pinned day headers.
- **Feed polish:** the top blur is back, blank gaps and chip shake are gone, and pull-to-refresh runs real library updates.
- **A Time format setting** (System, 12-hour, 24-hour) applies to History and the reader clock.

### Browse, Search and Sources

- **Browse folds the tab bar into a bottom search bar** that filters live and hands off cleanly to global search.
- **Global search gains bulk selection,** in-library badges, and clearer empty and retry states.
- **Add Sources shows live install progress,** and Browse Home gets pull-to-refresh and wider tablet shelves.
- **MangaDex links open the title page directly** on the first tap, without auto-adding it to your library.

### Tracking

- **Comick tracker support.**
- **Search trackers by numeric ID** with the `id:` prefix on AniList, Bangumi, Kitsu, MangaUpdates and Shikimori.
- **Auto-tracking links new titles across every signed-in tracker** (staying off for upgraders), with background linking of your existing library, a live progress screen, and Run now / Stop controls.
- **Tracker profiles get refresh buttons** inside Tracking settings.

### Sync, backup and restore

- **Kotatsu backups restore directly,** migrating titles, categories, reading progress, history and bookmarks, then reporting missing extensions with automatic install retries.
- **Restores keep your furthest progress and earliest date added,** and skip damaged backup entries instead of failing the whole restore.
- **One truthful sync pill** with live stages, docked above the tab bar.

### Settings and localization

- **Settings search has no result limit,** tablets get a side navigation rail and two-pane settings, and wide title pages show the cover beside the chapters.
- **Glass strength is a continuous slider** (Clear, Tinted, Frosted, Opaque, auto-switching to Opaque under Battery Saver), with an edge-refraction toggle, renamed header styles, and Time format under Appearance.
- **Polish:** aligned settings text, masked password inputs, clearable sync fields, CSV export on Save, and sensitive headers redacted in verbose logs.
- **Localization restored** across Library, Feed, Details, top-level Settings and shared components.

### Downloads, database and performance

- **Pipelined downloads** start the next chapter while the current one finishes, and queues skip redundant disk probes.
- **Faster database and startup:** WAL mode with a busy timeout, deferred job-manager init, chunked history resets, and faster sync, trust-check and notification hot paths.

### Fixed

- Crashes when opening menus, applying smart backgrounds or bitmap transforms in the reader, pulling to refresh in Feed, and pressing Back in two-pane Settings.
- A startup retry loop from saved positions pointing at deleted chapters, and stale page-total lookups for missing chapters.
- Titles briefly flashing "0 chapters", and MangaDex titles with chapters removed for licensing failing as "No chapters found".
- Off-by-one scrubber labels, vertical capsule alignment, pixelated Webtoon thumbnails, comic text bleeding behind the Page Overview backdrop, and Capture grabbing a single raw page instead of the live view.
- Button labels sitting off-centre, Done truncating, cramped settings values, reader chrome legibility on bright pages, RTL chapter arrows, failed loads showing blank screens, drag-to-reorder moving the wrong item, RTL sliders and switches, refresh spinners, toast heights, wide-sheet predictive back, and first-run storage setup across rotation.

## 0.2.2 (Android and Windows)

### Android

#### Library
- **The Continue reading shelf stays put when you swipe between categories.** It used to be part of every category page, so a swipe moved two copies of it.
- **See all opens the Continue reading list** instead of switching to another tab.
- **The tab bar pill stays on the tab you picked.** A small drag on the bar could send the pill back to an old tab.
- **Progress rings show page progress for every chapter**, not only the last one you opened.

#### Sync and restore
- **The sync pill shows real progress** instead of sitting at 0 %, and sits above the tab bar so it no longer covers snackbars.
- **The restore screen names each source** (for example "MangaDex") instead of showing a number, notices extensions as soon as they finish installing, and retries a failed install twice before showing "Download failed".
- **A restore no longer resets when a title was added** to your library.

#### Fixed
- **A crash when returning to the app from the About screen.**
- Chapter titles on the title page are tidied up, History labels unnumbered chapters properly, and the global search retry button is easier to see.

### Windows

- **The mouse-wheel step setting works** (issue #2). Quarter, Half and Full now scroll that far in long-strip mode; before, all of them scrolled like System.
- **Sync no longer wakes your phone mid-reading.** A race in the sync hub could signal a change while you were still on the same page.
- **Backups made within the same minute no longer overwrite each other.**
- **A library written by a newer version of the app is refused** instead of being opened and damaged.
- **A thin sync from another device no longer resets when a title was added.**

## 0.2.1 (Android and Windows)

### Android

#### Restoring a backup
- **The restore screen lists the extensions your backup needs.** It checks your extension repos and offers **Install** for each source it finds, or **Install all**. Sources none of your repos have are listed too, with a link to add a repo.
- **Neko merges link themselves.** A merged title whose source extension wasn't installed during the restore now links up as soon as you install that extension. You don't need to restore again, and chapter progress is kept.

#### Merging
- **Fixed: a merged title showed twice in the Library.** Merging left the original titles in your library next to the merged one. New merges hide them. Existing duplicates are cleaned up the next time the app starts.
- **Removing the second-to-last source from a merge unmerges the title,** and the source that remains becomes a normal library title again.
- **A clearer Merge sheet:**
  - Every source shows its cover and full title. One menu holds Move up, Move down and Remove.
  - Search results are grouped by source, and their covers load.
  - A title you've already merged says "Merged".
  - It searches all your other sources at once, skipping the ones already in the merge. Tap a source chip to search just that one.
  - Only the Merge button merges, so scrolling the results can't merge a title by accident.

#### Fixed
- **The top bar flickered when switching tabs.** Its buttons could swap back to the previous tab's, or vanish for a moment. They now change once, in step with the page.
- **Pull down anywhere on a title page to close it** when you're at the top. Before, only a pull on the header worked; on the chapter list the pull just stretched the list.


### Windows

- **Long-strip reading:** middle-click to auto-scroll, and set how far one mouse-wheel step scrolls in the reader settings.
- **The navigation pane no longer covers the reader.**

## 0.2.0 (Android and Windows)

### Android

#### Your library and sync were losing data. Fixed.
A full audit of backup, restore and sync found 12 bugs. All are fixed and each has a test.
- **Merged titles lost chapters after restoring a backup.** A merged title's sources were linked before the source titles were restored, so later sources were dropped. Every restore now links them once everything has arrived.
- **Restoring an older backup could move you back in a chapter.** The further page now always wins. Syncing never rolls back newer progress on your phone.
- **Backups wrote merged titles twice.** In one real library, 142 titles were doubled and 141 had every chapter doubled, so a merged title showed 168 unread instead of 84. New backups write each title once. Restoring an older backup that has the copies now skips them.
- **Every page turn told MangaDex you hadn't read the chapter,** and a library update erased your MangaDex read markers. Read state now goes to MangaDex only when it actually changes.
- **Chapters from a Neko-merged source were deleted** by the first MangaDex refresh if that source wasn't installed yet. They are now kept until you install it.
- **A sync asked for during another sync was dropped.** It now runs right after, up to three passes.
- **Rows that failed during a sync were marked done anyway.** They now trigger a full sync instead.
- **Restoring from a file left titles stuck as "syncing".** Cleared now.
- **Quiet series got a "next update" date in the past.** The prediction now always lands in the future.
- **Merged titles showed no cover.** MangaDex's image server blocks browser-like requests from other sources. Those covers now load.
- **Your library froze while a backup restored.** Open screens (Library, Feed, History, Updates) now wait and refresh once at the end, instead of re-running their queries for every restored title. Restoring a real 800-title library took 1 min 21 s with 0 errors.

#### Faster and smoother
- **Taps after going back were sometimes ignored, and Details sometimes loaded slowly.** A trace on a real phone found the app's main thread blocked for 1.1 to 1.5 seconds. Two causes, both fixed:
  - Opening a title waited for the database, and that wait couldn't time out while the database was busy.
  - Every title you opened re-saved its related titles, even ones already saved. Each save made History, Updates and the home-screen widget re-run their queries.
- **The library loads about twice as fast from a cold start** (measured on a 2,400-title library: grid ready in ~6.8 s instead of ~13.4–16.8 s). Two startup fixes: the home-screen widget no longer runs its library queries when no widget is placed, and its updates subscription no longer re-runs for every library change.
- **Opening a title starts moving within two frames.** It used to wait about 120 ms before starting.
- **Fewer dropped frames.** Measured on a phone: Details open and close drop to a 20 ms 90th percentile (from 23 ms), and scrolling the nav bar to 0.3 % janky frames (from 1.1 %).
- **Faster after installing.** The app ships a wider startup profile, so it runs at full speed sooner.
- **The Similar tab** shows covers again (every card was blank) and lists matches as soon as they're found, instead of after about 8 seconds.
- **Opening a chapter is no longer queued behind a library update.** MangaDex page-server lookups now go first.
- **Browse remembers lists** for 30 minutes, and searches for 10 minutes. You can browse offline, and pull to refresh or Retry fetches fresh.
- **Details re-checks a title for new chapters only if it was last checked more than 6 hours ago.** Before, library titles were never re-checked when you opened them.
- **Extension store lists are kept for 6 hours.**
- **Covers a site refuses are not requested again for 30 minutes.** Tap the cover on Details to retry right away.
- **Chapters downloaded by Neko are recognised** when you copy its downloads folder over, including MangaDex chapters (their folder names differ from ours).
- **The library badge settings apply to the new tiles:** unread pills, the Continue button and its reading-progress ring follow Library options › View Options, each grid size gets its own tile width, and the header pill shows the title count (and only opens the category menu if you use category tabs).

#### Kinder to sites
- **Page images:** at most 2 at a time per site, 350 ms apart. **Covers:** 4 at a time, 120 ms apart.
- **The reader loads 3 pages ahead** (was 10). A chapter it loads ahead of time fetches at most 2 pages until you reach it.
- **Library updates check 2 titles at a time** (was 5). **Downloads fetch 4 pages per chapter** (was 5).

#### Motion
- **Opening a title:** the cover grows into its page, timed to iOS and slowed so it reads as motion rather than a cut. The page behind blurs slightly.
- **Closing follows how you close.** A quick flick or swipe closes in about 150 ms; a slow, deliberate back takes about 380 ms, and speeds in between scale smoothly. The back button closes at the relaxed speed, unless you press it right after the page lands.
- **Drag a title page down to close it.** Pull down on the header: the page follows your finger and shrinks. Let go, and it flies home into its cover, or springs back if you didn't pull far. A fast flick needs only a short pull.
- **The reader opens out of what you tapped:** the Continue button, a chapter row, a tile's play button, an Up Next card, or a History, Updates or Feed row. It closes back into the same spot.
- **Every way of opening a title or chapter uses the same transition,** including Feed, History, Updates, MangaDex lists and the Similar tab.
- **Covers keep their own shape in flight.** A wide or square cover no longer stretches into a 2:3 card, and the animation lands without overshooting.
- **Menus grow out of the button that opened them.** Fixed across the app: several menus, such as the list settings like Tablet UI, used to open from the far left edge. The Library options menu now grows out of the filter button in the nav bar; it used to appear as an empty shape near the top of the screen and slide into place.
- **The nav bar shrinks without cutting tabs in half.** The minimized pill keeps its icon, and it reacts to your finger sooner.
- **The small title in the top bar appears only after the large title has scrolled away.** The band behind it stays solid, so rows no longer show through.

#### New
- **Title page header:** Settings › Appearance › Title page header lets you choose **Centred cover** (default) or **Classic**. The page holds its layout from the first frame, so nothing jumps when it finishes loading.
- **Cover colour behind title** (off by default): the title page takes a deep shade of its cover's colour, with matching buttons. Text keeps a readable contrast.
- **"N pages left in chapter"** in the reader's top bar.
- **Check for new chapters** is now a button in the title page's top bar. Pull to refresh was removed there because pulling down now closes the page.
- **Smart updates** (Settings › Library, off by default): background updates check only titles whose next chapter is predicted to be out. Late titles are re-checked every 12 hours; titles without a prediction, weekly. Pull to refresh still checks everything.
- **Release calendar** button on Feed.
- **Global search:** a source that failed shows its error and a Retry for just that source.
- **Merged titles:** the source line counts real sources and opens the Merge sheet. Chapters from several sources sort by number, then upload date, then source order. Tiles say "Merged".
- **Filters read All / Only / Hide** instead of strikethrough and warning red.
- **The update and sync progress chip** shows only on the home tabs, so it no longer covers Settings or Details.
- **Progress ring** (Library options › View Options, shown when the Continue reading button is on): turn off the ring around the tile's Continue button.
- **Navigation style "MangaDex" is now called "Simple"** (Library, Feed, Browse). **Show Updates / Show History** appear only for the Classic style, where those tabs exist.

#### A new Feed
- **Continue** at the top: the titles you're reading, as a row of covers in their real shape. The first one has a play button that opens your next page, with "page X of Y" and a progress bar. This replaces the old "Jump back in" card and the Up Next row.
- **New chapters on a timeline.** Each day has a marker with its title and chapter count and a Mark read action, and the marker stays pinned at the top while you scroll through that day.
- **Cards show the newest chapters as chips** (up to three, then "+N"). Tap a chip to open that chapter, or the card to open the title. Titles you've read stay in place, faded, so the list doesn't jump.
- **The Feed opens instantly after the first visit** and no longer reloads each time you switch to it.
- **Fixed: the app could run out of memory and close.** Every visit to Feed left a copy of its data behind, and each copy re-read the library on every change, so a library update could fill the app's memory.
- **Chapter numbers like 3.2 no longer show as "3.200000047683716"** on the Continue card, Feed and History.

#### One design
- **The Tsuzuki Next design replaces the old one.** Progress tiles with a reading ring, the large centred Details header, the new Feed and grouped header pills are now how the app looks. Settings › Advanced › Layout lab is gone: Material 3 standard motion timings and large scrolling titles are always on.

#### Updates
- **Beta builds and stable builds never pick up each other's APK** when updating.


### Windows

#### A new look
- **The Tsuzuki Next design replaces the old one.** It has:
  - a Mica window with a labelled navigation pane and a standard Windows title bar;
  - a new Home with a "Jump back in" hero;
  - progress tiles in the Library, plus a list view and bulk selection;
  - day-grouped History;
  - **a new Updates page**, matching the Android Feed: a Continue shelf of the titles you're reading (covers in their real shape, the first with a play button and "Page X of Y"), then new chapters on a timeline with a marker per day, its title and chapter counts, and Mark read. Cards show the newest chapters as chips (up to three, then "+N"). Click a chip to open that chapter;
  - a reader with a filmstrip (S), a thumbnail explorer (T) and a settings flyout.
- **Settings use Windows 11 cards:** Appearance, Library, Reader defaults, Sync, Backups, About.
- **Title page header:** **Centred cover** (default) or **Classic**, in Settings › Appearance. Covers keep their real shape.
- **Cover colour behind the header** (off by default), like on Android.
- **The small title in the title bar appears only after the large header has scrolled away,** on every page.
- **The Library filter menu gains Downloaded** (titles with a downloaded chapter; it refreshes as downloads finish) **and Merged**, next to Unread only and Readable on this PC.

#### Opening a title or chapter
- **One transition from everywhere:** the cover or row you clicked grows into the page and shrinks back into it. That includes the command palette, "Added to library" toasts, Downloads, Updates and History menus, Continue cards and the merge sheet.
- **Timed to iOS.** A title or chapter opens in about 210 ms, starting about 50 ms after the click. It closes in about 340 ms with a soft settle. The page behind blurs.
- **Drag a title page down to close it.** It follows the mouse; let go past a short distance, or flick, and it flies into its tile.
- **If Windows animations are off,** pages simply fade.

#### New
- **Mihon extensions on the PC.** Paste an extension store link in Browse › Extensions, then install extensions from it.
  - The first install downloads extension support once: about 227 MB, a Java runtime and Suwayomi's Android layer, checked against pinned checksums.
  - Extensions run in a separate process.
  - Sites behind a Cloudflare challenge, extension filters and extension settings aren't supported yet.
- **Downloads and offline reading:**
  - Download the next 5, 10 or 25 unread chapters, all unread, everything, single chapters or a selection.
  - The Downloads page has a queue with pause, reorder, retry and per-series delete.
  - Settings › Downloads sets the folder, unmetered-only, delete after reading, and auto-download by category.
  - Uses Mihon's folder layout, so chapter folders copied from a phone are picked up.
- **Tracking:**
  - Sign in to MangaUpdates or Kitsu (tokens stay in Windows Credential Manager), then link a title from Details › Tracking.
  - Finishing a chapter moves tracked progress forward, never back, and is retried if you were offline.
  - AniList, MyAnimeList and MangaDex lists advance locally and are sent by the phone.
- **Merge editing:** merge titles, choose the info source, reorder, add or remove sources, and unmerge, from Details. Merges sync to the phone the same way Android stores them.
- **Command palette (Ctrl+K):** titles, pages, commands and per-source search.
- **Browse filters:**
  - MangaDex: sort, rating, status, demographic, language, and tags to include or exclude.
  - Weeb Central: its own filters.
  - Search is scoped to the source you're in, with suggestions.
- **Weeb Central** as a built-in source. It requests at most once every 2 seconds.
- **Reader:**
  - layout, direction, fit and spread offset remembered per series;
  - spread offset (O), go to page (G, e.g. `12` or `12/48`), a shortcut sheet (?), Home and End, wheel and Ctrl+wheel zoom, double-click for 100 % or fit;
  - a redesigned end-of-chapter screen with an Up Next card and your resume point.
- **Updates and History:** dense rows on wide windows, an "Unread only" filter, and "Mark all in view as read" (it asks first).
- **Tile right-click menu:** Continue, Open details, Mark one ahead read, Set categories, Copy MangaDex link, Mark all read, Remove (it asks first).
- **Sync status in the title bar,** with clear states: Starting, Synced, Pair your phone, Sync off and Sync error. Banners explain problems such as a port already in use or a phone with the wrong key.

#### Faster
- **Home and Library are fully drawn about 2.5 to 3 seconds after launch** (was about 10). Covers are saved at display size, and on-screen covers load first.
- **History loads in about 2 ms** (was 347 ms). Library reads are about twice as fast, and chapter lists about three times.
- **A library refresh no longer redraws everything for each title.** It updates the screen in batches.
- **Browse lists are kept for 30 minutes** (searches for 10) and still show offline. Store indexes are kept for 6 hours. Details re-checks a title after 6 hours.
- **Kinder to sites:** at most 2 page requests per site at a time, 350 ms apart. The reader loads 3 pages ahead, plus 2 from the next chapter.

#### Fixed
- **A crash when reading double-page spreads.** The app was releasing images that Windows still needed to draw.
- **Adding several titles from Browse** duplicated a tile, shifted the grid and hid a title.
- **A library refresh** never deletes chapters you've read, started or bookmarked. A source returning an empty chapter list no longer wipes a title.
- **Chapters synced from the phone** (like 12.1) no longer get re-saved on every refresh.
- **Saving a title from Browse** no longer erases its details.
- **Back** returns to the tile you came from, and pages under the reader no longer show up in screen readers.
- **History** shows one header per day.
- **Hover actions on Updates and History rows** were invisible. They now fade in.
- **The tray icon comes back** after Explorer restarts. A failed automatic backup or update restart is reported instead of passing silently.
- **If Tsuzuki closed unexpectedly,** it says so on the next launch and points to the log folder.


### Both

- **Sync stays compatible with SyncYomi 1.5.8.**
- **Backups stay in the `.tachibk` format** that Mihon and its forks can restore.

## 0.1.0 (Android and Windows)

First public release. Tsuzuki is a manga reader for Android with a Windows companion that keeps both in step: the same library, the same categories, the same page.

### Android

**MangaDex, built in**
- Sign in with your MangaDex account. Follows, reading status, custom lists, recommendations, author and group pages, and the comment thread for each title.
- Follows sync: titles you follow on MangaDex can come into your library, and reading status goes back.
- A Feed of new chapters from your library and your follows, grouped by day, with Up Next at the top.
- Details pages show the rating, follow count, chapter estimate and every available cover.

**Other sources**
- Extension sources from any extension store. Untrusted extensions ask before they run.
- Chapters from another source can be merged into a MangaDex title, so one entry covers every scanlation.
- Migration moves a title to another source and keeps your progress.

**Library and reading**
- Categories, filters, sorting, and a Continue button on every title.
- Reader with paged, long-strip and webtoon modes. Progress is saved to the exact page.
- Downloads, tracking (AniList, MyAnimeList, Kitsu and others), and backups in the `.tachibk` format that Mihon and its forks can restore.

**Look and feel**
- Covers grow into their details page and shrink back into the grid. The predictive back gesture previews where it goes.
- Glass navigation: the bottom bar shrinks to the current tab while you read down a list and comes back when you scroll up or tap it.
- Large titles, menus that grow out of the button that opened them, and lists that bounce at their edges with a long, soft glide.
- Browse home with shelves of popular and recently updated titles from each pinned source.
- Every screen, including migration, notes and source settings, uses the same Tsuzuki look.

**Sync with Windows**
- Pair once by scanning a QR code on the PC. Library, categories, read state and page progress then move both ways over Wi-Fi, within about a second while both apps are open.

**Updates and stability**
- The app tells you when a newer `android-v*` release is out and installs it.
- A damaged library entry is repaired at start-up instead of crashing the app, and Feed and Details keep working when one title has bad data.

### Windows

**Reading**
- Native Windows reader with Library, Details, Updates, History and Browse, using MangaDex directly.
- Single-page, two-page (right to left) and long-strip reading, with exact page progress.

**Sync hub for the phone**
- The Windows app is the sync hub. There is no separate server to install.
- Pair a phone from **Settings > Sync > Pair a phone**. Progress you make on either device reaches the other within about a second.
- It keeps syncing from the tray when you close the window, and can start with Windows.

**Backups**
- Backups that Android Tsuzuki and Mihon can restore, and restore from their backups.
- Choose the backup folder, choose how many backups to keep, and turn on Google Drive backups only if you want them. A backup runs once a day.

**Updates and comfort**
- Settings shows when a newer `windows-v*` release is out and installs it on restart.
- The window opens at the size and position you left it.

**First run**
- Windows asks whether Tsuzuki may use the network. Allow it on private networks, or the phone cannot reach the sync hub.
- The installer is not code-signed. SmartScreen asks once: choose **More info**, then **Run anyway**.
