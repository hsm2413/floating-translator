# 플로팅 번역 (Floating Translator)

다른 앱을 쓰는 중에도 화면의 외국어 글자를 읽어 **원래 글자가 있던 자리 그대로** 한국어 번역을 겹쳐 보여 주는 안드로이드 앱입니다.

- **제자리(In-Place) 번역**: 가운데 팝업 카드가 아니라, 화면 전체를 덮는 투명 오버레이에 번역문을 원문 좌표에 맞춰 그립니다. 사진·웹툰 속 글자도 원래 자리에서 번역됩니다.
- **뒤의 앱은 그대로 사용**: 오버레이는 터치를 받지 않아(`FLAG_NOT_TOUCHABLE`) 번역문이 떠 있는 상태에서도 스크롤·탭이 그대로 됩니다.
- **스크롤하면 잔상 없음**: 화면이 움직이면 떠 있던 번역문을 즉시 지우고, 멈춘 뒤(약 0.7초) 새 화면을 다시 번역합니다.
- **화면 공유(MediaProjection) 팝업 없음**: 접근성 서비스로 글자와 위치를 읽습니다. 이미지·웹툰처럼 노드가 없는 화면만 API 30+ 스크린샷 OCR로 보완합니다.
- **한국어·숫자는 그대로**: 이미 한국어인 UI와 숫자·기호는 번역하지 않아 원래 화면이 깔끔하게 유지됩니다.
- 글자 인식과 번역은 **모두 기기 안에서** 이루어집니다. 화면은 저장되지 않습니다.

---

## 1. 무엇이 들어 있나

| 화면 / 구성 | 설명 |
|---|---|
| 메인 화면 (`MainActivity`) | 권한 상태(다른 앱 위에 표시 / 접근성 서비스), 원본 언어 선택, 번역 모델 다운로드, 플로팅 띄우기·끄기 |
| 플로팅 컨트롤 (`overlay_floating_control.xml`) | 화면 위 필 형태 컨트롤. **번역 동그라미**(탭=즉시 번역, 끌기=이동·가장자리 스냅) + **실시간 켜짐/꺼짐 칩** + **눈 아이콘(번역문만 지우기)** + **× (플로팅 끄기)** |
| `TranslatorAccessibilityService` | 접근성 이벤트 → 디바운스 → 화면 글자·좌표 수집 → 번역 → 오버레이 그리기. 컨트롤·오버레이 창도 이 서비스가 직접 관리 |
| `overlay/TranslationOverlayView` | 화면 전체 투명 뷰. 블록의 `Rect` 위치에 반투명 둥근 박스 + 흰 번역문을 그리고, 번역문 길이에 맞춰 글자 크기를 줄여 박스 안에 맞춤 |
| `access/ScreenTextReader` | 접근성 트리에서 **글자 + `getBoundsInScreen` 좌표** 수집(리프 노드만, 내 앱·비밀번호·주소창·시스템 바 제외) |
| `access/ScreenBlock`, `ScreenBlockMerger` | 블록 모델과 병합 규칙: 같은 줄 합치기, 부모/자식·OCR 중복 제거, 겹침 비율 계산 — 안드로이드 API 없이 시험 가능한 순수 로직 |
| `access/ScreenTextFilter` | URL·추적 파라미터 판별, 기호/중복 토큰 정리, **한국어·숫자 블록 제외**, 같은 화면 판단(단어 겹침) — 순수 로직 |
| `ocr/TextRecognizerFactory` | ML Kit 문자 체계별 인식기 생성 + **줄 단위 `boundingBox` → 화면 좌표** 블록 변환 |
| `translation/TranslationEngine` | 번역 엔진 인터페이스. 기본 구현은 `MlKitTranslationEngine` |

지원 원본 언어(화면 글자 인식 기준): 영어, 일본어, 중국어(간체), 스페인어, 프랑스어, 독일어, 이탈리아어, 포르투갈어, 베트남어, 인도네시아어, 터키어, 네덜란드어, 폴란드어, 힌디어.
→ ML Kit 텍스트 인식이 지원하는 문자 체계(Latin / Japanese / Chinese / Korean / Devanagari)에 맞춘 목록입니다. 러시아어·태국어·아랍어처럼 ML Kit 인식기가 없는 언어는 목록에서 제외했습니다.

---

## 2. 준비물

- **Android Studio** (Ladybug 2024.2 이상 권장, AGP 8.7 / Gradle 8.9 기준)
- **JDK 17**
- 안드로이드 **8.0(API 26) 이상** 실제 기기 (화면 읽기는 API 26+, 스크린샷 OCR은 Android 11/API 30+)
- 첫 번역 모델 다운로드를 위한 네트워크 (언어당 약 30MB)

프로젝트 설정: `compileSdk = 35`, `targetSdk = 35`, `minSdk = 26`, Kotlin 2.0.21, AGP 8.7.3, ViewBinding + XML + Material 3.

---

## 3. 빌드하고 설치하기

### Android Studio에서

1. **File ▸ Open** → 이 폴더(`floating-translator`) 선택
2. Gradle Sync가 끝날 때까지 대기 (처음에는 ML Kit 라이브러리를 내려받느라 몇 분 걸립니다)
3. 폰을 USB로 연결하고 **USB 디버깅**을 켠 뒤 **Run ▶**

### 명령줄에서 (arm64 전용 · 기기에 바로 설치)

```bash
./gradlew :app:assembleDebug -Parm64Only=true
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

- APK 서명은 디버그 키(`~/.android/debug.keystore`)입니다. 이전 버전을 설치한 기기에는 **덮어쓰기 설치**가 됩니다(같은 키).
- APK 파일을 폰으로 옮겨 탭해도 설치할 수 있습니다(“출처를 알 수 없는 앱 설치” 허용).

---

## 4. 처음 실행했을 때 권한 허용 순서

앱 화면의 카드 순서대로 진행하면 됩니다. **화면 공유 동의 창은 나오지 않습니다.**

1. **다른 앱 위에 표시** — `설정 열기` → **허용**(“다른 앱 위에 표시 허용”) 켜고 뒤로
   - 번역문 오버레이와 플로팅 컨트롤을 화면 위에 띄우는 데 필요합니다.
2. **접근성 서비스** — `설정 열기` → 설치된 앱/다운로드한 서비스 목록에서 **플로팅 번역** 선택 → **사용** 켜기
   - 화면의 글자와 위치를 읽는 데 필요합니다. 켜면 시스템이 서비스를 유지하므로 알림이나 포그라운드 서비스가 필요 없습니다.
   - **Android 13 이상 + APK 직접 설치**라면 “제한된 설정”이 막혀 있을 수 있습니다. 이때는 설정 ▸ 앱 ▸ 플로팅 번역 ▸ 오른쪽 위 **⋮ ▸ 제한된 설정 허용**을 먼저 누른 뒤 다시 시도하세요.
3. **원본 언어** 선택 후, 필요하면 **모델 다운로드**를 눌러 미리 받아 둡니다. (건너뛰어도 첫 번역 때 자동으로 받습니다.)
4. **번역 버튼 띄우기** → 화면 오른쪽 가장자리에 컨트롤이 나타납니다. 접근성 서비스를 켠 순간에도 자동으로 나타납니다.

---

## 5. 사용 방법

- **번역 동그라미 탭** — 지금 화면 전체를 즉시 읽어, 글자마다 그 자리에 한국어 번역을 그립니다(이미지 속 글자는 스크린샷 OCR).
- **실시간 칩** — `실시간 켜짐`(초록)이면 화면이 바뀔 때마다 자동으로 번역합니다. 눌러서 `실시간 꺼짐`으로 바꾸면 동그라미를 탭할 때만 번역합니다.
- **눈 아이콘(번역문 지우기)** — 화면에 덮인 번역문만 지웁니다. 플로팅 컨트롤과 실시간 상태는 그대로이고, **같은 화면에서는 내용이 바뀔 때까지 다시 그리지 않습니다**. 원문을 다시 보고 싶을 때 누르세요.
- **× (컨트롤 오른쪽)** — 플로팅 컨트롤·번역문·실시간 번역을 모두 끕니다. 다시 띄우려면 앱에서 **번역 버튼 띄우기**.
- **위치 이동** — 동그라미를 끌면 컨트롤이 함께 움직이고, 손을 떼면 가까운 가장자리에 붙습니다.
- **스크롤·화면 전환** — 떠 있던 번역문이 즉시 지워지고, 움직임이 멈춘 뒤 새 화면을 다시 번역합니다(잔상이 남지 않음).
- 번역문은 터치를 통과하므로, 번역이 떠 있는 상태에서도 링크·버튼·스크롤을 그대로 쓸 수 있습니다.

---

## 6. 동작 방식

```
[스크롤 / 화면 전환]  (TYPE_VIEW_SCROLLED · TYPE_WINDOW_STATE_CHANGED)
   → 떠 있던 번역문 즉시 제거
   → 700ms 디바운스 (움직임이 멈춘 뒤) · 최소 900ms 간격
[내용 변경] (TYPE_WINDOW_CONTENT_CHANGED) → 700ms 디바운스 후 다시 읽기
   ↓
접근성 트리 순회로 글자 + 화면 좌표 수집 (ScreenTextReader)
   · 리프 텍스트 노드만(부모/자식 중복 방지), isVisibleToUser 만
   · 내 앱 패키지 · 비밀번호 입력란 · 브라우저 주소창(url_bar·omnibox 등) 제외
   · 상태바/내비게이션바 영역, 화면 밖, 화면 85% 이상 컨테이너 제외
   · 한 줄 조각들을 가로로 합쳐 "한 줄 블록"으로 (ScreenBlockMerger.toLines)
   ↓
노드 글자가 부족하면(40자 미만) 또는 동그라미를 직접 누르면:
   · 내 오버레이·컨트롤을 0.16초 숨기고 AccessibilityService.takeScreenshot (API 30+)
   · ML Kit Text Recognition → 줄별 boundingBox + 텍스트
   · 노드 블록과 겹치는 OCR 줄은 버리고, 노드가 없는 이미지 글자만 보완 (4초 스로틀)
   ↓
이미 한국어이거나 숫자·기호뿐인 블록 제외 (ScreenTextFilter.isTranslatable)
   ↓
ML Kit Translate 블록별 번역 (source → ko) · 같은 문구는 캐시에서 즉시
   → 번역이 끝난 블록부터 바로 화면에 표시 (전체 완료를 기다리지 않음)
   ↓
TranslationOverlayView: 각 블록의 원래 Rect 위에 반투명 둥근 박스 + 번역문
```

구현 포인트:

- **화면 공유 없음**: `MediaProjection`, `FOREGROUND_SERVICE*` 권한과 서비스가 모두 없습니다. 매번 뜨던 화면 공유 동의 팝업이 사라집니다.
- **좌표계 정합**: 접근성 `getBoundsInScreen()`과 스크린샷 `boundingBox`는 모두 **물리 화면 (0,0) 기준**입니다. 오버레이 창은 `MATCH_PARENT` + `FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS`, API 30+에서 `setFitInsetsTypes(0)`, 컷아웃 모드 `ALWAYS`(API 30+) / `SHORT_EDGES`(API 28+)로 화면 전체를 덮습니다. 그래서 상태바 높이만큼 밀리지 않고 원문 글자 위에 정확히 겹칩니다. 혹시 창이 (0,0)에 붙지 않는 기기에서는 `getLocationOnScreen()`만큼 캔버스를 되돌려 보정합니다.
- **터치 통과**: 오버레이는 `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`(터치·포커스 모두 통과), 접근성 트리에서도 제외(`IMPORTANT_FOR_ACCESSIBILITY_NO`). 플로팅 컨트롤만 터치를 받습니다.
- **가독성**: 배경 `#D9181A20`(어두운 반투명) + 흰 글자 + 얇은 테두리. 번역문은 박스 폭·높이에 맞춰 글자 크기를 자동으로 줄이고(최소 약 7.5sp), 그래도 넘치면 말줄임.
- **실시간 부하 제어**: 디바운스 700ms + 최소 900ms 간격 + 동일 화면 서명 스킵 + 번역 캐시(400개) + 스크린샷 OCR 4초 스로틀. 내 앱·시스템 UI·키보드 이벤트는 무시합니다.
- **화면 하나의 번역 상한**: 한 번에 최대 90블록(읽기 순서). 목록이 아주 긴 화면은 위에서부터 번역합니다.
- **종료**: `onUnbind`/`onDestroy`에서 두 창 제거, 인식기·번역 엔진 해제.

---

## 7. 번역 엔진 교체하기 (OpenAI / Gemini / DeepL 등)

`app/src/main/java/com/hsm/floatingtranslator/translation/TranslationEngine.kt`

```kotlin
interface TranslationEngine : AutoCloseable {
    suspend fun isModelDownloaded(sourceLanguage: String, targetLanguage: String = "ko"): Boolean
    suspend fun downloadModel(sourceLanguage: String, targetLanguage: String = "ko"): Result<Unit>
    suspend fun translate(text: String, sourceLanguage: String, targetLanguage: String = "ko"): Result<String>
    override fun close() = Unit
}
```

`TranslationEngines.installFactory { context -> OpenAiTranslationEngine(apiKey) }` 로 바꿔 끼웁니다.
제자리 번역은 **블록 단위로 여러 번** 번역하므로, 클라우드 엔진을 붙일 때는 호출 수·지연·비용을 고려하세요(캐시는 서비스에 있습니다).
클라우드 번역을 붙이면 화면 글자가 외부로 나가므로 개인정보 처리 방침과 사용자 동의가 함께 필요합니다.

---

## 8. 자주 겪는 문제

| 증상 | 확인할 것 |
|---|---|
| 컨트롤이 안 보임 | ‘다른 앱 위에 표시’ 권한, 앱에서 **번역 버튼 띄우기**. × 로 껐다면 다시 띄워야 합니다 |
| 접근성 서비스를 못 켬 / 회색으로 막힘 | Android 13+ 직접 설치 앱은 **제한된 설정 허용**이 필요합니다(설정 ▸ 앱 ▸ 플로팅 번역 ▸ ⋮) |
| 번역문이 원문과 어긋나 보임 | 화면 회전·분할 화면 직후에는 다시 읽습니다. 계속 어긋나면 동그라미를 한 번 탭하세요 |
| 번역문이 안 뜸 | 실시간이 `실시간 꺼짐`이면 동그라미를 탭해야 합니다. 이미 한국어인 화면·숫자만 있는 화면은 번역하지 않습니다 |
| 번역문이 갑자기 사라짐 | 스크롤·화면 전환 시 잔상을 지우는 정상 동작입니다. 멈추면 다시 그려집니다. 눈 아이콘을 누른 화면은 내용이 바뀔 때까지 다시 그리지 않습니다 |
| 번역문이 작거나 잘림 | 원문 글자 영역이 좁으면 번역문이 그 안에 맞춰 작아집니다(최소 약 7.5sp). 확대한 뒤 동그라미를 탭하면 더 크게 나옵니다 |
| 이미지·웹툰 글자를 못 읽음 | API 30+ 에서 스크린샷 OCR로 보완하지만, 너무 작은 글씨·복잡한 배경은 인식률이 떨어집니다. 확대 후 동그라미 탭 |
| 처음 탭이 느림 | 번역 모델(약 30MB) 다운로드 중. 앱에서 **모델 다운로드**로 미리 받아 두세요 |
| `번역하지 못했어요` | 네트워크(첫 모델 다운로드) 확인. 받은 언어라면 기기 재부팅 후 다시 시도 |
| 화면이 아주 잠깐 가려짐 | 수동 번역 시 내 오버레이를 숨기고 찍는 정상 동작(약 0.16초) |
| 보안 화면(은행·DRM 영상)에서 안 됨 | `FLAG_SECURE` 창은 스크린샷이 막히고, 접근성 노드에도 글자가 없을 수 있습니다 |

로그: Logcat 에서 `TranslatorAccessibility`, `ScreenTextReader` 태그를 필터로 잡으면 됩니다.

---

## 9. 개인정보

- 화면 글자는 **번역 결과를 보여 주는 데에만** 쓰고 파일로 저장하지 않습니다. 스크린샷 비트맵은 OCR 직후 `recycle()` 합니다.
- **비밀번호 입력란(`isPassword`)은 읽지 않습니다.**
- 텍스트 인식(ML Kit Text Recognition)은 기기에 포함된 모델로, 번역(ML Kit Translate)은 모델 다운로드 후 **기기 안에서** 동작합니다. 모델 다운로드 외에는 화면 내용이 외부로 전송되지 않습니다.
- 접근성 서비스는 화면을 읽을 수 있는 권한이므로, 켜 두는 동안에는 민감한 화면(은행 앱 등)에서 × 로 잠시 꺼 두는 것이 안전합니다.

---

## 10. 프로젝트 구조

```
floating-translator/
├─ settings.gradle.kts / build.gradle.kts / gradle.properties
├─ gradlew / gradlew.bat / gradle/wrapper/
├─ app/
│  ├─ build.gradle.kts
│  └─ src/main/
│     ├─ AndroidManifest.xml
│     ├─ java/com/hsm/floatingtranslator/
│     │  ├─ MainActivity.kt
│     │  ├─ TranslatorAccessibilityService.kt
│     │  ├─ access/ScreenTextReader.kt, ScreenBlock.kt, ScreenTextFilter.kt
│     │  ├─ language/Languages.kt
│     │  ├─ ocr/TextRecognizerFactory.kt
│     │  ├─ overlay/TranslationOverlayView.kt
│     │  ├─ translation/TranslationEngine.kt, MlKitTranslationEngine.kt, TranslationEngines.kt
│     │  └─ util/AppPrefs.kt, TranslatorStatus.kt
│     └─ res/
│        ├─ xml/accessibility_service_config.xml
│        ├─ layout/activity_main.xml, overlay_floating_control.xml, item_dropdown.xml
│        ├─ drawable/ (버튼·칩·컨트롤·아이콘 벡터/도형)
│        ├─ values/ (strings, colors, themes, styles), values-night/
│        └─ mipmap-anydpi-v26/ (어댑티브 런처 아이콘)
└─ README.md
```

---

## 11. 빌드 메모

- 모듈 빌드: `./gradlew :app:assembleDebug`
- 린트: `./gradlew :app:lintDebug`
- APK가 큰 이유(디버그 기준 실측 약 37.9MB · arm64 전용): ML Kit 텍스트 인식·번역의 **네이티브 라이브러리**가 들어 있기 때문입니다. ABI를 모두 넣으면 약 115MB가 됩니다.

### ABI 줄이기 (경량 빌드)

```bash
./gradlew :app:assembleDebug -Parm64Only=true            # arm64-v8a 전용
./gradlew :app:assembleDebug -PabiFilter=arm64-v8a,x86_64
```

결과물은 항상 `app/build/outputs/apk/debug/app-debug.apk` 한 파일입니다. Android Studio에서 상시 적용하려면 **Settings ▸ Build, Execution, Deployment ▸ Compiler ▸ Command-line Options** 에 `-Parm64Only=true` 를 넣으세요.

---

## 12. 변경 이력

### v3.0.0 (versionCode 4) — 제자리(In-Place) 화면 번역
- **가운데 결과 카드 제거 → 화면 전체 제자리 오버레이**: 번역문이 원문 글자 자리(접근성 `boundsInScreen` / OCR `boundingBox`)에 반투명 둥근 박스로 겹쳐 그려집니다. 오버레이는 터치를 통과해 뒤의 앱을 그대로 쓸 수 있습니다.
- **화면의 모든 텍스트**: 리프 노드를 모두 읽고 같은 줄 조각을 합칩니다(최대 90블록). 노드가 적은 화면(이미지·웹툰·캔버스)은 스크린샷 OCR로 보완하고, OCR 중복 줄은 노드 글자를 우선해 걸러 냅니다.
- **한국어·숫자 블록 제외**: 이미 한국어인 UI, 숫자·기호·타임스탬프는 그대로 둡니다.
- **스크롤 잔상 제거**: `TYPE_VIEW_SCROLLED`·`TYPE_WINDOW_STATE_CHANGED`에서 번역문을 즉시 지우고 700ms 디바운스 후 다시 그립니다.
- **플로팅 컨트롤 개편**: 번역 동그라미 + 실시간 칩 + **번역문 지우기(눈 아이콘)** + ×(플로팅 끄기).
- **블록별 점진 표시**: 번역이 끝난 블록부터 바로 그려 전체 대기 시간을 줄였고, 같은 문구는 캐시로 즉시 표시합니다.
- **좌표계 정합**: 오버레이를 `FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS` + 컷아웃 모드 `ALWAYS`/`SHORT_EDGES`, API 30+ `setFitInsetsTypes(0)`으로 화면 (0,0)에 정확히 맞췄습니다.

### v2.0.1 (versionCode 3)
- **결과 카드만 닫는 버튼 추가**: 카드 오른쪽 위 `×`와 아래쪽 `창 닫기`. `플로팅 끄기`와 구분됩니다.
- **닫은 화면이 바로 다시 뜨는 문제 수정**: 단어 겹침 70% 이상인 화면에서는 자동으로 다시 띄우지 않습니다.
- **URL·주소창 제외**: `http(s)://`, `utm_*`·`gclid=` 추적 파라미터, 도메인 문자열과 주소창 노드를 번역 대상에서 제외합니다.
- **플로팅 위치 보정**: 상태바·내비게이션바·컷아웃을 뺀 안전 영역으로 좌표를 클램프합니다.

### v2.0.0 (versionCode 2)
- 화면 공유(MediaProjection) 제거, 접근성 서비스 기반 실시간 번역으로 전면 재작성. 플로팅 컨트롤에서 바로 끄기/실시간 ON·OFF.
