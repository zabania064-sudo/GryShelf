# GryShelf DESIGN.md — Brief #2 (2026-12-23)

Palette: Black Basalt #1A1A1A base, Bone #F7F3E8 text, Glacier Blue #B8E2F2 accent.
Elevation front-lighter: bg #121212, surface #1A1A1A, raised #242424, sheet #2E2E2E.
Accent exactly 3 spots per screen: active tab/headline word, primary button, one shape
(progress/selection). Never accent body text. Danger Ember #E4632A.
Type: BIERIKA display intended, license UNVERIFIED, not bundled; substitute is system
sans semibold tight tracking for wordmark/titles, labeled here only; Settings About stays user-facing.
Body Inter intended; system sans body until Inter subset is vendored with license.
Icons: Lucide-style hand-drawn vector glyphs, 24dp in 48dp hits, stroke round.
Buttons: primary 52dp Glacier fill Basalt label, 17sp cap (half-height rule capped,
never display size), consistent min width, wide only where full-width named.
Secondary actions are Bone-on-raised chips with 48dp hits, never taupe text links.
File badges: Bone/Glacier duotone page, muted type-color dot only.
Headers: one 24sp title scale/baseline every tab; indexed status on Shelf only.
Search: filled container, icon, Bone placeholder; empty query is neutral.
Proximity: 4/8 inside group, 16/24 between groups, heading 24 above / 8 below.
Tabs: Shelf/Recent/Groups/Search/Settings, swipe + tap equivalent, indicator tracks finger.

## Anti-pattern bans (Unslop step 1)
Decorative gradients/gradient text/glow; box-around-everything; greeting hero; stats
strip; floating hint banners; equal-weight rows for unequal actions; icon-only novel
glyphs; even spacing; centered long paragraphs; all-bold hierarchy; pure grey text;
placeholder-as-label; Submit buttons; delete beside save; one big fake shadow;
title-case labels; black text on colored bg; dark mode as light flipped; accent in
more than 3 spots; more than 3 alignment lines; gesture-only paths; silent save/skip;
ads/cloud upsell/account walls; generic dev schema without comparable research.
Eased scrim over cover thumbnails is the named gradient need (text legibility).
Editor actions (v0.8.2, Grimm "make it as icon"): bare Lucide-style glyphs,
no filled boxes/pills in editors/dialogues/toolbars. Tiny caption under mode
icons (Note/Ink/Highlight/Sign/Form) and Save/Edit/Set/Done; selected =
Glacier glyph + dot. Save floppy, Cancel X, Discard trash (Ember), Prev/Next
chevrons, Zoom magnifier + %. Dialogue actions icon + small text row.
48dp invisible hits, accessibility label on every icon. Ban: boxed editor
buttons, filled mode pills, display-size dialogue pills.
