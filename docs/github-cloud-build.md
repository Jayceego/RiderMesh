# Build the Android prototype online using GitHub Actions

Windows is your primary computer. Android Studio, Java and Android SDK are **not required on Windows** for this cloud build.

1. Sign in at https://github.com/new, create a **private** repository named RiderMesh in your personal account, and initialize it with a README so it has a main branch.
2. Add the project files at the repository root (android/, ios/, shared/, docs/, tests/, README.md, .gitignore and .github/workflows/android-build.yml). Do not upload the outer zip as one file. If using the GitHub web editor, create the workflow explicitly at the path above; hidden folders may not appear in a folder upload. You can use GitHub Desktop to copy all files into a cloned repository instead.
3. Navigate to Actions > Build RiderMesh Android APK. A push to main containing the workflow should trigger it. You can also select Run workflow, on main. A private repo's included Actions quota depends on your plan. Review Settings > Billing and keep any spending limit in place.
4. When the workflow succeeds, open its run page and download the RiderMesh-Android-debug artifact. Unzip the downloaded artifact to obtain app-debug.apk.
5. Transfer that APK to your Samsung phone, open it, allow installation from the trusted source if Android prompts for it, and follow the installation dialog. You do not need to enable USB debugging for this route. Revoke the install-from-this-source permission afterward if desired.
6. Use a second Android phone to test (a separately built and provisioned iOS app is not included). Follow docs/physical-test-plan.md.

Each update to matching files on main triggers a new debug build. GitHub Actions builds a debug-signed, sideloadable APK; this is for testing, not Play Store release. Debug keys may vary between runner instances, so if updating fails due to a signature mismatch, uninstall the previous test installation first (this deletes its local app data). For production we will set up a persistent signing process with secure key storage.

The initial cloud workflow has been configured but has not run on GitHub. Any first-build errors should be resolved from the Actions logs before a hardware trial. No APK is bundled in this source archive.

References:
- https://docs.github.com/en/actions/tutorials/build-and-test-code/java-with-gradle
- https://github.com/actions/runner-images/blob/main/images/ubuntu/Ubuntu2404-Readme.md
- https://docs.github.com/en/actions/how-tos/manage-workflow-runs/download-workflow-artifacts
