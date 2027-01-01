# FlipCharm (v8.0)

Standalone Pocket AI Companion & 60fps OLED Cover Launcher for Samsung Galaxy Z Flip 3 / Flip 5 / Flip 6.

## Features (v8.0)
- **60fps Borderless OLED Characters (6종)**: 몽글이, 네온 봇, 우주 냥이, 시바 멍이, 모찌 유령, 픽셀 펫 + 6종 터치 제스처
- **3 Voice AI Engines**: Gemini Live (실시간 양방향 네이티브 오디오 + 감정 억양 + 세션 유지 + 에코 차단), Gemini 무료 하이브리드, Groq 초고속 + 실시간 Google 검색
- **Hardware Controls**: `"하이 빅스비 / 헤이 구글"` DSP 가로채기 (배터리 0%), `볼륨↑` PTT, `볼륨↓` 연속 실시간 통화, 데스크 슬림 마이크 바, `"바이바이 / 뿅"` 자동 종료, 20초 무응답 절전
- **Companion Tools**: 음성 순정 알람 · 1초 카운트다운 타이머 · 캘린더 연동 스마트 AI 모닝콜 · 카톡/문자 읽기 & 무루팅 음성 답장(`RemoteInput`) · 장기 기억 & 음성 메모장 · 음악 댄스 & 음성 제어 · 충전/흔들기/뒤집기 센서 리액션 · 친밀도 레벨 & 5종 OLED 액세서리

## MacBook Quick Start
1. Install ADB & JDK 17 (if not installed):
   ```bash
   brew install android-platform-tools openjdk@17
   ```
2. Create `local.properties` in the project root pointing to your Android SDK:
   ```properties
   sdk.dir=/Users/<YOUR_MAC_USERNAME>/Library/Android/sdk
   ```
3. Build & install onto your Galaxy Z Flip via USB:
   ```bash
   ./gradlew assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   adb shell pm grant com.dyahn.flipcover android.permission.RECORD_AUDIO
   adb shell pm grant com.dyahn.flipcover android.permission.CAMERA
   adb shell pm grant com.dyahn.flipcover android.permission.READ_CALENDAR
   adb shell cmd notification allow_listener com.dyahn.flipcover/com.dyahn.flipcover.CharmNotificationService
   ```
