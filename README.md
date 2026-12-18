# 행위 로거 (app-action-logger)

지정한 앱(기본: **실행되는 모든 앱**) 안에서의 화면 전환(`window_change`)과 버튼·항목 클릭(`click`) 동선을
접근성 서비스(AccessibilityService)로 기록해 로컬 큐(`filesDir/queue.jsonl`)에 쌓고,
Cloudflare Worker 의 `POST /ingest` 로 전송하는 초경량 안드로이드 앱입니다.

- Kotlin, ViewBinding + Material3 XML UI
- `minSdk 26`, `targetSdk 34`, `compileSdk 34`
- 외부 라이브러리 최소화: `androidx.work`(WorkManager), `HttpURLConnection`(전송), Material3/RecyclerView

## 동작 요약

1. **접근성 서비스** (`ActionLoggerService.kt`)
   - `TYPE_WINDOW_STATE_CHANGED` → `event = "window_change"`, `TYPE_VIEW_CLICKED` → `event = "click"`.
   - **기본 동작은 전체 앱 기록**: 제외 목록(블랙리스트, SharedPreferences `excluded_packages`)이 비어 있으면 접근성 서비스만 켜는 즉시 모든 앱이 기록됩니다.
   - 제외 목록에 들어 있는 패키지만 건너뜁니다. (앱 화면의 "제외할 앱 선택"에서 체크)
   - 자기 자신(`com.bumilife.actionlogger`)은 항상 기록하지 않습니다.
   - **개인정보 보호**: `source?.isPassword == true` 인 노드는 텍스트를 절대 수집하지 않고 `"[PASSWORD]"` 로만 기록합니다. (클릭 텍스트·contentDescription 모두 수집 안 함)
   - 같은 창에 대해 250ms 안에 반복되는 `window_change` 는 중복으로 보고 버립니다.
   - 앱 라벨은 `PackageManager.getApplicationLabel` 결과를 캐시합니다.

2. **로컬 큐** (`QueueStore.kt`)
   - `filesDir/queue.jsonl` 에 한 줄에 하나의 JSON으로 append (단일 락으로 동기화).
   - 2MB를 넘으면 오래된 줄부터 정리해 최신 약 75%만 남깁니다.

3. **전송** (`LogUploader.kt`, `UploadWorker.kt`)
   - `POST <workerUrl>/ingest` (workerUrl 끝에 `/ingest` 가 이미 붙어 있으면 그대로 사용)
   - 헤더: `Authorization: Bearer <token>`, `Content-Type: application/json`
   - 본문: `{"events": [ { ... }, ... ]}` (200건씩 배치, 실행마다 최대 50배치)
   - **HTTP 2xx 성공일 때만** 전송한 줄을 큐에서 제거합니다.
   - WorkManager 주기 작업: 네트워크 연결 시 15분마다 자동 전송 (`action_logger_upload`)
   - 앱 화면의 **지금 전송** 버튼으로 즉시 전송하고 결과(성공 건수/HTTP 코드)를 표시합니다.

4. **이벤트 JSON 형식**

   ```json
   {
     "ts": 1766120000123,
     "pkg": "com.example.app",
     "app": "예시 앱",
     "event": "click",
     "screen": "com.example.app.MainActivity",
     "target": "com.example.app:id/btn_pay",
     "text": "결제하기",
     "extra": { "className": "android.widget.Button" }
   }
   ```

   - `ts`: epoch ms
   - `event`: `"window_change"` | `"click"`
   - `screen`: 현재 액티비티/윈도우 클래스명 (마지막 `window_change` 기준)
   - `target`: `viewIdResourceName` 우선, 없으면 클릭된 뷰의 `className` (window_change 는 윈도우 className)
   - `text`: 클릭된 텍스트 또는 contentDescription, 최대 100자. 비밀번호 칸은 `"[PASSWORD]"`
   - `extra`: `className`, 비밀번호 칸이면 `password: true`

5. **MainActivity UI**
   - ① 접근성 서비스 켜짐/꺼짐 상태 + **접근성 설정 열기** 버튼
   - ② Worker URL·Bearer Token 입력/저장 + **지금 전송** 버튼(결과 토스트·상태 표시)
   - ③ **수집 일시정지** 스위치 + 대기 중인 로그 수(2.5초마다 갱신)
   - ④ **제외할 앱 선택** — 런처 앱 목록을 검색/체크. 체크한 앱만 기록에서 빠짐. "시스템 UI(`com.android.systemui`) 제외" 체크박스 제공
   - 앱 목록은 `Intent(ACTION_MAIN).addCategory(CATEGORY_LAUNCHER)` 로 조회하며,
     Android 11+ 패키지 가시성은 Manifest 의 `<queries>` 선언만으로 동작합니다. (`QUERY_ALL_PACKAGES` 미사용)

## 폴더 구조

```
projects/app-action-logger/
├── .github/workflows/build-apk.yml     # 이 폴더가 저장소 루트일 때의 APK 빌드 워크플로
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties
├── gradlew / gradlew.bat
├── gradle/wrapper/gradle-wrapper.properties (+ gradle-wrapper.jar)
└── app/
    ├── build.gradle.kts
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/bumilife/actionlogger/
        │   ├── ActionLoggerService.kt
        │   ├── QueueStore.kt
        │   ├── LogUploader.kt
        │   ├── UploadWorker.kt
        │   ├── Prefs.kt
        │   ├── AppListAdapter.kt
        │   └── MainActivity.kt
        └── res/
            ├── layout/activity_main.xml, item_app.xml
            ├── values/strings.xml, colors.xml, themes.xml
            ├── values-night/themes.xml
            ├── xml/accessibility_service_config.xml
            ├── drawable/ic_launcher_foreground.xml
            └── mipmap-anydpi-v26/ic_launcher.xml, ic_launcher_round.xml
```

저장소 루트용 워크플로 사본도 워크스페이스 `.github/workflows/build-apk.yml` 에 두었습니다
(`working-directory: projects/app-action-logger` 로 빌드).
둘 중 실제 저장소 루트에 해당하는 하나만 있으면 되며, 저장소 루트 `.github/workflows` 만 GitHub가 읽으므로
어느 쪽을 푸시하든 동작합니다.

## 빌드 방법

### 1) GitHub Actions (로컬에 Java/Gradle 없음)

1. GitHub에 새 저장소를 만든 뒤 **이 폴더(`projects/app-action-logger/`)를 저장소 루트로** 푸시:
   ```bash
   cd projects/app-action-logger
   git init && git add . && git commit -m "Add app-action-logger"
   git branch -M main
   git remote add origin https://github.com/bumilife/app-action-logger.git
   git push -u origin main
   ```
   (워크스페이스 전체를 한 저장소로 푸시하는 경우에는 루트 `.github/workflows/build-apk.yml` 이 대신 동작합니다.)
2. Actions 탭에서 `Build Debug APK` 완료 후 Artifacts 의 **app-debug-apk** 를 내려받습니다. (안에 `app-debug.apk`)
3. `workflow_dispatch` 로 수동 실행도 가능합니다.

### 2) 로컬 빌드 (JDK 17 + Android SDK 34 가 있는 경우)

```bash
./gradlew assembleDebug
# 결과: app/build/outputs/apk/debug/app-debug.apk
```

### 3) 설치

```bash
adb install -r app-debug.apk
```
또는 APK를 폰으로 복사해 파일 관리자에서 설치(출처를 알 수 없는 앱 설치 허용) 후 실행합니다.

## 사용 순서

1. 앱 실행 → **① 접근성 설정 열기** → 설치된 앱 목록에서 **행위 로거** → 사용(켜짐)
2. **②** Worker URL(예: `https://tasker-app-tracker.<내-subdomain>.workers.dev`)과 Worker `AUTH_TOKEN` 입력 → **설정 저장**
3. (선택) **④ 제외할 앱 선택**에서 기록에서 뺄 앱 체크. 기본은 비어 있어 모든 앱이 기록됩니다.
4. **③ 수집 일시정지** 스위치로 필요할 때 기록 중지/재개, 대기 로그 수 확인
5. **지금 전송** 버튼 또는 15분 주기 자동 전송으로 Worker 로 올라간 기록을 `GET /logs` 로 확인

## Worker 연동 메모

- 요청 본문은 `{"events": [ ... ]}` 입니다. `projects/tasker-app-tracker/worker.js` 의 `parseIngestBody` 가
  `Array.isArray(parsed.events)` 를 처리하고 `normalizeEvent` 가 `ts, pkg, app, event, screen, target, text, extra` 를
  그대로 받으므로 추가 수정 없이 호환됩니다(2026-12-18 작성된 worker.js 기준 확인).
- 인증은 `Authorization: Bearer <AUTH_TOKEN>` 헤더입니다. 토큰이 틀리면 HTTP 401/403 이 오고,
  이때는 2xx 가 아니므로 큐를 비우지 않고 그대로 보관합니다.
