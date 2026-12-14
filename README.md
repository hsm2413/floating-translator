# 플로팅 번역 (Floating Translator)

다른 앱을 쓰는 중에도 화면의 외국어 글자를 읽어 **원래 글자가 있던 자리 그대로** 한국어 번역을 겹쳐 보여 주는 안드로이드 앱입니다.

- **제자리(In-Place) 번역**: 가운데 팝업 카드가 아니라, 화면 전체를 덮는 투명 오버레이에 번역문을 원문 좌표에 맞춰 그립니다. 사진·웹툰 속 글자도 원래 자리에서 번역됩니다.
- **뒤의 앱은 그대로 사용**: 오버레이는 터치를 받지 않아(`FLAG_NOT_TOUCHABLE`) 번역문이 떠 있는 상태에서도 스크롤·탭이 그대로 됩니다.
- **스크롤하면 잔상 없음**: 화면이 움직이면 떠 있던 번역문을 즉시 지우고, 멈춘 뒤(약 0.7초) 새 화면을 다시 번역합니다.
- **화면 공유(MediaProjection) 팝업 없음**: 접근성 서비스로 글자와 위치를 읽습니다. 이미지·웹툰처럼 노드가 없는 화면만 API 30+ 스크린샷 OCR로 보완합니다.
- **한국어·숫자는 그대로**: 이미 한국어인 UI와 숫자·기호는 번역하지 않아 원래 화면이 깔끔하게 유지됩니다.
- **모델 다운로드 없이 바로 번역**: 기기 안 번역 모델이 없으면 내려받기를 기다리지 않고 **인터넷 번역으로 즉시** 번역합니다. 모델이 이미 있으면 기기 안에서 번역하고, 원하면 오프라인용 모델을 따로 받아 둘 수 있습니다.
- 글자 인식(ML Kit Text Recognition)은 항상 기기 안에서, 번역은 기기 안 모델이 있으면 기기 안에서·없으면 온라인 번역 서비스로 글자만 보내 처리합니다. 화면 이미지는 저장하지 않습니다.

---

## 1. 무엇이 들어 있나

| 화면 / 구성 | 설명 |
|---|---|
| 메인 화면 (`MainActivity`) | 권한 상태(다른 앱 위에 표시 / 접근성 서비스), 원본 언어 선택, 오프라인 모델(선택) 상태·다운로드, 플로팅 띄우기·끄기 |
| 플로팅 컨트롤 (`overlay_floating_control.xml`) | 화면 위 필 형태 컨트롤. **번역 동그라미**(탭=즉시 번역, 끌기=이동·가장자리 스냅) + **실시간 켜짐/꺼짐 칩** + **눈 아이콘(번역문만 지우기)** + **× (플로팅 끄기)** |
| `TranslatorAccessibilityService` | 접근성 이벤트 → 디바운스 → 화면 글자·좌표 수집 → 번역 → 오버레이 그리기. 컨트롤·오버레이 창도 이 서비스가 직접 관리 |
| `overlay/TranslationOverlayView` | 화면 전체 투명 뷰. 블록의 `Rect` 위치에 반투명 둥근 박스 + 흰 번역문을 그리고, 번역문 길이에 맞춰 글자 크기를 줄여 박스 안에 맞춤 |
| `access/ScreenTextReader` | 접근성 트리에서 **글자 + `getBoundsInScreen` 좌표** 수집(리프 노드만, 내 앱·비밀번호·주소창·시스템 바 제외) || `access/ScreenBlock`, `ScreenBlockMerger` | 블록 모델과 병합 규칙: 같은 줄 합치기, 부모/자식·OCR 중복 제거, 겹침 비율 계산 — 안드로이드 API 없이 시험 가능한 순수 로직 |
| `access/ScreenTextFilter` | URL·추적 파라미터 판별, 기호/중복 토큰 정리, **한국어·숫자 블록 제외**, 같은 화면 판단(단어 겹침) — 순수 로직 |
| `ocr/TextRecognizerFactory` | ML Kit 문자 체계별 인식기 생성 + **줄 단위 `boundingBox` → 화면 좌표** 블록 변환 |
| `translation/TranslationEngine` | 번역 엔진 인터페이스(단일 번역 + 묶음 번역 `translateBatch`) |
| `translation/HybridTranslationEngine` | 기본 엔진. 기기 안 모델이 있으면 ML Kit, 없으면 **기다리지 않고** 온라인 번역. 고른 쪽이 실패하면 다른 쪽으로 한 번 더 시도 |
| `translation/online/` | 온라인 번역: `GoogleTranslateProtocol`(요청 URL·구분자 묶음·분해·언어 코드), `GoogleTranslateResponse`(응답 파서), `OnlineTranslationEngine`(HttpURLConnection·배치·폴백) |
| `util/ReadPacer`, `util/ScreenshotBudget`, `util/BitmapMemory` | 실시간 읽기 간격·스크린샷 간격/실패 물러서기·스크린샷 메모리 점검 — 게임처럼 이벤트가 잦은 화면에서 앱이 죽지 않게 묶는 규칙(순수 로직, 단위 테스트 대상) |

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
- **위치 이동** — 번역 동그라미를 **끌면 컨트롤 바 전체**가 손가락을 따라 움직이고, 손을 떼면 가까운 가장자리에 붙습니다(짧게 누르면 그대로 번역).
- **스크롤·화면 전환** — 떠 있던 번역문이 즉시 지워지고, 움직임이 멈춘 뒤 새 화면을 다시 번역합니다(잔상이 남지 않음).
- 번역문은 터치를 통과하므로, 번역이 떠 있는 상태에서도 링크·버튼·스크롤을 그대로 쓸 수 있습니다.

---

## 6. 동작 방식

```
[스크롤 / 화면 전환]  (TYPE_VIEW_SCROLLED · TYPE_WINDOW_STATE_CHANGED)
   → 떠 있던 번역문 즉시 제거
   → 움직임이 멈출 때까지 대기(700ms), 이벤트가 끊이지 않아도 2초 뒤에는 한 번 읽기
[내용 변경] (TYPE_WINDOW_CONTENT_CHANGED) → 같은 대기 규칙
   ↓
읽기 간격(ReadPacer): 0.9초 기본 / 스크린샷을 쓴 읽기 2.4초 / 오래 걸린 읽기의 두 배 / 최대 6초
   · 같은 화면이 반복되면 간격을 1.6배씩 늘려 물러서고, 새 화면이면 되돌림
   ↓
접근성 트리 순회로 글자 + 화면 좌표 수집 (ScreenTextReader)
   · 리프 텍스트 노드만(부모/자식 중복 방지), isVisibleToUser 만
   · 내 앱 패키지 · 비밀번호 입력란 · 브라우저 주소창(url_bar·omnibox 등) 제외
   · 상태바/내비게이션바 영역, 화면 밖, 화면 85% 이상 컨테이너 제외
   · 한 줄 조각들을 가로로 합쳐 "한 줄 블록"으로 (ScreenBlockMerger.toLines)
   ↓
노드 글자가 부족하면(40자 미만) 또는 동그라미를 직접 누르면:
   · 내 오버레이·컨트롤을 0.16초 숨기고 AccessibilityService.takeScreenshot (API 30+)
   · 스크린샷은 자동 4초 / 수동 1.5초 간격으로 제한하고, 실패하면 2초→4초→…→30초 물러섬
   · 화면 전체 비트맵(3200×2000 이면 약 25.6MB)을 만들기 전에 힙 여유를 확인하고,
     부족하면 OCR만 건너뜀 — 취소·타임아웃된 캡처의 비트맵도 반드시 회수
   · ML Kit Text Recognition → 줄별 boundingBox + 텍스트
   ↓
이미 한국어이거나 숫자·기호뿐인 블록 제외 (ScreenTextFilter.isTranslatable)
   ↓
번역 방식 선택: 기기 안 모델이 있으면 ML Kit, 없으면 **다운로드를 기다리지 않고** 온라인 번역
   · 모델 유무는 최대 2초만 확인하고, 응답이 없으면 바로 온라인으로 감
   ↓
블록 묶음 번역 (v3.1.0) · 같은 문구는 캐시에서 즉시
   · 온라인: 블록 최대 18개 · 600자씩 구분자([[PKT1]])로 이어 한 요청에 보냄
   · 구분자가 사라진 묶음만 그 묶음 블록을 개별 번역으로 폴백
   · 묶음이 끝날 때마다 그 블록들을 바로 화면에 표시 (전체 완료를 기다리지 않음)
   ↓
TranslationOverlayView: 각 블록의 원래 Rect 위에 반투명 둥근 박스 + 번역문
```

구현 포인트:

- **화면 공유 없음**: `MediaProjection`, `FOREGROUND_SERVICE*` 권한과 서비스가 모두 없습니다. 매번 뜨던 화면 공유 동의 팝업이 사라집니다.
- **좌표계 정합**: 접근성 `getBoundsInScreen()`과 스크린샷 `boundingBox`는 모두 **물리 화면 (0,0) 기준**입니다. 오버레이 창은 `MATCH_PARENT` + `FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS`, API 30+에서 `setFitInsetsTypes(0)`, 컷아웃 모드 `ALWAYS`(API 30+) / `SHORT_EDGES`(API 28+)로 화면 전체를 덮습니다. 그래서 상태바 높이만큼 밀리지 않고 원문 글자 위에 정확히 겹칩니다. 혹시 창이 (0,0)에 붙지 않는 기기에서는 `getLocationOnScreen()`만큼 캔버스를 되돌려 보정합니다.
- **터치 통과**: 오버레이는 `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`(터치·포커스 모두 통과), 접근성 트리에서도 제외(`IMPORTANT_FOR_ACCESSIBILITY_NO`). 플로팅 컨트롤만 터치를 받습니다.
- **가독성**: 배경 `#D9181A20`(어두운 반투명) + 흰 글자 + 얇은 테두리. 번역문은 박스 폭·높이에 맞춰 글자 크기를 자동으로 줄이고(최소 약 7.5sp), 그래도 넘치면 말줄임.
- **실시간 부하 제어**: 디바운스 700ms(최대 2초 지연) + 적응형 읽기 간격(0.9~6초) + 동일 화면 서명 스킵·물러서기 + 번역 캐시(400개) + 스크린샷 4초 스로틀/실패 백오프. 내 앱·시스템 UI·키보드 이벤트는 무시합니다. 번역 루프와 문자 인식은 기본 디스패처에서 돌리고, 오버레이 다시 그리기는 프레임당 한 번으로 모읍니다.
- **화면 하나의 번역 상한**: 한 번에 최대 90블록(읽기 순서). 목록이 아주 긴 화면은 위에서부터 번역합니다.
- **시간 상한(v3.1.0)**: 모델 확인 2초 · 문자 인식 8초 · 블록(개별) 5초 · 묶음 번역 12초, 읽기 전체 30초(`TranslationBudget`). 단계마다 `min(단계 상한, 남은 전체 예산)` 안에서만 기다리므로, 응답이 없는 호출이 로딩 스피너를 붙잡지 않습니다. 모델 **다운로드는 번역의 전제가 아니므로** 번역 중에는 시도하지 않습니다.
- **종료**: `onUnbind`/`onDestroy`에서 두 창 제거, 인식기·번역 엔진 해제.
- **게임·고해상도 태블릿 안정화(v3.0.1)**: 게임은 화면에 접근성 글자 노드가 없어서 매 읽기가 스크린샷 OCR로 넘어갑니다. 이때 (1) 캡처 도중 다음 이벤트가 작업을 취소하면 숨긴 오버레이가 되돌아오지 않고 비트맵이 회수되지 않던 문제, (2) 화면 전체 비트맵 할당이 `OutOfMemoryError`로 터지면 서비스 프로세스가 그대로 죽던 문제를 없앴습니다. 캡처는 취소되지 않는 구간에서 수행하고, 비트맵 소유권을 한 곳에서 정리하며, 할당 전에 힙 여유를 확인합니다.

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
| **게임과 함께 쓰면 앱이 자주 꺼짐 / 컨트롤이 사라짐** | v3.0.1에서 고쳤습니다(캡처 취소 시 오버레이가 숨은 채로 남고 비트맵이 회수되지 않던 문제 + 화면 전체 비트맵 OOM). 업데이트 후에도 게임이 무거우면 실시간 대신 동그라미 탭으로 쓰거나, 설정 ▸ 앱 ▸ 플로팅 번역 ▸ 배터리에서 ‘제한 없음’으로 두세요 |
| **동그라미를 눌렀더니 앱이 꺼짐 / 접근성 설정에 ‘앱이 제대로 작동하고 있지 않습니다’** | v3.0.2에서 고쳤습니다(끌기 위치 계산이 컨트롤 바가 아니라 48dp 버튼을 기준으로 돌던 버그 + 탭·끌기·애니메이션에서 예외가 새어 나가 프로세스가 죽던 경로). 그래도 또 꺼지면 앱을 열었을 때 뜨는 **‘최근 오류: …’** 문구를 캡처해 보내 주세요 — 원인이 된 예외 이름과 위치가 들어 있습니다 |
| **끌어도 컨트롤이 따라오지 않음 / 화면 밖으로 밀림** | v3.0.2에서 고쳤습니다. 손가락 이동량은 화면 좌표로 계산하고, 컨트롤 바 전체 크기를 기준으로 화면 안에 가둡니다 |
| **번역을 눌렀는데 로딩만 계속 돎(번역이 안 됨)** | v3.0.3에서 고쳤습니다(모델 준비를 블록마다 상한 없이 기다리던 문제 + 단계별·전체 30초 상한). 30초가 지나면 “번역이 제때 끝나지 않아 멈췄어요”로 끝나고 버튼이 돌아옵니다. 계속되면 아래 모델 다운로드 항목을 확인하세요 |
| **번역 모델 다운로드가 안 됨 / 실패함** | v3.0.3부터 실패 원인이 화면에 그대로 표시됩니다. `… (code 1) … Google Play 서비스가 없음` 이면 Play 서비스가 없는 기기(중국 ROM 태블릿 등), `… (code 2) … 업데이트 필요` 면 Play 스토어에서 ‘Google Play 서비스’ 업데이트, `UnknownHostException … 네트워크·DNS 확인` 이면 VPN 끄기·Wi-Fi/모바일 데이터 전환 후 다시 시도하세요 |
| **원본 언어 목록에 영어만 보임** | v3.0.3에서 고쳤습니다(입력된 글자로 목록을 거르던 문제). 칸을 누르면 14개 언어가 모두 나옵니다 |

로그: Logcat 에서 `TranslatorAccessibility`, `ScreenTextReader` 태그를 필터로 잡으면 됩니다.

---

## 9. 개인정보

- 화면 글자는 **번역 결과를 보여 주는 데에만** 쓰고 파일로 저장하지 않습니다. 스크린샷 비트맵은 OCR 직후 `recycle()` 합니다.
- **비밀번호 입력란(`isPassword`)은 읽지 않습니다.**
- 텍스트 인식(ML Kit Text Recognition)은 기기에 포함된 모델로 항상 기기 안에서 동작합니다.
- **번역(v3.1.0)**: 받아 둔 기기 안 모델이 있으면 기기 안에서 번역합니다. 모델이 없으면 **온라인 번역(Google 번역 웹 엔드포인트)** 으로 화면에서 읽은 **글자만** 보내 번역합니다(화면 이미지는 보내지 않습니다). 오프라인을 원하면 설정 화면에서 모델을 미리 받아 두세요.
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
│     │  ├─ App.kt (마지막 오류 기록)
│     │  ├─ TranslatorAccessibilityService.kt
│     │  ├─ access/ScreenTextReader.kt, ScreenBlock.kt, ScreenTextFilter.kt
│     │  ├─ language/Languages.kt
│     │  ├─ ocr/TextRecognizerFactory.kt
│     │  ├─ overlay/TranslationOverlayView.kt
│     │  ├─ translation/TranslationEngine.kt, HybridTranslationEngine.kt, MlKitTranslationEngine.kt, TranslationEngines.kt
│     │  ├─ translation/online/GoogleTranslateProtocol.kt, GoogleTranslateResponse.kt, OnlineTranslationEngine.kt, OnlineRequestGuard.kt
│     │  └─ util/AppPrefs.kt, TranslatorStatus.kt, ReadPacer.kt, ScreenshotBudget.kt, BitmapMemory.kt, FloatingControlPosition.kt, DragTracker.kt
│     └─ res/
│        ├─ xml/accessibility_service_config.xml
│        ├─ layout/activity_main.xml, overlay_floating_control.xml, item_dropdown.xml
│        ├─ drawable/ (버튼·칩·컨트롤·아이콘 벡터/도형)
│        ├─ values/ (strings, colors, themes, styles), values-night/
│        └─ mipmap-anydpi-v26/ (어댑티브 런처 아이콘)
├─ app/src/test/java/com/hsm/floatingtranslator/ (JVM 단위 테스트: 필터·간격·메모리 규칙·드래그/위치 계산)
└─ README.md
```

---

## 11. 빌드 메모

- 모듈 빌드: `./gradlew :app:assembleDebug`
- 린트: `./gradlew :app:lintDebug`
- 단위 테스트: `./gradlew :app:testDebugUnitTest` (JVM, 안드로이드 기기 불필요)
- APK가 큰 이유(디버그 기준 실측 약 37.9MB · arm64 전용): ML Kit 텍스트 인식·번역의 **네이티브 라이브러리**가 들어 있기 때문입니다. ABI를 모두 넣으면 약 115MB가 됩니다.

### ABI 줄이기 (경량 빌드)

```bash
./gradlew :app:assembleDebug -Parm64Only=true            # arm64-v8a 전용
./gradlew :app:assembleDebug -PabiFilter=arm64-v8a,x86_64
```

결과물은 항상 `app/build/outputs/apk/debug/app-debug.apk` 한 파일입니다. Android Studio에서 상시 적용하려면 **Settings ▸ Build, Execution, Deployment ▸ Compiler ▸ Command-line Options** 에 `-Parm64Only=true` 를 넣으세요.

---

## 12. 변경 이력

### v3.1.0 (versionCode 8) — 모델 없이 인터넷으로 즉시 번역
- **증상**: “DNS를 꺼도 똑같이 안 돼. 인터넷 연결로 바로 번역하는 방식으로 해 봐.” — ML Kit 번역 모델 다운로드가 되지 않는 기기/네트워크에서 번역이 아예 되지 않았습니다.
- **원인 구조**: v3.0.3 까지 번역은 `downloadModelIfNeeded` 로 모델을 준비하는 것이 전제였습니다. 모델을 못 받으면 번역 자체를 시작할 수 없었습니다.
- **해결**: `HybridTranslationEngine` — 기기 안 모델이 있으면 ML Kit, 없으면 **다운로드를 기다리지 않고 즉시 온라인 번역**. 모델 유무 확인은 최대 2초, 응답이 없으면 그대로 온라인으로 진행합니다.
- **온라인 번역 엔진** (`translation/online/`): `HttpURLConnection` + `org.json` 만 사용(추가 라이브러리 없음). `connectTimeout 5초` · `readTimeout 8초`, `Dispatchers.IO`.
- **배치 번역**: 화면 하나(최대 90블록)를 90번 요청하지 않습니다. 블록 최대 **18개 · 600자**씩 `[[PKT1]]` 구분자로 묶어 한 요청에 보내고(90블록 → 5요청), 응답을 구분자로 되돌립니다. 구분자가 사라진 묶음만 그 묶음 블록을 개별 번역으로 폴백합니다. 묶음이 끝날 때마다 그 블록부터 화면에 그립니다.
- **설정 화면**: 모델 줄이 “인터넷 연결로 바로 번역돼요 · 모델 없이 사용 가능” / “기기 안 모델 준비됨 · 인터넷 없이도 번역” 으로 바뀌고, 다운로드 버튼은 **선택 사항**(“오프라인 모델 미리 받기”)으로 남습니다. 모델이 없어도 경고가 아니라 안내로 표시합니다.
- **서버 거부 시 물러서기** (`OnlineRequestGuard`): HTTP 429·403 이나 “Sorry…/automated queries/캡차” 페이지를 받으면 60초 동안 요청을 보내지 않고 바로 실패로 돌려줍니다(계속 두드려 더 오래 막히는 것을 막음). 쉰 뒤 성공하면 곧바로 해제됩니다.
- **안내 문구**: 인터넷도 안 되고 기기 안 모델도 없어 번역을 하나도 못 그리면 “인터넷 연결을 확인해 주세요…” 토스트를 띄우고(20초에 한 번), 어떤 경우에도 `finally` 에서 로딩 스피너를 내립니다.
- **검증**: 단위 테스트 **140개** 통과(신규 61개: 프로토콜 22 · 응답 파서 10 · 온라인 엔진 13 · 거부 가드 7 · 하이브리드 8 · 예산 1), `lintDebug` 0 errors / 14 warnings(직전과 동일), `assembleDebug -Parm64Only=true` 성공(38,722,376 bytes), 16KB `zipalign` 통과, 서명 인증서 SHA-256 `1e1213a2…fad1fe`(v3.0.0~v3.0.3과 동일 → 덮어 설치 가능).

### v3.0.3 (versionCode 7) — 번역 무한 로딩 · 모델 다운로드 원인 표시 · 언어 목록
- **무한 로딩 수정(확정)**: `MlKitTranslationEngine.translate()` 가 **블록마다** `downloadModelIfNeeded(...).await()` 를 상한 없이 기다렸고, `translate()`·`recognizeBlocks()`·`readAndTranslate()` 전체에도 타임아웃이 없었습니다. 모델이 없거나 다운로드가 멈추면 첫 블록에서 영원히 멈춰 로딩 스피너가 계속 돌고 `workMutex` 가 잠긴 채로 남아 다시 눌러도 같은 자리에서 기다렸습니다. 이제 **모델 준비는 한 번**만 하고(블록 번역에서는 모델 IPC 없음), 모든 ML Kit 호출이 시간 예산을 거칩니다.
- **단계별·전체 시간 상한** (`TranslationBudget`): 모델 준비 20초 · 문자 인식 8초 · 블록 번역 5초, 그리고 한 번의 읽기 전체 **30초**. 각 단계는 `min(단계 상한, 남은 전체 예산)` 만큼만 기다리므로 어떤 조합에서도 30초를 넘기지 않습니다. 30초를 넘기면 “번역이 제때 끝나지 않아 멈췄어요”로 끝내고 진행 표시를 내립니다.
- **로딩 표시 해제 보장**: 진행 표시는 `finally` 에서 항상 끄고, 어떤 스레드에서 불려도 `Looper` 확인 후 메인 스레드에서 실행합니다.
- **모델 다운로드 실패 원인 표시**: 예전에는 “모델을 내려받지 못했어요”만 떠서 Google Play 서비스 문제인지 네트워크(VPN·DNS) 문제인지 알 수 없었습니다. 이제 예외 클래스·ML Kit 코드·메시지와 짧은 안내를 화면에 그대로 보여 줍니다(예: `RuntimeException (code 1): … · Google Play 서비스가 없음`, `UnknownHostException: Unable to resolve host … · 네트워크·DNS 확인`). 설정 화면 다운로드에는 25초 상한을 두었습니다.
- **원본 언어가 영어만 보이던 문제**: `MaterialAutoCompleteTextView` 가 지금 글자(“영어”)로 목록을 걸러 14개 중 1개만 보였습니다. 필터하지 않는 어댑터(`NoFilterArrayAdapter`)로 전체 목록을 항상 보여 주고, 칸을 누르면 목록이 열립니다.
- **검증**: 단위 테스트 79개 통과(신규 22개: `TranslationBudget` 10, `FailureReason` 12), `lintDebug` 0 errors / 14 warnings(v3.0.2와 동일 목록), `assembleDebug -Parm64Only=true` 성공, 16KB `zipalign` 통과, 서명 인증서 SHA-256 `1e1213a2…fad1fe`(v3.0.0~v3.0.2와 동일 → 덮어 설치 가능).

### v3.0.2 (versionCode 6) — 컨트롤 끌기 위치 버그 · 탭 시 프로세스 종료 경로 수정
- **끌기 위치 계산 버그 수정(확정)**: 끌 때 `clampToScreen`·`snapToEdge`·`updateViewLayout` 에 컨트롤 바 전체가 아니라 **48dp 짜리 `文A` 자식 버튼**을 넘겼습니다. 그래서 `WindowManager` 갱신 대상이 창의 루트가 아니었고, 경계 계산도 작은 버튼 크기로 이뤄져 화면 밖으로 밀리거나 손을 뗄 때 엉뚱한 곳에 붙었습니다. 이제 위치 계산·창 갱신은 언제나 컨트롤 바(`controlRoot`) 하나를 기준으로 합니다.
- **끌기 계산을 순수 로직으로 분리**: `FloatingControlPosition`(경계 보정·가장자리 스냅·이동) 과 `DragTracker`(탭과 끌기 구분) 를 안드로이드 API 없이 만들고 단위 테스트 23개를 추가했습니다. 배치 전(폭 0)이나 컨트롤이 화면보다 넓은 경우도 값이 망가지지 않습니다.
- **탭·끌기 중 프로세스 종료 경로 차단**: 터치 리스너, 버튼 클릭 리스너, 스냅 애니메이터 콜백, `Handler.post` 작업, `onServiceConnected`·`teardown`, 수동·실시간 읽기 코루틴에서 예외를 모두 잡습니다(예전에는 하나만 새어 나가도 접근성 서비스 프로세스가 종료되어 앱 전체가 꺼졌습니다). 코루틴에는 `CoroutineExceptionHandler` 를 붙였습니다.
- **탭 연타·중복 작업 억제**: 번역이 도는 중에 동그라미를 다시 눌러도 작업이 쌓이지 않고, 스냅 애니메이션은 새 드래그나 컨트롤 제거 때 멈춥니다.
- **내 앱 화면에서는 번역/스크린샷 생략**: 지금 맨 앞 창이 이 앱의 설정 화면이면 OCR·모델 다운로드를 돌리지 않고 “설정 화면에서는 번역하지 않아요”라고 알려 줍니다(설정 화면을 찍어 OCR하던 낭비와 위험 제거).
- **마지막 오류 기록**: 처리되지 않은 예외가 나면 예외 이름·메시지·상위 스택을 저장해, 다음에 앱을 열 때 “최근 오류: …”로 한 번 보여 줍니다. 기기에서 로그를 볼 수 없어도 원인을 전달할 수 있습니다.
- **검증**: 단위 테스트 57개 통과, `lintDebug` 0 errors / 14 warnings(직전과 동일), `assembleDebug -Parm64Only=true` 성공, 16KB `zipalign` 통과, 서명 인증서 SHA-256 `1e1213a2…fad1fe`(v3.0.0·v3.0.1과 동일 → 덮어 설치 가능).

### v3.0.1 (versionCode 5) — 게임·고해상도 화면에서 튕기던 문제 수정
- **스크린샷 비트맵 누수 수정**: 캡처 도중 화면 이벤트로 작업이 취소되면 `takeScreenshot` 콜백이 만든 화면 전체 비트맵을 아무도 회수하지 않았습니다(갤럭시 S22+ 약 10MB, 샤오신패드 프로 13 약 25.6MB). 게임처럼 이벤트가 끊임없는 화면에서는 거의 매번 발생해 메모리가 쌓였습니다. 이제 받은 비트맵의 주인을 한 곳에서 정해, 소비자에게 넘기거나 취소·타임아웃 시 그 자리에서 `recycle()` 합니다.
- **`OutOfMemoryError` 로 프로세스가 죽던 경로 수정**: 비트맵 변환의 예외 처리가 `Exception` 만 잡아, 메모리 부족으로 터지는 `OutOfMemoryError` 가 접근성 서비스 프로세스를 그대로 종료했습니다. 이제 콜백·읽기 파이프라인·`onDraw`·이벤트 처리에서 `Throwable` 까지 잡고, 부족하면 오버레이를 닫고 캐시를 비워 복구합니다.
- **할당 전 메모리 점검**: 화면 크기×4바이트의 비트맵을 만들기 전에 힙 여유(1.5배)를 확인하고, 부족하면 OCR만 건너뜁니다(노드 글자·번역은 그대로). `android:largeHeap="true"` 도 함께 지정했습니다.
- **캡처 취소 시 컨트롤이 사라지던 문제 수정**: 숨김→0.16초 대기→캡처→복구가 `finally` 밖에 있어, 대기 중 취소되면 오버레이와 컨트롤이 투명한 채로 남았습니다. 이제 캡처 전체를 취소되지 않는 구간(`NonCancellable`)에서 수행하고, 진행 중인 캡처는 이벤트가 와도 취소하지 않습니다(끝난 뒤 한 번만 다시 읽기).
- **실시간 읽기 폭주·기아 수정**: 이벤트마다 디바운스를 처음부터 다시 세어 이벤트가 계속 오면 읽기가 아예 실행되지 않았습니다. 이제 최대 2초까지만 미루고(`REALTIME_MAX_DEFER_MS`), 간격은 `ReadPacer` 가 관리합니다(0.9초 기본, 스크린샷을 쓴 읽기 2.4초, 오래 걸린 읽기의 두 배, 최대 6초, 같은 화면 반복 시 1.6배 물러서기).
- **스크린샷 간격·실패 처리**: 자동 4초에 더해 수동(동그라미 탭)도 1.5초 간격을 지키고, 실패하면 2초→4초→…→30초로 물러섭니다(`ScreenshotBudget`). ‘너무 잦음’으로 거절당한 경우는 실패로 누적하지 않습니다.
- **메인 스레드 부하 감소**: 블록 번역과 문자 인식을 기본 디스패처로 옮기고, 오버레이 다시 그리기를 프레임당 한 번(`postInvalidateOnAnimation`)으로 모았습니다. 고해상도 태블릿에서 블록마다 화면 전체를 다시 그리던 GPU 부하가 사라집니다.
- **접근성 설정 정리**: 쓰지 않던 `flagRetrieveInteractiveWindows` 를 뺐습니다. 노드 순회 상한은 자동 1,200 / 수동 2,500 으로 나눴습니다.
- **단위 테스트 추가**: `app/src/test` 에 `ScreenTextFilter`·`ReadPacer`·`ScreenshotBudget`·`BitmapMemory` 테스트 34개.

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
