# Nova design rules

Every screen, component, colour and animation in Nova has to meet this bar. The rules sit on top of the Moonlight mono system in `app/src/main/java/com/nova/agent/ui/Theme.kt` and the kit in `Kit.kt`, and they never replace either. Where a rule names a value, use the token. If the token you need doesn't exist yet, add it with a comment saying why.

A UI change is **done** only when it passes the checklist at the end.

## Tokens

| Need | Use | Never |
| --- | --- | --- |
| Colour | `Nova.*` (`ink → night → surface → raised → lit`, `text`, `textDim`, `textFaint`, state colours `tide`, `ember`, `slate`, `ok`, `danger`) | `Color(0x…)` in a screen |
| Focus ring | `Nova.focus` through `Modifier.focusRing(source, shape)` | removing focus indication |
| Scrim | `Nova.scrim` (graphite) | `Color.Black` |
| Destructive edge / fill | `Nova.dangerLine`, `Nova.dangerFill` | a second red |
| Radius | `MaterialTheme.shapes.*` or `Radius.*` (chip 8, control 10, tile 12, card 16, sheet 20, tail 4) | `RoundedCornerShape(12.dp)` |
| Gutter, touch target, prose width | `Measure.Gutter` 20, `Measure.Touch` 44, `Measure.Prose` 520 | ad-hoc padding for alignment |
| Duration | `Motion.PRESS` 140, `QUICK` 180, `MENU` 220, `ENTER` 320, `AMBIENT` 600, `HOLD` 1000; exits use `Motion.exit(enter)` (×0.8) | `tween(300)` |
| Easing | `Motion.EaseOut` (0.23, 1, 0.32, 1) for entering and leaving; `Motion.EaseInOut` (0.77, 0, 0.175, 1) for moving | `tween()` with no easing, `FastOutSlowIn`, any spring with bounce |
| Gradient | `easedStops(color, from, to)`, which gives 9 stops on an ease-out curve | `listOf(a, Color.Transparent)` |
| Reduced motion | `LocalReducedMotion.current` | reading `Settings.Global` in a screen |

### Colour

- **One hue for the whole graphite ramp.** Every grey, from `ink` to `text`, is oklch(L, 0.003–0.012, 268°). A new grey moves only L and a little chroma. At this chroma, 8-bit hex can't hold the hue to better than a few degrees, so pick the nearest hex value.
- **Contrast.** Every text colour reaches 4.5:1 on every surface up to `lit`. `textFaint` (#8C8F97) is the floor, so nothing dimmer may carry words. `danger` (#F05658) reaches 4.5:1 on `raised`, which keeps field errors readable.
- **Colour has meaning.** The accent is off-white. Tide means Nova is hearing you, and ember means it is thinking, acting or speaking. Slate, ok and danger are the only other colours. Icons stay neutral.
- **Shadows.** Nova has none. Depth comes from surface steps and hairlines. If a shadow is ever added over the orb's coloured wash, tint it toward that wash.

### Type

Display (Bricolage) and Mono (JetBrains Mono) come in weights 400 and 500 only. Nothing under 14sp uses a weight below 400 or a colour dimmer than `textFaint`.

## Components (Kit.kt)

| Component | What it guarantees |
| --- | --- |
| `NovaButton` | Scales to 0.97 on press, shows a focus ring and is at least 44dp tall. Labels wrap, so the button gets taller and never clips. `busy` + `busyLabel` puts a spinner and a working label inside the button, at full strength, and keeps the button the same size. `disabledReason` is shown under a disabled button. |
| `NovaIconButton` | The same press scale and focus ring, on a 44dp square. |
| `HoldButton` | Confirms a delete you can't undo. You hold it for 1 s while a fill sweeps across. Letting go, sliding off or scrolling cancels it, and the fill snaps back in 176ms. Keyboard, Switch Access and TalkBack users get a confirm dialog instead. |
| `Segmented` | The selected pill glides between options with `EaseInOut`. The selected option has a lit fill, a brighter edge and a heavier, brighter label, so it reads in grayscale. It is a radio group to TalkBack. |
| `NovaSwitch` / `ToggleRow` | The knob glides and stretches 12% mid-travel, then rounds again. The whole row is one switch target. |
| `NovaField` | The label sits above the field and the placeholder shows only an example. `error` marks the field invalid and shows the fix right under it. Focus shows an off-white ring. |
| `IconSwap` | The new icon fades in from 0.8 scale. The old one shrinks, blurs 4dp and fades underneath it. |
| `Modifier.enter(i)` | Fade and rise with a 30 ms stagger, capped at 10 rows. Reduced motion makes it appear at once. |
| `Modifier.successPulse(key)` | One 1.04 pulse on the thing that succeeded. |
| `EmptyState` | Says what will appear here and offers the action that fills it. |
| `NovaNavBar` | The selected-tab pill glides. Each tab is a 56dp target, Role.Tab, pinned to the bottom edge. |

## Layout

- A screen has one left edge and one right edge (`Measure.Gutter`) and one centre axis. Align to an existing edge before adding padding.
- Nothing scrolls sideways from 360dp up. Chips wrap with `FlowRow`, and wide content scrolls inside its own container.
- Running text stops at `Measure.Prose`, which `Hint` and the `ScreenColumn` subtitle already apply.
- The page action is always the `ScreenColumn` `trailing` slot at the top right. Dialog actions go bottom right, and form actions go at the end of the form.
- Destructive actions never sit beside the primary action. They go at the far end, in a separate section, or behind a hold.
- One primary (`Tone.Primary`) button per view.

## Motion

- Only transform and opacity animate on large layers. Height animates only on small elements, such as the live caption or a panel expanding.
- Menus and popovers run 150–250ms (`Motion.MENU`) and start at `Motion.PopScale` (0.95) from their trigger. Modals stay centred.
- Exits run about 20% shorter than entrances (`Motion.exit`).
- While something is held or dragged, it follows the finger directly. Easing applies only after release.
- Crossfades: on opaque surfaces, the new layer goes over the old and the old stays whole until the new one is opaque. Nova's screens are transparent over the ambient backdrop, so there the old layer fades out quickly underneath instead, to avoid text ghosting through text. Fade a group as one by fading the parent.
- Never animate keyboard-initiated actions or things seen hundreds of times a day.
- **Reduced motion.** Compose tweens already go instant when the animator scale is 0. Hand-rolled motion (`rememberClock`, `enter`, `successPulse`) checks `LocalReducedMotion` and holds its end state.

## Patterns not in the app yet

When one of these first appears, build it to this rule and add it to the kit:

- **Menus and popovers.** Use `transformOrigin` at the trigger, scale from 0.95, open in `MENU` and close in `exit(MENU)`.
- **Search.** An icon button that expands in place into the field and collapses back when empty and blurred.
- **Skeletons.** Same rows, heights and gaps as the real content, which fades in over the skeleton without moving anything.
- **Overscroll.** Use Android's stretch overscroll (the default on 12+). Don't turn it off.
- **Multi-step flows.** Show "Step 2 of 4" with the step names, and let users revisit finished steps without losing what they entered. Setup is a checklist, not a flow; its ring shows progress.

## Known gaps

- **Tab scroll position.** Switching tabs disposes the screen, so scroll position resets. The fix is a `rememberSaveableStateHolder` around the tab content in `MainActivity`. It waits until M6 merges, because M6 edits the same block.
- **M6 screens** (`MemoryScreen`, `RoutinesScreen`, `SettingsScreen`) already pick up the new kit. They still need these changes:
  - "Forget everything" and the routine delete should become `HoldButton`.
  - Disabled Save buttons should pass `disabledReason`.
  - Validation `problem` text should go through `NovaField(error = …)`.

## Checklist

For every screen and component a change touches:

1. Tokens and kit components only; no one-off colour, radius, duration or easing.
2. Every grey is on the 268° ramp; scrims and tints use Nova's own colours.
3. The one important thing per surface stands out.
4. Any shadow on a coloured surface is tinted (Nova uses none).
5. Edges are shared; no new alignment lines.
6. No sideways scroll from 360dp, motion included.
7. Full-height layouts use `fillMaxSize` with window insets, never a fixed screen height.
8. Button labels wrap and are never clipped.
9. No text under 14sp is thin or dimmer than `textFaint`.
10. Urgent states say so in words ("Download failed: …", "Hold to delete").
11. Every interactive element shows `focusRing` on keyboard focus.
12. Pressables scale to 0.97; submit buttons use `busy`.
13. Deletes that can't be undone use `HoldButton`.
14. Pills glide, knobs squash, menus grow from their trigger, search expands in place.
15. Skeletons match their content and hand off without a shift.
16. Only transform and opacity animate on large layers.
17. Menus run 150–250ms; exits use `Motion.exit`.
18. Entering and leaving use `EaseOut`, moving uses `EaseInOut`; no bounce.
19. Popovers start at 0.95 from their trigger.
20. Rows stagger 30ms (`enter(i)`); details settle a beat apart (`Motion.DETAIL_BEAT`).
21. Old and new states overlap; groups fade as one.
22. Icons swap with `IconSwap`; success pulses once.
23. Gradients use `easedStops`.
24. Reduced motion holds every animation at its end state.
25. The page action is top right; destructive actions are set apart.
26. Every input has a label above it.
27. Errors say how to fix them, under the field.
28. Scroll position, expanded rows and filters survive back, close and save.
29. Multi-step flows show the current step and what's left.
30. Selected states read in grayscale.
31. Empty states say what goes there and offer the action.
32. Disabled buttons say why (`disabledReason`).
33. Running text stays within `Measure.Prose`.
34. Details expand in place.
35. Targets are at least 44dp (`Measure.Touch`).
36. One primary action per view; secondary options are grouped.
