# securehub(securance) 작업 지침

레거시 SpeedGate 서버·클라이언트를 대체하는 Kotlin/Spring Boot 웹 앱. JDK 21, MariaDB 10.11. 상세는 `README.md`.

## 모듈
`securance-common` · `securance-protocol`(이 둘은 Spring 비의존) · `securance-domain` · `securance-server`(게이트 TCP, Quartz 없음) · `securance-scheduler`(Quartz) · `securance-web`(MVC·Thymeleaf) · `securance-app`(유일한 실행 모듈)

## 빌드·시험
```powershell
./gradlew.bat build
./gradlew.bat :securance-protocol:test
./gradlew.bat :securance-app:bootRun
```
정적 JS를 고치면 `securance-web`에서 `npm test`(Vitest)를 실행한다.

## 주의
- `db_info.txt`(DB·서버 접속 정보)의 값은 코드·문서·로그·답변에 옮기지 않는다. 실 DB는 조회만 하고, 실 장치에 명령을 보내지 않는다.
- 접속 정보는 `application-local.yml`(예시 파일을 복사)에만 둔다.
- 기동 시 DB 객체 점검은 조회 전용이다. 앱이 스키마를 임의로 바꾸지 않게 한다.

## 문서
- 문서는 `docs/`, DB 스크립트는 `docs/sql/`에 둔다.

## 공통 규칙
- 대화·문서·코드 주석·로그·커밋 메시지(Conventional Commits)는 한국어로 쓴다. 식별자·명령어는 원문을 유지한다.
- UI·데이터의 grid는 "그리드" 또는 "grid"로 쓴다("격자" 금지).
- 동작을 바꾸면 시험을 먼저 쓰고(TDD), 수정 뒤 관련 시험을 실행해 결과를 보고한다.
- 작업 문서 파일명은 `YYYYMMDDSS-NNN_한국어-주제.md`(SS=그날 세션 순번, NNN=폴더별 순번).
- 커밋·push는 사용자가 요청할 때만 한다.
