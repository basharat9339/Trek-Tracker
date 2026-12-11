# Trek Tracker

Offline trekking and route tracker for Android.
**Developed by Basharat Ahmad Hassan.**

- Records your route with GPS, even with the screen off (foreground service)
- Distance, time, pace, height climbed and descended (barometer + GPS), steps
- Map behind your track: Terrain, Satellite or Road, kept on the phone for offline use
- Save an area for offline before you go
- Waypoints: water, camp, danger, viewpoint
- Back to start: compass arrow along your own trail or in a straight line, sunset warning
- Trek history, elevation profile, GPX export and share
- Crash-safe: every point is saved the moment it is recorded

## Download

Latest APK: https://github.com/basharat9339/Trek-Tracker/releases/latest/download/TrekTracker.apk

## Build the APK on GitHub

1. Create a new repository named `Trek-Tracker`.
2. Upload ALL files of this folder, including the hidden `.github` folder
   (if your upload skips it, create `.github/workflows/build-apk.yml` with Add file > Create new file and paste the workflow text).
3. Open the Actions tab and wait for the green tick (about 3-5 minutes).
4. Download the APK from the Releases section (or from Artifacts in the Actions run).

Every new upload builds a new release. The app is always signed with the same key (`app/trek.keystore`),
so a new version installs over the old one and your saved treks stay.

## Map data

Terrain: © OpenStreetMap contributors, © OpenTopoMap (CC-BY-SA).
Satellite: © Esri, Maxar, Earthstar Geographics.
Road: © OpenStreetMap contributors.
These free map servers are fine for personal use. For publishing on the Play Store, use a map provider plan that allows it (for example MapTiler).

© 2026 Basharat Ahmad Hassan
