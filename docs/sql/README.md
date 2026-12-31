# docs/sql — 참고용 DDL

앱은 기동 시 스키마 버전 체크·마이그레이션·테이블/프로시저 생성을 하지 않는다(조회 전용
`DbSchemaStartupChecker`가 누락만 로그로 알린다). 이 폴더의 SQL은 DBA가 수동 적용하는 참고용이며,
파일명의 V번호는 과거 Flyway 이력의 흔적일 뿐 자동 실행되지 않는다. 신규 DB는 V1부터 순서대로 적용한다. 저장 프로시저/함수는 `routines.sql`(IF NOT EXISTS, 없는 것만 생성)로 적용한다.

V1~V11만으로 만든 DB에는 GateControl 서버용 표와 열(`tb_data_rcv_anal.fire_close_yn` 등)이 없어 `usp_process_analysis_v4`가 실행되지 않는다. 이 앱은 호출하지 않는다. GateControl 서버와 DB를 함께 쓰려면 GateControl 저장소의 `docs/db/setup` 스크립트로 만든다.

## 기존 환경 업그레이드

새 jar를 배포하기 전에 순서대로 확인한다. 앱은 `ddl-auto: none`이라 SQL을 빠뜨려도 기동하며, 해당 기능에서만 오류가 난다.

1. 아직 적용하지 않은 SQL을 V5 → V6 → V7 → V8 순서로 적용한다. V5가 없으면 같은 초의 다른 카드 로그가 저장되지 않고, V6가 없으면 카메라 주소·카메라 보기 화면이, V8이 없으면 좌표가 NULL인 DB의 게이트 트리가 실패한다. `V9`는 새 jar를 띄운 뒤 적용한다(기존 실패 값 `F`를 `X`로 바꾼다). `V10`(`tb_app_setting`)이 없으면 「DB 정리」 화면에서 선택할 수 없고 자동 삭제도 실행되지 않는다. `V11`이 없으면 DB 함수가 보안 모드 4를 숫자 그대로 표시한다(앱 화면과 저장에는 영향 없음).
2. `SHOW TRIGGERS`로 레거시 트리거 `utrg_data_rcv_anlz`가 남아 있는지 확인한다. 앱이 같은 일을 하므로 함께 동작하면 분석 행이 중복된다.
3. `SELECT user_id, auth_admin, auth_loc, auth_grp FROM tb_users`로 권한 범위를 확인한다. 웹도 이 값으로 화면과 제어 대상을 제한하므로, 범위가 `ALL`인 관리자가 1명 이상 있어야 한다.
4. 로그 보존 폴더(`securance.gate-log.spool-dir`, 기본 `./data/gate-log-spool`)는 배포 폴더를 교체해도 지우지 않는다. 저장하지 못한 로그가 들어 있다.
5. `securance.gate-log.request-enabled`, `replay-interval-ms`를 확인한다. `retention-*` 값이 0 이하이면 기동에 실패한다.
6. jar에는 `application-local.yml`이 포함되지 않는다. `local` 프로필로 운영했다면 설정 파일을 jar 밖에 둔다.

## 같은 DB를 쓰는 다른 클라이언트(GateControl - Net10, SecurePro)

V6~V8은 두 프로젝트의 코드를 바꾸지 않고 적용할 수 있다(2026-12-22 확인).

| 스크립트 | 운영 계열 DB(두 프로젝트의 스키마)에서 | 두 프로젝트 영향 |
|---|---|---|
| V6 | 컬럼이 이미 있어 변화 없음 | 없음 |
| V7 | `idx_gate_log_reg_date`만 추가(나머지 인덱스는 이미 있음) | 없음. 로그 INSERT마다 인덱스 1개가 늘어난다 |
| V8 | 좌표가 이미 `NOT NULL`이라 정의를 바꾸지 않음 | 없음 |

제어 명령 보존 정리는 `chk_yn`이 `Y`·`X`인 행을 지운다. GateControl - Net10가 남긴 `X` 행도 보존 기간이 지나면 지워진다.

보존 정리는 ADMIN(권한 범위 제한 없음)이 「DB 정리」(`/admin/maintenance`) 화면에서 켠 경우에만 실행한다. 기본은 꺼짐이다.

`securance.gate-log`·`retention-*` 보존 정리는 공유 DB의 행을 삭제하므로, 보존 기간은 두 프로젝트의 조회 기간까지 고려해 정한다.
