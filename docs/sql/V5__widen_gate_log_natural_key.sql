-- tb_gate_log 중복 판정 키 확장.
-- 같은 초에 같은 레인에서 서로 다른 카드가 찍히면 기존 키로는 뒤의 로그가 중복으로 버려진다.
-- 재전송은 같은 원본이라 아래 열도 같으므로 중복 차단은 유지된다. 열을 늘리기만 하므로 기존 행은 충돌하지 않는다.
-- 앱이 자동 적용하지 않는다. 점검 후 DBA가 수동 실행한다.
ALTER TABLE tb_gate_log
    DROP INDEX uk_gate_log_natural,
    ADD UNIQUE KEY uk_gate_log_natural
        (dtl_ip, dtl_lane_no, event_time, event_type, code, err_code, function_code,
         reader_type, reader_number, user_data1, user_data2);
