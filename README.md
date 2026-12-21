# CardPicker

An on-device AI credit card optimizer for Android (built for Pixel devices) that recommends the best credit card at checkout based on your current physical store or restaurant.

## Features

- **On-Device AI Reasoning (Gemini Nano):** Uses Android's ML Kit GenAI Prompt API (`com.google.mlkit:genai-prompt`) with `@Generable` structured output to evaluate your cards and perks locally—zero cloud LLM calls.
- **Automatic Google Wallet Detection:** Optional `AccessibilityService` detects when Google Wallet opens and triggers either:
  - **Overlay Mode:** A translucent Material 3 bottom-sheet (`ModalBottomSheet`) that slides down to dismiss.
  - **Notification Mode:** A high-priority notification showing which card to use and why, automatically cleared when you leave Google Wallet.
  - **Both:** Overlay at checkout plus a notification while Wallet remains open.
- **Quick Settings Tile & App Shortcut:** Launch the card recommendation overlay anytime from the **Pick Card** Quick Settings tile or home-screen shortcut.
- **Location & Mall Disambiguation:** Uses Fused Location (`PRIORITY_HIGH_ACCURACY`) and nearby venue lookup (`45m` radius). When inside a mall or dense plaza, presents a compact store picker so you can tap the exact merchant.
- **My Cards & Statement Credit Tracking:** Toggle the cards you own and mark periodic statement credits (e.g., quarterly Resy or lululemon credits) as claimed so the optimizer never recommends an exhausted perk.
- **Recommendation History:** Records every invocation (trigger source, detected merchant, recommended card, reason, and timestamp) locally in Room.
- **Offline-First Benefits Database & Background Sync:** Bundles card rules locally in Room (`card_rules` separated from local-only `user_card_state`) and supports 7-day `WorkManager` conditional `ETag` (`If-None-Match`) sync.

## Architecture

- **UI:** Jetpack Compose + Material 3 (dynamic system theming)
- **On-Device AI:** ML Kit GenAI Prompt API + KSP `@Generable` schema compiler
- **Persistence:** Room Database + Preferences DataStore
- **Background Work:** AndroidX WorkManager
- **Location & Venues:** Google Play Services Location + Places API (New)

## Setup

1. Clone the repository.
2. Add your Google Places API key (restricted to Android `com.cardpicker.app` + **Places API (New)**) to `local.properties`:
   ```properties
   PLACES_API_KEY=your_android_restricted_key
   ```
3. Build and install the debug APK:
   ```bash
   ./gradlew assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
