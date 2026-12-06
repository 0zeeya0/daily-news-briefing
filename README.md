# daily-news-briefing

매일 아침 국내·국제 뉴스 브리핑을 폰에서 자동으로 읽어주는 개인용 프로젝트.

## 구성

| 시각 | 무엇이 | 하는 일 |
|---|---|---|
| 05:31 | Claude 예약 작업 | 전일 06:00 ~ 당일 05:30 뉴스를 교차검증해 약 30분 분량 원고 작성 → `briefings/latest.txt`, `briefings/YYYY-MM-DD.txt` 로 push |
| 06:00 | 갤럭시 모드 및 루틴 | `뉴스 브리핑` 앱 열기 |
| 06:00~ | 뉴스 브리핑 앱 | 원고를 내려받아 폰 내장 TTS(한국어)로 낭독 |

## 앱 설치

[Releases](../../releases/latest) 에서 `news-briefing.apk` 를 폰으로 내려받아 설치.
`app/` 이 바뀌면 GitHub Actions 가 APK 를 다시 빌드해 같은 릴리스에 올린다.

## 원고 형식

- 첫 줄: `# YYYY-MM-DD ...` (앱이 오늘 날짜인지 확인하는 데 사용)
- 단락은 빈 줄로 구분 (앱의 이전/다음 단위)

## 참고

- APK 는 저장소에 들어 있는 디버그 키(`app/debug.keystore`)로 서명된다. 개인용이며 플레이스토어 배포용이 아니다.
