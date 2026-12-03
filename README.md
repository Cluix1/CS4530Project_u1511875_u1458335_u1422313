# CS4530 Drawing App

- Ryan Hoo - u1511875
- Connor Kolodziej - u1458335
- Luke Stansbury - u1422313

Android drawing app with local storage, image analysis, cloud backup, and sharing.

## Setup

Open `Drawing_App` in Android Studio and sync Gradle.

For cloud features, use the Firebase project matching
`Drawing_App/app/google-services.json` (package `com.example.drawing_app`):

1. Enable **Authentication > Email/Password**.
2. Create the default Firestore database and a Storage bucket.
3. Publish `firestore.rules` in **Firestore Database > Rules**.
4. Publish `storage.rules` in **Storage > Rules**. Approve Firestore access if prompted.

Storage requires a Blaze billing plan. If the Android configuration has no Storage
bucket, download a fresh `google-services.json` and replace the existing file.

For image analysis, enable the Google Cloud Vision API and add its API key to the
git-ignored `Drawing_App/local.properties`:

```properties
CLOUD_VISION_API_KEY=your-key-here
```

The `CLOUD_VISION_API_KEY` environment variable is also supported. Sync and rebuild
after configuring the key.

## Cloud features

Sign in, open a drawing, then choose **Save > Save to Cloud**. Each cloud save creates
a new snapshot. **Cloud Gallery** shows **My Cloud Images**, **Shared by Me**, and
**Shared with Me**. Share by the recipient's account email; remove a recipient's
access using **Unshare** under **Shared by Me**.

**Open in Canvas** imports a cloud image for editing as a new drawing. Unsharing
removes access through the app but cannot remove saved copies or revoke previously
copied Storage download URLs.

## Tests

From `Drawing_App` (use `.\gradlew.bat` on Windows):

```sh
./gradlew testDebugUnitTest assembleDebug
./gradlew connectedDebugAndroidTest
```

Connected tests require a running Android emulator or device. Image analysis tests
use mocked network responses and do not require an API key.

For Firestore and Storage rule tests, use Node.js 22+ and Java 21+, then run from
`firebase-tests`:

```sh
npm ci
npm test
```

Rule tests use a local demo project. Before submitting, run `./gradlew clean` from
`Drawing_App`.
