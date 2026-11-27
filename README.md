# JustPutGPS

English | [한국어](README.ko.md)

An Android app that logs your phone's location and writes it into JPGs from a camera without GPS, once you have exported them from Lightroom. Successor to RawGeoTag (v1.4).

## Why

- My compact camera (Panasonic TZ series) records the capture time but not the location
- The old way: record a GPX with Geo Tracker, then write the location into the RW2 files with RawGeoTag. Two apps, files to move around, and noticeable battery drain
- Now one phone app does both the logging and the tagging, and writes straight into the finished JPGs

## Workflow

1. Turn on the "Location log" quick settings tile when you go out
2. Edit in Lightroom on the tablet and export JPGs
3. Send them from the tablet to the phone with Quick Share
4. On the phone, share the photos to "Add location with JustPutGPS", or tap "Process folder" in the app (Pixel saves Quick Share files to `Download/Quick Share`)

## Logging modes

| Mode | Source | Interval | Accuracy | Battery |
|---|---|---|---|---|
| Balanced (default) | Fused, mostly Wi-Fi and cell towers | checked every 3 min, stored after moving 50 m or every 10 min | about 100 m | low |
| GPS (optional) | Fused, with GPS | checked every 30 s, stored after moving 15 m or every 10 min | a few meters | high |

- While you stay in one place a point is still stored every 10 minutes, so photos taken there hours later match the right place. This costs no extra battery: the system computes a fix every interval either way
- Fixes are collected on the chip and delivered in batches (15 min in balanced mode, 5 min in GPS mode), so the CPU can sleep in between
- Each fix also stores the phone's time zone at that moment, so photos taken abroad are matched in the right time zone
- Uses the platform `LocationManager.FUSED_PROVIDER` without Google Play services (Android 12 or later)
- The UI follows the phone's language: Korean when the phone is set to Korean, English otherwise

## Matching

- Capture time: EXIF `DateTimeOriginal`. Uses `OffsetTimeOriginal` when present, otherwise the phone's time zone recorded around that time
- When the points before and after are both within the max gap (30 min by default), the position is interpolated by time
- When the points before and after are within 300 m of each other, the photo counts as "stayed" and is tagged for gaps of up to 12 hours (covers gaps such as the phone being off or logging restarting)
- When only one side is within the max gap, the nearer point is used
- Photos that already have a location are skipped (optionally overwritten)
- Time offset (minutes): add it by hand when the camera's time zone setting was wrong

## Writing photos

- Process folder: edits the JPGs in the chosen folder (e.g. `Download/Quick Share`) in place. Subfolders are not scanned
- Share to the app: tries to edit in place first; if the sharing app gives no write access, saves a tagged copy to `Pictures/JustPutGPS`
- Only the EXIF is rewritten. The image is not re-encoded, and Lightroom's XMP metadata is kept
- Tags written: `GPSVersionID`, `GPSLatitude(Ref)`, `GPSLongitude(Ref)`, `GPSDateStamp`, `GPSTimeStamp`

## Permissions

| Permission | Used for |
|---|---|
| Precise location | Logging. With approximate location only, positions can be off by several km |
| Location "Allow all the time" (optional) | Starting logging from the tile alone, and resuming logging that was on after a reboot or an app update. It is only a permission; logging still runs only when you turn it on |
| Notifications | The ongoing notification while logging (foreground service), and the update notice |
| Internet, network state | The daily update check: one request to api.github.com for the latest release (can be turned off) |

## Keeping records

- Retention: 3 months, 1 year (default) or forever. Older records are deleted once a day
- Shortening the period deletes older records right away; if there are any, the app shows how many and asks first
- "Delete all records" offers a GPX export in its confirmation dialog
- Size: about 50 bytes per point, roughly 2-10 MB per year in balanced mode
- Imported GPX points are deleted too once they pass the retention period
- App data is excluded from Google backup (`allowBackup=false`)
- Recorded locations and photos never leave the phone. The only network request is the daily update check (one request for the latest release; can be turned off in the app)

## Build

- Built with the JDK and Android SDK tools, without Gradle, the same way as PocketSpot
- Tool locations: `JAVA_HOME`, `ANDROID_HOME`, or `../android-build-tools`

```sh
./build.sh            # build/JustPutGPS.apk
./build.sh install    # build, then adb install
```

- The first build creates `keys/release.jks` (kept out of git). Updates must be signed with the same key

## Structure

| File | Role |
|---|---|
| `LocationService` | Foreground service that logs the location, with per-mode request settings |
| `LoggingTile` | Quick settings tile |
| `TrackDb` | SQLite store of points (keyed by UTC time, duplicates ignored) |
| `Matcher` | Finds the position for a time (interpolated, stayed, nearest) |
| `Tagger` | Reads and writes EXIF, processes folders, saves copies |
| `Gpx` | GPX export and import |
| `ResumeReceiver` | Resumes logging after a reboot or update (only with "Allow all the time") |
| `MainActivity` | The single screen (views built in code) |

## Status

- Checked on a Pixel 9 Pro (Android 17, SDK 37): starting balanced logging, saving the first fix right after start, tagging shared JPGs in place, skipping photos from times with no record, tagging JPGs exported from Lightroom for Android (uses `OffsetTimeOriginal`, keeps XMP), logging switching off after an update without "Allow all the time"
- Not checked yet: the tile, switching to GPS mode, folder processing, the retention and delete-all screens, automatic resume after a reboot or update with "Allow all the time", battery use over a full day
- Ideas: watch the Quick Share folder and tag new JPGs automatically with a notification; preview matches on a map and in a list
