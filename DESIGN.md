# Rex Watch design

How Rex Watch looks and behaves, and why. Read this before changing any screen. It records what
ships in the code today; when the code and this file disagree, fix one of them in the same change.

## What it's for

Keeping agent sessions moving while away from the desk, mostly on a walk: one-handed, outdoors,
in short glances, often with the screen off in between. Two jobs, both first-class:

- **Glance and unblock:** see what's working, finished, failed or waiting; approve, answer, reply.
- **Real back-and-forth:** open an agent's terminal and write a proper prompt.

Rules that follow from that:

1. **What needs you comes first.** Blocked and failed agents outrank everything.
2. **Readable outdoors, reachable with a thumb,** useful in a few seconds.
3. **Leave the desk as it was.** Never leave the desktop's sessions resized, owned or changed by
   accident; deletes can be undone.
4. **Private by construction.** Only your own server over your tailnet; no third parties, no
   stored credentials.
5. **Typing is real work,** not just tapping approve.

Rex's terms, used throughout: a **session** holds **tabs**, a tab holds **panes**, and an agent
runs in a pane.

## The look

Stock Material 3 Expressive, to the standard of Google's own Pixel apps (Clock, Phone, Messages,
Settings). With the content taken away, it should look like native Android.

Not:
- Hacker or terminal styling: no green-on-black, no monospace outside the terminal, no scanlines.
- Dense or fiddly layouts: nothing that needs precise taps or close reading.
- Cute or playful touches: no mascots, jokes, confetti or bouncy novelty.

Check a new screen against Google's guidelines at m3.material.io (they need a real browser to read),
not from memory.

Use Material's own components the way Google's apps do. Reach for a stock component before drawing
one. If a screen needs something Material lacks, make it look like Material made it.

## Colour

- **Dynamic colour** from the wallpaper on Android 12 and later (`RexTheme`, `ui/Theme.kt`).
- **Fallback** where the wallpaper gives none (and in screenshots): a calm blue-green scheme,
  `LightFallback` and `DarkFallback`, laid out on Material's tone steps. Primary `#316A6E` light,
  `#A0CFD3` dark; tertiary is a warm peach-brown.
- Use colour **roles**, never raw colours, everywhere outside the terminal. One exception: **added
  lines are green** (`diffTints`), because Material has no role for it and a wallpaper's colours could
  make "added" look like "removed". Removed is the error role. Both carry a + or − too.
- Depth comes from tonal surface containers (`surfaceContainer` and its steps), not shadows.
- **State colours:** needs you = tertiary; failed = error; working = primary; finished =
  primary container; idle = outline.

## Type

- **Google Sans Flex** (OFL, the face of Pixel's apps) for all text, through the Material 3
  type scale, including its Emphasized styles. One variable file, `res/font/google_sans_flex.ttf`.
- **Google Sans Code** for the terminal and the lines of a diff only, because they show real code.
- Both licences are in `licences/` and on the About screen. Keep them there if fonts change.
- Use the type scale's roles (`titleMediumEmphasized`, `bodyMedium`, …), never ad hoc sizes.

## Shape

- Material Expressive shapes. Lists are **segmented groups** (`SegmentedListItem` with
  `ListItemDefaults.segmentedShapes`): large outer corners, small inner ones, a small gap between rows.
- **Menus** are `GroupedMenu` (`ui/Menu.kt`): Material's vertical menu, each group of actions its own
  rounded block with the standard gap between. At most three groups, never the older square menu.
- **Buttons change shape while pressed:** every button passes its `shapes()` pair, keys included.
- The floating button is `SmallExtendedFloatingActionButton`; Material is retiring the original.
- **Bars fill once content scrolls under them** (`scrollingBarColors`): the page's colour at rest,
  `surfaceContainerHighest` after. A name that may be long, such as a file's, gets a
  `MediumFlexibleTopAppBar` and up to two lines.
- **A toggle that is on** changes colour, shape and icon: the filled icon, or the bold one when it
  has no filled form.
- A row that does nothing when tapped is the static `SegmentedListItem`, so it shows no ripple.
- Status badges use `MaterialShapes` polygons, so state never rests on colour alone (below).
- The terminal sits in a 20 dp rounded panel with 8 dp side margins. The message field is fully
  rounded (28 dp).

## State marks

`StatusMark` in `ui/Status.kt`: shape and colour together.

| State | Mark |
| --- | --- |
| Working | Wavy progress ring in primary, turning around a terminal icon (ring only below 36 dp) |
| Needs you | 9-sided cookie in tertiary, hand icon |
| Failed | Square in error, cross icon |
| Finished | Circle in primary container, tick icon |
| Idle | Small outline dot |

**Finished means finished and not yet looked at.** Opening the session's terminal on the phone and
leaving it turns a finished or failed run into idle, so it moves to Quiet, until the next result.
It is one rule for every agent, applied where statuses arrive (`Seen` in `core/`), because agents
disagree: Codex goes idle at the first key or scroll, Claude and pi stay "done" until their next
task. No screen decides this for itself. Reading a result on the desktop can't be seen from here.

Material's `LoadingIndicator` is for waits of a few seconds, such as connecting. Agents work for
minutes, so they get the ring. Pulling to refresh shows it in its container
(`PullToRefreshDefaults.LoadingIndicator`).

## Screens

**Home (`ui/Home.kt`).** A `LargeFlexibleTopAppBar` "Sessions", with the server and link state
as subtitle, then Ports and Settings. Only sessions live here: no
settings or switches. Groups in order: Needs you, Working, Finished, Quiet. Group headers are `titleSmallEmphasized` in primary. Each session row shows its
state mark, its name, one plain sentence about its lead agent ("Claude needs your approval"),
what the agent said, and how long ago ("4 min"). An extended FAB "New session" sits bottom-right.

**Not connected (`ui/Disconnected.kt`).** When the server can't be reached, Home, Ports and Send to
show this in place of their content. Nothing loaded earlier stays up, because it would pass for live.
- **The way to the server is drawn**: This phone, Tailscale, the server. Stops that work are primary
  circles with a tick, the one that breaks is the tertiary cookie with a cross, and those past it are
  grey. Tailscale is left out when the server isn't on a tailnet.
- **One heading says what is wrong, and the main button fixes it:** "You're offline" (Internet
  settings), "Tailscale is off" (Open Tailscale), "dev-box-rex isn't answering" (Try again). Android
  says only that some VPN is on, not whose, so with another VPN on it says the server isn't answering.
- **It comes and goes by itself.** A drop gets 2.5 s to mend before the list goes, unless the phone
  already knows there is no way through. Then it stays through the app's own retries, without
  flickering. Only a retry the person asks for shows, as "Trying…" with dots running to the break.
- A first or slow connection shows the `LoadingIndicator`, not this: nothing has failed yet.
- The top bar says "Not connected" and keeps Settings; Ports and New session go.
- A change of network tests the open connection, since one that died with Tailscale still looks open.
- An open terminal keeps its text and the draft, and says "Offline, reconnecting" in its bar.

**Terminal (`ui/Terminal.kt`).**
- A plain top bar with the session name, and the state in words as its subtitle.
- **Changes** is a button in the top bar, not in the menu: checking an agent's work is as common as
  answering it. It leads to the screen below. The unsent message is still there on coming back.
- Tabs (`PrimaryScrollableTabRow`) when a session has more than one pane.
- **New tab** is in the overflow menu, above Copy text and Rename session, which are a group of their own. It opens a modal bottom
  sheet: "New tab", the folder underneath (the pane on show's), then a segmented list of Claude,
  Codex, pi and Shell. Tapping one opens the tab there and switches to it. While it starts, a wavy
  progress bar shows above the list, and the sheet stays open until the tab is there.
- **Close tab**, in the same menu when the session has more than one tab (closing the last is
  Delete, on Home). It moves to the tab beside it and shows a short snackbar (4 s) with Undo.
  It asks first only when an agent is working or waiting in the tab, or the tab holds several panes.
  Undo lasts only while the phone stays attached to the session, so the pane being closed doesn't
  detach as it goes (`LivePane.keepAttached`).
- The terminal panel, then a row of key buttons (48 dp, filled tonal), then the message field
  and the send button.
- **Attach** (paperclip, at the start of the message field) opens a modal bottom sheet like
  New tab's: "Attach", then a segmented list of Photos, Camera and Files, each with its icon. The
  sheet slides away, then Android's own picker or camera opens, so the app asks for no
  permission. Not a dropdown menu: over the keys it was cramped and looked foreign. Files go to the
  server, and Rex types their paths into the agent's own prompt, as if they'd been dropped on the
  desktop's terminal. Nothing is submitted: the person adds a message and sends.
- While files are on their way, a row above the keys names them, with the amount sent, a wavy bar
  and a cross to cancel. Send waits for them, because a message sent first would go without them.
  A failure turns the row to error container, says why, and offers Retry; it never retries by
  itself, since a dropped connection can hide a success. Leaving the screen doesn't stop it.
- **At a Codex approval prompt, words and files wait.** Codex takes single letters as answers, so
  the `y` in "maybe later" would approve the command, and it throws a file's path away. While one
  is open (Rex's status: Codex, blocked, permission), Send works only empty, as Return; Attach is
  off; files already picked are held; and a tertiary-container line says to answer with the keys.
  The draft stays. Claude keeps typed text in its own message box, so nothing is held for it.
- Photos in formats agents can't open (HEIC, AVIF) go as JPEG; everything else goes as it is.
- Backspace and the arrows repeat while held, as on a keyboard: a tap presses once, a hold past
  400 ms presses again and again, speeding up, until let go. Esc, Return, Ctrl C, Tab and Shift
  Tab never repeat. A press that becomes a scroll of the key row sends nothing.
- The terminal is always dark: `Paper #111416`, `Ink #E1E3E3`, with its own 16-colour palette in
  `ScreenParser.palette`. The program's colours show as the program meant them.
- Text is drawn on an exact cell grid at 12.5 sp, line height 1.32, and pinch zooms from 8 to 22 sp.
- Glyphs the font lacks are centred in their cells.
- **A shell's history is read when wanted.** Each keystroke reads only the newest 32 KB of a shell's
  screen, so typing stays quick over a phone's network; scrolling back reads the long history
  (200 KB), which arrives above without moving the view.
- **Sharing the size with the desktop:** a terminal has one size, set by whichever client owns it.
  The phone takes it when a pane opens and gives it back on leaving. When the desktop takes it
  back, the phone doesn't fight: it shrinks the wider screen to fit its width on an exact grid,
  and shows "Sized for another screen" with **Fit to phone** above the terminal. Never take the
  size back unasked: the two would snatch it back and forth.

**Changes (`ui/Changes.kt`).** What changed in the folder the terminal's program works in. For
reading only: staging, committing and undoing are for the agent, or the desk.
- A `LargeFlexibleTopAppBar` "Changes", with the repository and branch as subtitle, then a connected
  toggle-button row: **Uncommitted** (new files too), **Last commit**, and **Branch** (everything
  since leaving main, committed or not; on main itself, everything not pushed). It opens on
  Uncommitted, or on Branch when all is committed, because agents differ in when they commit.
- Then the totals and a segmented list of files: name, folder, and lines added and removed. What
  happened is said in words ("New", "Deleted", "Renamed from Menu.kt"), never by colour alone.
- **A file** has its name as the headline, and its counts and folder as subtitle. Its lines sit in a
  rounded panel like the terminal's, whose corners flatten as the bar shrinks.
- **A file's lines** keep their shape: long ones run off the side and the whole file scrolls across
  as one, with the line numbers and the bands staying put. A toggle in the top bar wraps them
  instead, under their own indent, and is remembered. Unwrapped is the default: code reads better
  so. Unchanged stretches are one quiet band ("84 lines unchanged · fun look()").
- It is read again on coming back to the app and on pulling down. It never changes under the
  reader's eyes otherwise.
- Very large diffs are cut, and say so. Every file is still listed with its true counts.
- Git runs on the server in a block no window shows, on a copy of the repository's index, so
  neither the desktop nor the repository is touched. Its result is deleted once read.

**New session (`ui/NewSession.kt`).** A connected toggle-button row (Claude, Codex, pi, Shell),
a search field, then a segmented list of projects. While a session starts, a wavy linear progress
indicator shows. The screen stays at full colour, without disabled greying. The search
field filters the list in place rather than opening Material's full-screen search, which would hide
the choice of agent.

**Send to (`ShareScreen` in `ui/Attach.kt`).** Where Android's share sheet leads ("Send to an
agent"). A `LargeFlexibleTopAppBar` "Send to", with what was shared as subtitle, then one segmented
list of every pane: agents first, by how much they want you, shells last. Picking one opens its
terminal with the files on their way. Shared text goes in the message field, unsent.

**Ports (`ui/Ports.kt`).** Port forwarding, like the Mac client's: a port on the server opens
on the phone as `localhost:<port>`, in the phone's own browser. A `LargeFlexibleTopAppBar`
"Ports", then three groups, each left out when empty:
- **On this phone:** this phone's forwards, in primary container so they stand out. Tap to open in
  the browser; the cross stops it at once, without asking, since it's yours and quick to redo.
- **Listening on <server>:** ports that programs in your sessions listen on, such as an agent's dev
  server, with the program and session. Tap to forward; a snackbar offers Open. The phone uses the
  same port number when it's free, so links that name the port still work.
- **From other devices:** everyone else's forwards, by the device's name ("studio"). Stopping one
  asks first, because it cuts off that device. Ones whose device has gone ("Not in use") stop
  without asking.

An extended FAB "Forward a port" takes a port, or a host and port the server can reach. A forward
is a tunnel block in a session: the found port's session, or the first session for a typed one.
While the phone forwards anything, a quiet ongoing notification ("Forwarding 1 port", with Stop
all) keeps the app running so the browser can reach it from the background (`ForwardService`).
Other devices list the phone by its model, such as "Pixel 9".

**Settings (`ui/SettingsScreen.kt`).** `LargeFlexibleTopAppBar`, then sections Server, Alerts,
New sessions and About, with edits in dialogs. Alerts is one switch, "When an agent needs you". It
stays as the person left it: an update, a phone restart or Android ending the service doesn't turn
it off, and the app starts alerts again by itself (`ResumeAlerts`). Only the switch, or Stop on the
ongoing notification, does. That notification gives the same reasons as "Not connected" when the
server can't be reached: "Can't reach your agents", then "Tailscale is off", with Open Tailscale. It
never says it is watching when it isn't, and waits out short drops and its own retries in silence. After a drop,
whatever came to need the person during it is alerted once, even when an agent is back in the state it was in. First run is a single "Connect to Rex" screen.

## Motion

- `MotionScheme.expressive()`. Use its specs (`defaultSpatialSpec`, `defaultEffectsSpec`)
  rather than hand-written durations.
- **Moving between screens:** slide by a fifth of the width plus fade. Forward goes left, back
  goes right (`ui/RexWatch.kt`).
- Predictive back shrinks the screen slightly as you pull.
- **Switching tabs:** only the terminal moves, towards the side of the tab picked. The bars stay
  still. The pane leaving keeps its text as it goes.
- **Scrolling a full-screen agent:** whole lines, from the agent's own redraw. Never fake
  motion ahead of the program: an earlier optimistic slide left blank bands and was removed.

## Words

- Plain sentences about the agent, in the user's terms: "Codex hit an error", "Claude has a
  question". Not Rex's internal states.
- Agent names as people say them: Claude, Codex, pi, Shell (`agentName`).
- Errors say what happened and what to do: "Tailscale is off", with Open Tailscale.
- Destructive actions confirm, and say what is lost and whether it can be undone.
- Snackbars are short (`SnackbarDuration.Short`, 4 s), even with Undo or Open: they report, then get
  out of the way. Never `Long`, and give an explicit duration to any with an action, whose default
  is to stay until dismissed.

## Icon

Adaptive launcher icon: a terminal window on `#1D4E52`, with a peach dot inside the safe zone,
plus a monochrome layer for themed icons. Checked by `IconShot`.

## Checking a change

- Screens are rendered on dev-box with Roborazzi: `./gradlew :app:recordRoborazziDebug`, images
  in `app/build/shots/`. Look at them, light and dark, before calling a screen done.
- Motion is checked from filmed frames: `TabSwitchFilm`, and `FilmTest` against the live test
  server (see its header). Look at the frames.
- Bar: would this look at home in Pixel's own apps? Is it readable outdoors at a glance, with one
  hand? Is anything there that the job doesn't need?
