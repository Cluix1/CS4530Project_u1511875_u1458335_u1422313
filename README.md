# CS4530Project_u1511875_u1458335_u1422313

Ryan Hoo - u1511875
Connor Kolodziej - u1458335
Luke Stansbury - u1422313

## Email/password accounts

Use the team's Firebase Android configuration at `Drawing_App/app/google-services.json`
(package `com.example.drawing_app`). Enable **Security > Authentication > Sign-in method >
Email/Password** in that same Firebase project, then sync Gradle and run the app.

The gallery's account panel offers **New here? Create account**. Enter an email and a
password of at least six characters (or the stronger policy configured in the console),
then select **Sign Up**. Account creation signs you in. The panel displays your email
and **Sign Out**; Firebase restores the session when the app restarts. Use **Sign In**
for an existing account. Check registered accounts under **Authentication > Users**.

An email typed into a sample Firestore document does not create an Authentication
account. Local drawings remain available while signed out. Cloud galleries, uploads,
sharing, and database/storage security rules still need to be implemented.

`AuthRepository` handles Firebase operations; `AuthViewModel` exposes account, loading,
and error state to `AccountPanel`. Passwords stay in memory only and are not saved in
instance state. Unit tests use a fake repository and do not create live accounts.

## Google Cloud Vision API setup

Images imported from the gallery's **Import Image** button (or opened with a tile's **Analyze** button) are sent to the
Google Cloud Vision API for object localization, labels, text detection and face detection.

1. In the Google Cloud console, create or pick a project, link a billing account (required even for the free tier;
   the first 1,000 units per feature each month are free), and enable the **Cloud Vision API**.
2. Under **APIs & Services > Credentials**, create an API key. Restricting it to the Cloud Vision API is recommended.
3. Add it to `Drawing_App/local.properties` (this file is git-ignored, so the key is never committed):
   ```
   CLOUD_VISION_API_KEY=your-key-here
   ```
   You can also set a `CLOUD_VISION_API_KEY` environment variable instead.
4. Sync Gradle and rebuild. The key is read into `BuildConfig` at build time.

## Tests

Run these commands from `Drawing_App` (use `gradlew.bat` on Windows):

```
./gradlew testDebugUnitTest
./gradlew connectedDebugAndroidTest
./gradlew clean
```

The connected tests need a running Android emulator or a connected device.

- `CloudVisionApiTest`: request headers and image data, object/face/text parsing, bounding boxes, confidence scores, empty results, bad responses, HTTP errors, network failures, and cancellation.
- `VisionRepositoryTest`: real bitmap uploads, resizing, white backgrounds, cached results, refresh, and retry after failure.
- `AnalysisScreenTest`: loading, displayed results and bounding boxes, object selection, no detections, errors, retry, and missing drawings.
- `ImageAnalysisFlowTest`: both import buttons automatically analyze an image, return to the gallery, and allow editing/saving the imported drawing. Also checks cancelled selection and invalid images.
- The drawing ViewModel, toolbar, storage, and save/share tests cover the earlier phases.

The AI tests use Ktor's mock engine with the real app code, so they do not need an API key or make paid requests.
Before submitting, also try importing a photo with a configured Cloud Vision API key to check the live service.
