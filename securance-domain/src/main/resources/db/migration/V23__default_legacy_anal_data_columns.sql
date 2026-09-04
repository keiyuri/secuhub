-- ============================================================================
-- V23 — tb_data_rcv_anal 레거시 anal_data_* 컬럼에 DEFAULT '' 부여 (2026-08-13, 정정판)
--
-- [경위] 최초 버전의 V23은 이 33개 컬럼을 전부 DROP하는 것이었으나, 별도 저장소인
-- GateControl(SR_Speed_Server/SR_Speed_Client, 게이트를 직접 제어하는 레거시 C#/.NET
-- 프로그램)을 확인한 결과 이 판단이 틀렸음이 드러나 철회했다(docs/작업일지.md 0021 참고).
-- 실 DB에 남아있는 저장 프로시저 usp_process_analysis가 지금도 게이트 패킷을 받을
-- 때마다 anal_data_* 33개 컬럼 전부에 실시간으로 INSERT하고 있고(SR_Speed_Server가
-- usp_rcv_data_raw → usp_process_analysis 경로로 매 패킷마다 CALL), anal_data_object_code는
-- GateControl 대시보드가 obj_cd로 지금도 조회하는 컬럼이다. DROP은 다음 게이트 패킷 수신
-- 즉시 그 프로시저를 "Unknown column" 오류로 깨뜨려 GateControl 전체의 게이트 수신 처리를
-- 중단시켰을 것이다.
--
-- [실제 원인] secuhub(Kotlin) 쪽 문제는 컬럼이 죽었다는 것이 아니라, DataReceiveAnalysis
-- 엔티티가 이 컬럼들을 매핑하지 않아 JPA가 생성하는 INSERT 문에서 항상 빠지는데, 그중 14개
-- (anal_data_stx/packet_len/protocol_ver/frame_option/address/command/subcommand/
-- object_code/info_length/count/length/gate_name/ip/mac)는 DEFAULT가 없어 MariaDB가
-- "Field 'anal_data_stx' doesn't have a default value"로 매 INSERT를 거부한다는 것이다
-- (2026-08-13 15:09 재현). 나머지 19개는 이미 DEFAULT ''가 있어 문제없다.
--
-- [조치] 컬럼을 건드리지 않고(GateControl 쪽 살아있는 사용과 충돌하지 않도록) 14개 컬럼에
-- 나머지 19개와 동일하게 DEFAULT ''만 추가한다. 값 자체는 usp_process_analysis가 채우는
-- 원본 Hex 파싱값이므로 secuhub가 직접 넣지 않는 이상 빈 문자열로 남으며, 이는 GateControl
-- 쪽 로직에 영향을 주지 않는다(GateControl은 자신이 직접 값을 채워 INSERT함).
--
-- [2026-08-18 수정] ALGORITHM=INPLACE를 명시하지 않는다 — MariaDB 11.8(Flyway가 검증한
-- 최신 버전 11.7보다 최신)에서는 이 MODIFY COLUMN이 "ALGORITHM=INPLACE is not supported.
-- Reason: Cannot change column type. Try ALGORITHM=COPY" 오류로 실패해 마이그레이션 자체가
-- 막힌다(재현: dev DB 11.8). ALGORITHM 절을 생략하면 MariaDB가 지원 가능한 알고리즘을
-- 자동 선택한다(가능하면 INPLACE, 아니면 COPY) — 85만+ 행 테이블에서 COPY로 폴백되면
-- 테이블 전체를 재구성하므로 운영 적용 시간이 늘어날 수 있으나, INPLACE 강제로 인한
-- 마이그레이션 실패보다는 낫다. LOCK 절도 함께 제거해 MariaDB가 알고리즘에 맞는 락 수준을
-- 스스로 고르게 한다.
--
-- [2026-09-04 수정 — BASELINE 없이 V1부터 새로 마이그레이션하면 실패하는 문제] 위 MODIFY COLUMN이
-- 전제하는 "이 14개 컬럼이 이미 존재한다"는 사실은 운영 DB에서만 참이다 — 운영 DB는
-- Flyway 이전부터 레거시 GateControl(usp_process_analysis)이 써온 컬럼을 이미 갖고 있었고,
-- baseline-on-migrate가 V1(당시 최신 버전)을 BASELINE으로 찍어 V1~V32를 전부 건너뛰므로 이
-- MODIFY가 그 DB에서 실제로 실행된 적이 없다(2026-09-04 securance_gate flyway_schema_history
-- 조회로 확인 — baseline(version=1) 다음 기록이 곧바로 V33이고 V2~V32에 대한 행이 전혀 없다.
-- 즉 이 파일은 어떤 환경에서도 아직 checksum이 기록된 적이 없어 지금 고쳐도 checksum mismatch가
-- 나지 않는다). 반면 BASELINE 없이 V1부터 실제로 마이그레이션하는 신규 환경(CI, 새 로컬 DB
-- 등)에서는 이 14개 컬럼이 V26(`ADD COLUMN IF NOT EXISTS`)에서야 비로소 생성되므로, V23 시점에는
-- 아직 존재하지 않아 "Unknown column 'anal_data_stx' in 'tb_data_rcv_anal'"로 즉시 실패한다
-- (재현: 빈 스키마에 V1~V32를 버전 순서대로 실행). V26과 동일한 `ADD COLUMN IF NOT EXISTS`를
-- MODIFY보다 먼저 실행해 이 14개 컬럼의 존재를 먼저 보장한다 — 운영 DB에서는 이미 컬럼이
-- 있으므로 no-op이고, V26이 뒤에서 다시 실행하는 동일한 IF NOT EXISTS도 계속 no-op이라 V26의
-- 정합성에는 영향이 없다.
-- ============================================================================

ALTER TABLE tb_data_rcv_anal
    ADD COLUMN IF NOT EXISTS anal_data_stx          VARCHAR(10) NOT NULL DEFAULT '' AFTER obj_cd,
    ADD COLUMN IF NOT EXISTS anal_data_packet_len   VARCHAR(10) NOT NULL DEFAULT '' AFTER anal_data_stx,
    ADD COLUMN IF NOT EXISTS anal_data_protocol_ver VARCHAR(10) NOT NULL DEFAULT '' AFTER anal_data_packet_len,
    ADD COLUMN IF NOT EXISTS anal_data_frame_option VARCHAR(10) NOT NULL DEFAULT '' AFTER anal_data_protocol_ver,
    ADD COLUMN IF NOT EXISTS anal_data_address      VARCHAR(40) NOT NULL DEFAULT '' AFTER anal_data_frame_option,
    ADD COLUMN IF NOT EXISTS anal_data_command      VARCHAR(10) NOT NULL DEFAULT '' AFTER anal_data_address,
    ADD COLUMN IF NOT EXISTS anal_data_subcommand   VARCHAR(10) NOT NULL DEFAULT '' AFTER anal_data_command,
    ADD COLUMN IF NOT EXISTS anal_data_object_code  VARCHAR(10) NOT NULL DEFAULT '' AFTER anal_data_subcommand,
    ADD COLUMN IF NOT EXISTS anal_data_info_length  VARCHAR(10) NOT NULL DEFAULT '' AFTER anal_data_object_code,
    ADD COLUMN IF NOT EXISTS anal_data_count        VARCHAR(10) NOT NULL DEFAULT '' AFTER anal_data_info_length,
    ADD COLUMN IF NOT EXISTS anal_data_length       VARCHAR(10) NOT NULL DEFAULT '' AFTER anal_data_count,
    ADD COLUMN IF NOT EXISTS anal_data_gate_name    VARCHAR(80) NOT NULL DEFAULT '' AFTER anal_data_length,
    ADD COLUMN IF NOT EXISTS anal_data_ip           VARCHAR(20) NOT NULL DEFAULT '' AFTER anal_data_gate_name,
    ADD COLUMN IF NOT EXISTS anal_data_mac          VARCHAR(20) NOT NULL DEFAULT '' AFTER anal_data_ip;

ALTER TABLE tb_data_rcv_anal
    MODIFY COLUMN anal_data_stx          VARCHAR(10) NOT NULL DEFAULT '',
    MODIFY COLUMN anal_data_packet_len   VARCHAR(10) NOT NULL DEFAULT '',
    MODIFY COLUMN anal_data_protocol_ver VARCHAR(10) NOT NULL DEFAULT '',
    MODIFY COLUMN anal_data_frame_option VARCHAR(10) NOT NULL DEFAULT '',
    MODIFY COLUMN anal_data_address      VARCHAR(40) NOT NULL DEFAULT '',
    MODIFY COLUMN anal_data_command      VARCHAR(10) NOT NULL DEFAULT '',
    MODIFY COLUMN anal_data_subcommand   VARCHAR(10) NOT NULL DEFAULT '',
    MODIFY COLUMN anal_data_object_code  VARCHAR(10) NOT NULL DEFAULT '',
    MODIFY COLUMN anal_data_info_length  VARCHAR(10) NOT NULL DEFAULT '',
    MODIFY COLUMN anal_data_count        VARCHAR(10) NOT NULL DEFAULT '',
    MODIFY COLUMN anal_data_length       VARCHAR(10) NOT NULL DEFAULT '',
    MODIFY COLUMN anal_data_gate_name    VARCHAR(80) NOT NULL DEFAULT '',
    MODIFY COLUMN anal_data_ip           VARCHAR(20) NOT NULL DEFAULT '',
    MODIFY COLUMN anal_data_mac          VARCHAR(20) NOT NULL DEFAULT '';
