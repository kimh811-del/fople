# FOPLE

**폴더 자체를 플레이리스트로 쓰는 가벼운 로컬 음악 플레이어** (Windows & Android)

별도의 `.m3u` 플레이리스트 파일이나 복잡한 태그 정리 없이, 내 PC·스마트폰에 정리해 둔 **폴더 구조 그대로** 음악을 듣고 관리할 수 있습니다.

---

## 다운로드

* **Windows**: [Microsoft Store에서 받기](https://apps.microsoft.com/detail/9N106374GWGV)
* **Android**: [GitHub Releases에서 APK 받기](https://github.com/kimh811-del/fople/releases) · 원스토어(`FOPLE`)

---

## 주요 기능

* **폴더 = 플레이리스트**: 여러 루트 폴더를 추가하고, 하위 폴더별로 켜고 끄거나(`클릭/탭`), 이 폴더만 단독 재생(`우클릭 / 오른쪽으로 밀기`), 이 폴더에 직접 들어 있는 곡만 토글(`길게 누르기`), 자주 듣는 조합(프리셋) 저장 가능
* **곡별 재생 제외 및 복원**: 플레이리스트에서 곡을 길게 누르거나 우클릭해 재생에서 제외(목록에 흐리게 표시)하고, 그 자리나 설정에서 언제든 다시 복원
* **한 바퀴 중복 없는 셔플**: 셔플 중 앱을 껐다 켜거나 폴더를 바꿔도 이번 바퀴에서 들은 곡을 기억해 한 바퀴 안에 같은 곡이 반복되지 않음
* **음량맞춤 (ITU-R BS.1770)**: `-14 LUFS` 기준으로 곡별 음량을 측정해 큰 곡과 작은 곡의 소리 크기를 고르게 맞춤 (Android는 `LoudnessEnhancer` 부스트 지원)
* **1회성 취침 타이머**: 마지막 설정 시간은 기억하되 켠 경우에만 카운트다운 동작, 종료 전 8초간 서서히 페이드아웃 후 일시정지
* **앨범 커버 배경 & 가벼운 성능**: 실시간 블러 대신 축소 이미지로 배경을 구성하고, 목록 썸네일은 보이는 줄만 LRU 캐시로 로딩

---

## 프로젝트 구조

* `WinProjects/Fople` — Windows WPF 앱 (.NET 8)
* `WinProjects/FopleOrderTest` — 셔플/재생 순서 검증 테스트
* `AndroidProjects/FMPlayer` — Android 앱 (Kotlin, Jetpack Compose, Media3)
