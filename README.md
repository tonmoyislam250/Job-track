<p align="center">
  <img src="app/src/main/ic_launcher-playstore.png" width="96" alt="Job tracking icon" />
</p>

<h1 align="center">Job tracking</h1>

<p align="center">
  An Android job monitor and home screen widget for tracking Bangladeshi <strong>Government</strong> (AllJobs Teletalk) and <strong>Private Sector</strong> (Bdjobs) recruitment circulars, post vacancies, and current-month deadlines — styled after the Cloudflare Dashboard (<code>dash.cloudflare.com</code>) in both Light and Dark themes.
</p>

<p align="center">
  <a href="https://github.com/tonmoyislam250/Job-track/releases/latest">
    <img src="https://img.shields.io/github/v/release/tonmoyislam250/Job-track?label=Latest%20Release&color=1D63ED" alt="Latest Release" />
  </a>
  <img src="https://img.shields.io/badge/Android-7.0%2B%20(API%2024%E2%80%9336)-F38020" alt="Android API 24-36" />
  <img src="https://img.shields.io/badge/Kotlin-AndroidX-1D63ED" alt="Kotlin AndroidX" />
</p>

---

## Features

- **Dual-Sector Listings (`Govt` / `Private`)**
  - **Government Jobs (`alljobs.teletalk.com.bd`)**: Paginates through all government organizations (`org-list`), fetches each organization's deadline and original PDF circular via its first job ID (`public-details`), and hydrates per-post vacancy counts and age limits on click.
  - **Private Sector (`bdjobs.com`)**: Fetches active private company job openings (`GetJobSearch`), groups openings by company with earliest deadline, vacancy counts, location, experience, and salary range, and links straight to the application page.
  - Switch instantly between **Govt** and **Private** via the header toggle beside **Job tracking**.

- **Current-Month Deadlines Home Screen Widget**
  - Scrollable home screen widget listing all organizations/companies whose deadlines fall in the **current month** (`Asia/Dhaka` timezone), sorted from **lowest days left to highest**.
  - Includes **Govt Jobs** and **Private Jobs** switcher tabs at the bottom of the widget, a manual refresh button, and 6-hour periodic background sync via **WorkManager**.
  - Tap any row in the widget to jump directly to that organization's posts and circular inside the app.

- **Lowest-Days-Left Sorting, Filtering & Search**
  - Organizations are sorted by remaining days ascending (`Today`, `1d left`, `2d left`, ...), with closed/undated entries placed after active ones.
  - Filter by **All Orgs**, **This Month**, or **Closing ≤5d**, and search by organization name, short code, Bengali title, or post title.

- **In-App PDF Circular Viewer & Auto-Download**
  - Opens Teletalk job circular PDFs inside the app using Android's `PdfRenderer` with page counter (`1 / N`) and smooth cached scrolling.
  - Automatically downloads a copy to `Downloads/CFGovtJobs/` on first open and includes a floating **Share** button in the bottom-left corner.

- **Hold-to-Copy**
  - Long-press an organization name (list row or detail sheet), the **Apply Portal** button (copies portal URL), or any post row (copies post title) to copy to clipboard.

- **Light & Dark Theme (`dash.cloudflare.com` Style)**
  - Clean white/cool-gray Light mode and true `#000000` / `#121212` Dark mode with `#1D63ED` primary actions and `#F38020` cloud indicators, toggleable from the top bar or **Settings → Appearance** (`System` / `Light` / `Dark`).

- **In-App Auto-Updater**
  - Checks GitHub Releases on startup and manually via **Settings → Check for Updates**, downloads the signed APK with live progress, installs via Android `PackageInstaller`, and deletes the temporary downloaded APK immediately afterward.

---

## Screenshots

| Govt Jobs (Dark) | Govt Jobs (Light) | Private Sector |
| :---: | :---: | :---: |
| <img src="docs/screenshots/home-govt.png" width="250" alt="Govt Jobs Dark Mode" /> | <img src="docs/screenshots/home-light.png" width="250" alt="Govt Jobs Light Mode" /> | <img src="docs/screenshots/home-private.png" width="250" alt="Private Sector Listings" /> |

| Posts & Vacancies Sheet | In-App PDF Viewer & Share | Settings & Auto-Updater |
| :---: | :---: | :---: |
| <img src="docs/screenshots/org-details.png" width="250" alt="Organization Posts and Vacancies" /> | <img src="docs/screenshots/pdf-viewer.png" width="250" alt="In-App PDF Circular Viewer" /> | <img src="docs/screenshots/settings.png" width="250" alt="Settings Screen" /> |

---

## Tech Stack

- **Language & Build**: Kotlin, Android Gradle Plugin 9.1.1, ViewBinding, Core Library Desugaring (`java.time` on API 24+)
- **Networking**: OkHttp 4.12 + Kotlin Coroutines
- **Background & Widget**: Android `AppWidgetProvider` + `RemoteViewsService`, WorkManager (`CoroutineWorker`)
- **PDF Rendering**: Native `android.graphics.pdf.PdfRenderer` + `MediaStore.Downloads` + `FileProvider`

---

## Building Locally

```powershell
# Run unit tests
.\gradlew.bat testDebugUnitTest

# Build debug APK
.\gradlew.bat assembleDebug

# Build signed release APK (requires keystore.properties + release-key.jks)
.\gradlew.bat assembleRelease
```

### Automated GitHub Releases

Every push to `main` runs [.github/workflows/release.yml](.github/workflows/release.yml) to execute unit tests, increment `APP_VERSION_CODE` and `APP_VERSION_NAME`, sign `app-release.apk` using repository secrets (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`), and publish a GitHub Release consumable by the in-app updater.
