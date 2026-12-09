
SuperMemo Android (Lite)

A lightweight, local-first Android application inspired by SuperMemo, combining Incremental Reading workflows with modern spaced repetition algorithms (FSRS-6 and SM-2). Built entirely with Kotlin and Jetpack Compose, featuring zero external database dependencies and automated cloud builds via GitHub Actions.

✨ Features


1. Incremental Reading (渐进阅读)

• System Share Integration (ACTION_SEND): Share plain text directly from any browser, reader, or messaging app into SuperMemo Android to create a new reading topic.
• Extract & Cloze Workflow: Select any text passage inside the full-screen reader to instantly spawn a child Extract (Topic) or generate a Cloze Deletion (Item) flashcard with surrounding context.
• Automatic Progress Tracking: Automatically saves your exact scroll offset and reading progress percentage (0%–100%) as you read or switch away.
• Flexible Postponement: Defer articles by 1, 3, 7, or 30 days, or prioritize items (0–100) to control your daily learning queue.

2. Dual Spaced Repetition Engines

• FSRS-6 (Default): A deterministic Kotlin implementation of the Free Spaced Repetition Scheduler (based on py-fsrs v6.3.2 with 21 default weights). Tracks memory Stability and Difficulty, supports customizable Desired Retention (85%, 90%, 95%), and previews exact next intervals before rating.
• Classic SM-2: Supports the traditional 6-grade (0–5) SM-2 scheduling algorithm with a 10-minute relearning step for forgotten cards.
• Non-Destructive Switching: Switch between FSRS-6 and SM-2 at any time without corrupting past review logs or fabricating historical memory states.

3. Hierarchical Knowledge Tree & History

• Structured Organization: Organize materials into nested Folders, Topics (articles/extracts), and Items (Q&A / Cloze flashcards), paired with instant global search.
• Immutable Review Logs: Every review records a tamper-evident ReviewEvent containing pre/post schedule snapshots, FSRS memory states, elapsed time, and recall duration—preserved even if the original card is later edited or deleted.

4. Local-First Resilience & Data Integrity

• Atomic Persistence: Uses Android AtomicFile with explicit fd.sync() and read-back verification to prevent data corruption on unexpected shutdowns.
• SHA-256 Verified Backups: Export and restore complete knowledge bases as JSON files protected by SHA-256 checksums.
• Automatic Safety Snapshots: Automatically creates local safety backups prior to any schema migration or backup restoration.

🛠️ Tech Stack

• Language: Kotlin
• UI Toolkit: Jetpack Compose (Material 3)
• Storage: Local JSON with AtomicFile & SHA-256 validation (No third-party ORM/database bloat)
• CI/CD: GitHub Actions (ubuntu-latest, JDK 17, Gradle 8.7)

🚀 Building the APK (Zero Local Setup)

This repository is configured with GitHub Actions to compile the Android APK automatically in the cloud:
1. Fork or push changes to the main / master branch (or manually trigger the workflow under the Actions tab).
2. Wait ~2 minutes for the Build Android APK workflow to complete.
3. Scroll down to the Artifacts section of the completed workflow run and download SuperMemo-Debug-APK.
4. Unzip the archive and install app-debug.apk on your Android device (Android 8.0 / API 26+).

📂 Project Structure

显示安全码
下载 SVG 格式图表

📄 License

This project is open-source. The embedded FSRS-6 scheduling math is adapted from open-spaced-repetition/py-fsrs under the MIT License.
You can copy and paste this directly into a new README.md file in the root of your GitHub repository. Would you like me to also generate:
A LICENSE file (such as MIT License) to make the repository formally open-sourceGitHub Release automation in your build-apk.yml so compiled APKs are published directly under the repository's Releases page with version tags
