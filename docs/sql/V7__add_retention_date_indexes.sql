-- 보존 정리(RetentionCleanupJob)는 날짜 컬럼 조건으로 배치 삭제한다. 인덱스가 없으면 배치마다
-- 전체 테이블을 훑어, 행이 쌓인 환경에서는 삭제가 수신 INSERT를 밀어낸다.
-- 운영 계열 DB에는 ack/fail 인덱스가 이미 같은 이름으로 있으므로 IF NOT EXISTS로 건너뛴다.
CREATE INDEX IF NOT EXISTS `IDX_DATA_RCV_ACK_01` ON `tb_data_rcv_ack` (`ack_date`, `dtl_ip`, `dtl_lane_no`);
CREATE INDEX IF NOT EXISTS `IDX_DATA_FAIL_01` ON `tb_data_rcv_fail` (`fail_date`, `dtl_ip`, `dtl_lane_no`);
CREATE INDEX IF NOT EXISTS `idx_gate_log_reg_date` ON `tb_gate_log` (`reg_date`);
