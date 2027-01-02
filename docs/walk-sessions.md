# Walk sessions and visits

## Existing architecture

The Android Java 17 app (minimum API 31) uses one sticky foreground location service, a persistent notification and a user preference. WalkControls requests location and optional physical activity permissions. Google Play Services delivers walking, bicycle and vehicle transitions to MotionReceiver. Android LocationManager uses fused location or GPS. No separate sensor polling or geofence service is required. DayLog appends observations to local CSV files. Movement and PlaceRules use locally saved places and corrections. There is no existing address lookup service.

Before this change the recorder requested high accuracy both at rest (45 seconds) and in motion (12 seconds). WalkCandidate was held only in RAM. A two-minute timer near the origin, a three-minute known destination, a fixed reconnect radius as small as 75 m, transport outliers and service destruction could all end a walk. Later history grouping cannot recover an unqualified discarded leg. TrackStore encodes completed recordings as signed delta varints in .walk2 files and groups immutable files for display. Calendar export and history refer to filenames. RecordedWalkExport creates a USB ZIP. LifeTimelineSync uses scheduled HTTPS transfers with a SQLite receipt cache, not a walk database.

## Design constraints

Keep historical files and IDs unchanged. Isolate active state from history and only publish a qualified route once. A crash between publishing a route and clearing the checkpoint must be safe to replay. Ancillary stops must be both session-specific and tied to the exact route bytes. Preserve legacy ZIP readers, grouping, and calendar export. Never send live locations to a geocoder. Use observation times rather than callback delivery times.

## Detection and tuning

WalkSession.Policy.DEFAULT holds the time thresholds in milliseconds, distance thresholds in meters and speed limit in m/s. Tune them in source. The policy constructor permits independent tuning and withGrace adjusts the observed break limits together. The original qualification minimums remain in WalkCandidate.

* IDLE retains a starting point. Two plausible displacements, each exceeding both the movement floor and an accuracy-dependent margin, establish a session. A walking transition can support slow movement. Activity transitions provide categorical evidence without a numeric confidence score.
* WALKING adds timed points to the same candidate. A walking exit, disabled provider or 90 seconds without progress changes it to PAUSED. Inaccurate, stale and implausibly fast observations cannot add route points. A pause preserves the existing recording ID.
* RESUMING checks a second displaced fix before extending the route. An isolated jump cannot close or resume the session. Gaps retain elapsed time for playback. Confirmed pauses do not add their entire duration to the movement qualification threshold. Missing sections have unknown geometry and the route viewer may connect their endpoints.
* FINALIZING follows confirmed transport, an explicit stop or sustained inactivity. Default grace periods are 90 minutes at a destination or near the origin and 120 minutes at other stops. Without reliable evidence of a stop, allow up to four hours. Driving without activity recognition needs repeated fast readings and net displacement. Android vehicle and cycling hints need elapsed time and displacement too. These heuristics favor continuity. Independent outings with short breaks can be grouped, and breaks exceeding the configured limits can end a walk.

VisitTracker uses at least three reliable observations over three minutes inside a fixed 20 m cluster with a bounded accuracy allowance. A 12 m exit margin and a second outside observation filter jitter. Arrival and departure are the first and last observed times in the cluster. A new stop after leaving the cluster creates a separate entry even at the same place. Accuracy is the best observed horizontal accuracy. Saved place names and activity descriptions come from a cached local rule list refreshed on edits. Unknown locations display coordinates. There is no network reverse geocoding or address service.

## Power and recovery

The existing single foreground service requests 12-second precise fixes during movement or a short acquisition probe. Idle and paused sessions request balanced 45-second fixes with up to 90 seconds of batching. A walking transition or evidence of displacement promotes precision. Coarse fixes can trigger a bounded 75-second probe with a cooldown. Providers can ignore batching, and GPS-only hardware may save less power. Slower sampling can delay detection and shorten the observed stop. The timer uses the existing handler without exact alarms or wake locks. A suspended device may process deadlines only after waking.

Accepted movement, state changes and periodic paused updates are checkpointed in private storage as active-walk-v1. Checksums and atomic replacement protect the last complete checkpoint. Process death can lose observations since the last checkpoint. The sticky service restores when Android allows it to restart. Opening the app rechecks the existing tracking preference and permissions. Force-stop, missing permission and system background restrictions can delay recovery. Explicitly disabling detection ends a qualifying walk. A damaged checkpoint blocks automatic recording rather than being overwritten.

## Storage, backup and rollback

Each completed recording keeps its existing .walk2 encoding. An optional adjacent .walk2.visits file uses Java DataOutput big-endian fields. Its version marker is 0x56535401, followed by the UTF recording filename, the 32-byte route SHA-256, a visit count and chronological entries. Each entry contains two epoch millisecond longs, two signed E5 coordinate ints, float accuracy in meters and two UTF labels. The final SHA-256 covers all preceding bytes. The recording filename is the session ID. Duration is derived from the timestamps. A grouped outing reads visits from each original part.

A synced temporary file is linked into place without replacing an existing file. Attachments are published before routes. Replaying a finalizing checkpoint with the same bytes is safe. Unfinished routes remain local. The USB recording ZIP includes the attachments. The companion desktop receiver advertises visits support, accepts uploads and includes attachments in the existing desktop ZIP. Route details can read matching visits from the desktop mirror after restore. A missing attachment leaves an ordinary walk. A mismatched attachment produces a warning. Older receivers continue to sync routes and will receive attachments after upgrade.

No database, permission or historical recording migration is needed. Deploy the companion receiver for network backup. For rollback, finish the active walk and retain the complete backup including visits before reverting. Older builds can read the original recordings but ignore visits and cannot resume the new checkpoint. Preserve app data and avoid replacing a newer backup with an older export. The new files contain sensitive location information.
