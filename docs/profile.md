# What you're into: scores, the topic map and Reel Wrapped

Step 3 of the memory layer, after [facts and topics](reel-facts.md) and [the chat](ai-chat.md).
Everything here is worked out on the phone from saves it already has. It works offline, costs no
AI, and nothing new is sent or stored.

## Score (0-100)

Each save on a topic earns points:

| Signal | Points |
|---|---|
| Saved | 1 |
| Opened | 1, plus 0.5 for each further open, 3 at most |
| A to-do ticked, or marked done | 2 |
| Used in a chat answer | 1 |

Points halve every 60 days. The strongest topic is 100 and the rest are relative to it. A topic
needs 3 saves for a score; before that it's listed under "Too early to say". Tapping a topic shows
where its points came from.

The app doesn't record when a to-do was ticked, so those points age from the last time the save
was opened.

The score is shown as a guess from saves. It never becomes a fact about the person, and the chat
doesn't use it.

## Topic map

A circle per topic, sized by its points, at most 40. Lines join topics that share saves, thicker
for more of them. The same saves always give the same map. The list shows the same topics for
anyone who can't use the map.

## Reel Wrapped

One month or all time, as full-screen cards. A period needs 10 finished saves. It says "you
saved", never "you watched", because the app can't see that. Months follow the phone's time zone.

A card can be shared as a picture. The cards with covers and the forgotten save can't be, and no
card shows anything from "What I know about you". `WrappedImage` hands over that one file,
read-only, to the app the user picks.

| File | What it does |
|---|---|
| `Interests.java` | Scores, links between topics, and where circles go |
| `Wrapped.java` | The numbers behind the cards |
| `ProfileActivity`, `TopicMap`, `WrappedActivity` | The screens |

Tests: `android-share/app/src/test/java/dev/reelsharing/share/ProfileTest.java`.
